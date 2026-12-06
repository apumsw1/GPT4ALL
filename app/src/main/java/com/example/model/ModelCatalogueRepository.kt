package com.example.model

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.util.Locale

data class CatalogueFetchResult(
    val verifiedModels: List<CatalogueModel>,
    val rejectedCount: Int,
    val sourceWarnings: List<String> = emptyList()
)

class ModelCatalogueRepository(
    private val httpClient: ModelHttpClient = HttpUrlConnectionModelHttpClient(),
    private val huggingFaceBaseUrl: String = "https://huggingface.co",
    private val gpt4AllModelsJsonUrl: String = "https://gpt4all.io/models/models3.json",
    private val gpt4AllGgufDirectoryUrl: String = "https://gpt4all.io/models/gguf/",
    private val allowLocalhostForTesting: Boolean = false
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private data class CandidateDraft(
        val id: String,
        val source: ModelSource,
        val name: String,
        val fileName: String,
        val repoId: String?,
        val publisher: String,
        val license: String,
        val quantization: String?,
        val architecture: String?,
        val parameters: String?,
        val ramRequiredBytes: Long?,
        val fileSizeBytes: Long,
        val downloadUrl: String,
        val expectedSha256: String?,
        val expectedMd5: String?,
        val description: String?,
        val tags: List<String>,
        val isEmbeddingModel: Boolean,
        val isFeatured: Boolean = false,
        val approximateSizeLabel: String? = null
    )

    private data class HfTreeFile(
        val path: String,
        val sizeBytes: Long,
        val sha256: String?
    )

    suspend fun fetchCatalogue(
        sourceFilter: CatalogueSourceFilter,
        searchQuery: String,
        deviceTotalRamBytes: Long
    ): Result<CatalogueFetchResult> {
        val warnings = mutableListOf<String>()
        val drafts = mutableListOf<CandidateDraft>()
        var preFilteredRejects = 0

        val query = searchQuery.trim()
        val fetchPrimary = sourceFilter == CatalogueSourceFilter.ALL ||
            sourceFilter == CatalogueSourceFilter.PRIMARY_HUGGING_FACE
        val fetchSecondary = sourceFilter == CatalogueSourceFilter.ALL ||
            sourceFilter == CatalogueSourceFilter.SECONDARY_GPT4ALL

        val featuredDraft = if (fetchPrimary && matchesFeaturedQuery(query)) {
            buildAndEnrichFeaturedSmolLm2Draft()
        } else null

        if (featuredDraft != null) {
            drafts += featuredDraft
        }

        val primaryResult = if (fetchPrimary) {
            runCatching { fetchHuggingFaceCandidates(query, deviceTotalRamBytes) }
        } else null

        val secondaryResult = if (fetchSecondary) {
            runCatching { fetchGpt4AllCandidates(query, deviceTotalRamBytes) }
        } else null

        primaryResult?.fold(
            onSuccess = { (items, rejected) ->
                drafts += items
                preFilteredRejects += rejected
            },
            onFailure = { err ->
                warnings += "Hugging Face search API error: ${err.message ?: "Request failed"}"
            }
        )

        secondaryResult?.fold(
            onSuccess = { (items, rejected) ->
                drafts += items
                preFilteredRejects += rejected
            },
            onFailure = { err ->
                warnings += "GPT4All Official error: ${err.message ?: "Request failed"}"
            }
        )

        // Deduplicate by canonical repo+filename (or URL without query params) so featured model
        // is never duplicated if live HF search also returns bartowski/SmolLM2-1.7B-Instruct-GGUF.
        val uniqueDrafts = drafts.distinctBy(::canonicalDedupKey)
        val verified = verifyCandidatesConcurrently(uniqueDrafts, deviceTotalRamBytes)
        val postRejected = uniqueDrafts.size - verified.size

        val allSourcesFailed = (primaryResult == null || primaryResult.isFailure) &&
            (secondaryResult == null || secondaryResult.isFailure)
        if (allSourcesFailed && verified.isEmpty()) {
            return Result.failure(
                IllegalStateException(
                    warnings.joinToString(" | ").ifBlank { "Unable to reach model catalogue sources." }
                )
            )
        }

        return Result.success(
            CatalogueFetchResult(
                verifiedModels = verified,
                rejectedCount = preFilteredRejects + postRejected,
                sourceWarnings = warnings
            )
        )
    }

    private fun matchesFeaturedQuery(query: String): Boolean {
        if (query.isBlank()) return true
        val tokens = query.lowercase(Locale.US).split(Regex("\\s+")).filter { it.isNotBlank() }
        val searchable = "smollm2 1.7b instruct q4_k_m bartowski gguf bartowski/smollm2-1.7b-instruct-gguf"
        return tokens.all { searchable.contains(it) }
    }

    private suspend fun buildAndEnrichFeaturedSmolLm2Draft(): CandidateDraft {
        val repoId = FEATURED_SMOLLM2_REPO_ID
        val fileName = FEATURED_SMOLLM2_FILENAME
        val directUrl = "${huggingFaceBaseUrl.trimEnd('/')}/$repoId/resolve/main/$fileName?download=true"

        var realSizeBytes = 0L
        var realSha256: String? = null
        runCatching {
            val treeFiles = fetchHfTreeFiles(repoId)
            val match = treeFiles.firstOrNull {
                it.path.equals(fileName, ignoreCase = true) ||
                    it.path.substringAfterLast('/').equals(fileName, ignoreCase = true)
            }
            if (match != null) {
                if (match.sizeBytes > 0L) realSizeBytes = match.sizeBytes
                realSha256 = match.sha256
            }
        }

        return CandidateDraft(
            id = "hf:$repoId:$fileName",
            source = ModelSource.HUGGING_FACE,
            name = "SmolLM2 1.7B Instruct",
            fileName = fileName,
            repoId = repoId,
            publisher = "bartowski",
            license = "Apache-2.0",
            quantization = "Q4_K_M",
            architecture = "llama",
            parameters = "1.7B",
            ramRequiredBytes = null,
            fileSizeBytes = realSizeBytes,
            downloadUrl = directUrl,
            expectedSha256 = realSha256,
            expectedMd5 = null,
            description = "Curated Hugging Face GGUF model (SmolLM2 1.7B Instruct Q4_K_M)",
            tags = listOf("gguf", "llama", "text-generation", "license:apache-2.0"),
            isEmbeddingModel = false,
            isFeatured = true,
            approximateSizeLabel = "Approx. 1.06 GB"
        )
    }

    private fun canonicalDedupKey(draft: CandidateDraft): String {
        val repo = draft.repoId?.trim()?.lowercase(Locale.US)
        return if (!repo.isNullOrBlank()) {
            "repo:$repo/${draft.fileName.lowercase(Locale.US)}"
        } else {
            "url:${draft.downloadUrl.substringBefore('?').lowercase(Locale.US)}"
        }
    }

    companion object {
        const val FEATURED_SMOLLM2_REPO_ID = "bartowski/SmolLM2-1.7B-Instruct-GGUF"
        const val FEATURED_SMOLLM2_FILENAME = "SmolLM2-1.7B-Instruct-Q4_K_M.gguf"
        const val FEATURED_SMOLLM2_URL =
            "https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf?download=true"
    }

    private suspend fun fetchHuggingFaceCandidates(
        searchQuery: String,
        deviceTotalRamBytes: Long
    ): Pair<List<CandidateDraft>, Int> {
        val encodedSearch = if (searchQuery.isNotBlank()) {
            "&search=${URLEncoder.encode(searchQuery, "UTF-8")}"
        } else ""
        val apiUrl = "${huggingFaceBaseUrl.trimEnd('/')}/api/models" +
            "?filter=gguf&sort=downloads&direction=-1&limit=20&full=true&cardData=true$encodedSearch"

        val resp = httpClient.getText(apiUrl)
        if (resp.statusCode !in 200..299) {
            throw IllegalStateException("HTTP ${resp.statusCode} from Hugging Face API")
        }

        val array = json.parseToJsonElement(resp.body).jsonArray
        var rejectedCount = 0

        data class RepoMeta(
            val repoId: String,
            val publisher: String,
            val license: String,
            val architecture: String?,
            val tags: List<String>,
            val description: String?
        )

        val candidateRepos = mutableListOf<RepoMeta>()
        for (elem in array) {
            val obj = elem.jsonObjectOrNull() ?: continue
            val repoId = obj["id"].stringOrNull() ?: continue
            val isPrivate = obj["private"].booleanOrFalse()
            val isDisabled = obj["disabled"].booleanOrFalse()
            val isGated = obj["gated"].isGatedRepo()
            if (isPrivate || isDisabled || isGated) {
                rejectedCount++
                continue
            }

            val tags = obj["tags"]?.jsonArrayOrNull()
                ?.mapNotNull { it.stringOrNull() }
                .orEmpty()
            val cardData = obj["cardData"].jsonObjectOrNull()
            val siblings = obj["siblings"]?.jsonArrayOrNull().orEmpty()
            val hasGgufSibling = siblings.any { sib ->
                val name = sib.jsonObjectOrNull()?.get("rfilename").stringOrNull().orEmpty()
                name.endsWith(".gguf", ignoreCase = true)
            }
            if (!hasGgufSibling) {
                rejectedCount++
                continue
            }

            val publisher = obj["author"].stringOrNull()?.takeIf { it.isNotBlank() }
                ?: repoId.substringBefore('/').takeIf { it.isNotBlank() }
            val license = extractHfLicense(cardData, tags)
            if (publisher.isNullOrBlank() || license.isNullOrBlank()) {
                rejectedCount++
                continue
            }

            val lowerTags = tags.map { it.lowercase() }.toSet()
            val lowerId = repoId.lowercase()
            if (("feature-extraction" in lowerTags || "sentence-similarity" in lowerTags) &&
                "text-generation" !in lowerTags
            ) {
                rejectedCount++
                continue
            }
            if (lowerId.contains("embed") || lowerId.contains("rerank")) {
                rejectedCount++
                continue
            }

            val arch = extractHfArchitecture(cardData, tags, repoId)
            candidateRepos += RepoMeta(
                repoId = repoId,
                publisher = publisher,
                license = license,
                architecture = arch,
                tags = tags,
                description = cardData?.get("model_name").stringOrNull()
            )
        }

        // Query HF tree/main concurrently to obtain real file sizes and LFS SHA-256 digests
        val semaphore = Semaphore(4)
        val treeResults = coroutineScope {
            candidateRepos.take(12).map { repo ->
                async {
                    semaphore.withPermit {
                        val treeFiles = runCatching { fetchHfTreeFiles(repo.repoId) }.getOrNull().orEmpty()
                        repo to treeFiles
                    }
                }
            }.awaitAll()
        }

        val drafts = mutableListOf<CandidateDraft>()
        for ((repo, files) in treeResults) {
            val compatibleFiles = files.filter { file ->
                val baseName = file.path.substringAfterLast('/')
                val quant = ModelVerifier.inferQuantizationFromName(baseName)
                val compat = ModelVerifier.evaluateCompatibility(
                    fileName = baseName,
                    architecture = repo.architecture,
                    quantization = quant,
                    tags = repo.tags,
                    isEmbeddingModel = false,
                    ramRequiredBytes = null,
                    fileSizeBytes = file.sizeBytes,
                    deviceTotalRamBytes = deviceTotalRamBytes
                )
                file.sizeBytes > 0L && compat.isCompatible
            }

            if (compatibleFiles.isEmpty()) {
                rejectedCount++
                continue
            }

            val picked = selectMobilePreferredFiles(compatibleFiles, maxPerRepo = 2)
            for (file in picked) {
                val baseName = file.path.substringAfterLast('/')
                val quant = ModelVerifier.inferQuantizationFromName(baseName)
                val downloadUrl = buildHfResolveUrl(repo.repoId, file.path)
                drafts += CandidateDraft(
                    id = "hf:${repo.repoId}:${file.path}",
                    source = ModelSource.HUGGING_FACE,
                    name = "${repo.repoId.substringAfter('/')} (${quant ?: baseName})",
                    fileName = baseName,
                    repoId = repo.repoId,
                    publisher = repo.publisher,
                    license = repo.license,
                    quantization = quant,
                    architecture = repo.architecture,
                    parameters = null,
                    ramRequiredBytes = null,
                    fileSizeBytes = file.sizeBytes,
                    downloadUrl = downloadUrl,
                    expectedSha256 = file.sha256,
                    expectedMd5 = null,
                    description = repo.description ?: "Repository: ${repo.repoId}",
                    tags = repo.tags,
                    isEmbeddingModel = false
                )
            }
        }

        return drafts to rejectedCount
    }

    private suspend fun fetchGpt4AllCandidates(
        searchQuery: String,
        deviceTotalRamBytes: Long
    ): Pair<List<CandidateDraft>, Int> {
        val resp = httpClient.getText(gpt4AllModelsJsonUrl)
        if (resp.statusCode !in 200..299) {
            throw IllegalStateException("HTTP ${resp.statusCode} from GPT4All official catalogue")
        }

        val array = json.parseToJsonElement(resp.body).jsonArray
        var rejectedCount = 0
        val rawEntries = mutableListOf<CandidateDraft>()

        for (elem in array) {
            val obj = elem.jsonObjectOrNull() ?: continue
            val name = obj["name"].stringOrNull()?.trim().orEmpty()
            val fileName = obj["filename"].stringOrNull()?.trim().orEmpty()
            val url = obj["url"].stringOrNull()?.trim().orEmpty()
            val filesize = obj["filesize"].longFlexible() ?: 0L
            val md5 = obj["md5sum"].stringOrNull()?.trim()?.lowercase()?.takeIf { it.length == 32 }
            val sha256 = obj["sha256"].stringOrNull()?.trim()?.lowercase()?.takeIf { it.length == 64 }
            val quant = obj["quant"].stringOrNull()?.trim() ?: ModelVerifier.inferQuantizationFromName(fileName)
            val arch = obj["type"].stringOrNull()?.trim()
            val params = obj["parameters"].stringOrNull()?.trim()
            val description = obj["description"].stringOrNull()?.trim()
            val isEmbedding = obj["embeddingModel"].booleanFlexible()
            val ramGb = obj["ramrequired"].longFlexible()
            val ramBytes = ramGb?.let { it * 1024L * 1024L * 1024L }
            val license = obj["license"].stringOrNull()?.trim().orEmpty()
            val publisher = obj["publisher"].stringOrNull()?.trim()?.takeIf { it.isNotBlank() }
                ?: inferPublisherFromUrl(url)
                ?: "Nomic AI / GPT4All"

            if (searchQuery.isNotBlank()) {
                val q = searchQuery.lowercase()
                val matches = name.lowercase().contains(q) ||
                    fileName.lowercase().contains(q) ||
                    (arch?.lowercase()?.contains(q) == true) ||
                    (description?.lowercase()?.contains(q) == true)
                if (!matches) continue
            }

            if (fileName.isBlank() ||
                url.isBlank() ||
                !ModelVerifier.isDirectGgufDownloadUrl(url, allowLocalhostForTesting) ||
                filesize <= 0L
            ) {
                rejectedCount++
                continue
            }

            val compat = ModelVerifier.evaluateCompatibility(
                fileName = fileName,
                architecture = arch,
                quantization = quant,
                tags = emptyList(),
                isEmbeddingModel = isEmbedding,
                ramRequiredBytes = ramBytes,
                fileSizeBytes = filesize,
                deviceTotalRamBytes = deviceTotalRamBytes
            )
            if (!compat.isCompatible) {
                rejectedCount++
                continue
            }

            rawEntries += CandidateDraft(
                id = "gpt4all:$fileName",
                source = ModelSource.GPT4ALL_OFFICIAL,
                name = name.ifBlank { fileName },
                fileName = fileName,
                repoId = extractHfRepoIdFromResolveUrl(url),
                publisher = publisher,
                license = license,
                quantization = quant,
                architecture = arch,
                parameters = params,
                ramRequiredBytes = ramBytes,
                fileSizeBytes = filesize,
                downloadUrl = url,
                expectedSha256 = sha256,
                expectedMd5 = md5,
                description = description,
                tags = emptyList(),
                isEmbeddingModel = isEmbedding
            )
        }

        // Enrich any HF-backed GPT4All entry with live HF license & LFS SHA-256 if missing
        val semaphore = Semaphore(4)
        val enriched = coroutineScope {
            rawEntries.take(15).map { draft ->
                async {
                    val repoId = draft.repoId
                    if (repoId != null && (draft.expectedSha256.isNullOrBlank() || draft.license.isBlank())) {
                        semaphore.withPermit {
                            enrichDraftFromHuggingFace(draft, repoId)
                        }
                    } else {
                        draft
                    }
                }
            }.awaitAll()
        }

        // Also validate any direct files listed at gpt4all.io/models/gguf/ directory page only if reachable
        return enriched to rejectedCount
    }

    private suspend fun enrichDraftFromHuggingFace(
        draft: CandidateDraft,
        repoId: String
    ): CandidateDraft {
        var license = draft.license
        var publisher = draft.publisher
        var sha256 = draft.expectedSha256
        var fileSize = draft.fileSizeBytes

        if (license.isBlank()) {
            runCatching {
                val repoResp = httpClient.getText("${huggingFaceBaseUrl.trimEnd('/')}/api/models/$repoId")
                if (repoResp.statusCode in 200..299) {
                    val obj = json.parseToJsonElement(repoResp.body).jsonObject
                    val cardData = obj["cardData"].jsonObjectOrNull()
                    val tags = obj["tags"]?.jsonArrayOrNull()?.mapNotNull { it.stringOrNull() }.orEmpty()
                    extractHfLicense(cardData, tags)?.let { license = it }
                    obj["author"].stringOrNull()?.takeIf { it.isNotBlank() }?.let { publisher = it }
                }
            }
        }

        if (sha256.isNullOrBlank()) {
            runCatching {
                val files = fetchHfTreeFiles(repoId)
                val match = files.firstOrNull {
                    it.path.equals(draft.fileName, ignoreCase = true) ||
                        it.path.substringAfterLast('/').equals(draft.fileName, ignoreCase = true)
                }
                if (match != null) {
                    sha256 = match.sha256
                    if (match.sizeBytes > 0L) fileSize = match.sizeBytes
                }
            }
        }

        return draft.copy(
            publisher = publisher,
            license = license,
            expectedSha256 = sha256,
            fileSizeBytes = fileSize
        )
    }

    private suspend fun fetchHfTreeFiles(repoId: String): List<HfTreeFile> {
        val treeUrl = "${huggingFaceBaseUrl.trimEnd('/')}/api/models/$repoId/tree/main?recursive=true"
        val resp = httpClient.getText(treeUrl)
        if (resp.statusCode !in 200..299) return emptyList()

        val arr = json.parseToJsonElement(resp.body).jsonArray
        val results = mutableListOf<HfTreeFile>()
        for (elem in arr) {
            val obj = elem.jsonObjectOrNull() ?: continue
            if (obj["type"].stringOrNull() != "file") continue
            val path = obj["path"].stringOrNull() ?: continue
            if (!path.endsWith(".gguf", ignoreCase = true)) continue

            val lfs = obj["lfs"].jsonObjectOrNull()
            val size = lfs?.get("size").longFlexible() ?: obj["size"].longFlexible() ?: 0L
            val sha256 = lfs?.get("oid").stringOrNull()
                ?.lowercase()
                ?.takeIf { it.matches(Regex("^[a-f0-9]{64}$")) }

            results += HfTreeFile(
                path = path,
                sizeBytes = size,
                sha256 = sha256
            )
        }
        return results
    }

    private suspend fun verifyCandidatesConcurrently(
        drafts: List<CandidateDraft>,
        deviceTotalRamBytes: Long
    ): List<CatalogueModel> = coroutineScope {
        val semaphore = Semaphore(4)
        drafts.map { draft ->
            async {
                semaphore.withPermit {
                    val probe = httpClient.probeBinary(draft.downloadUrl)
                    val resolvedSha256 = draft.expectedSha256 ?: probe.linkedSha256
                    val effectiveSize = maxOf(draft.fileSizeBytes, probe.contentLengthBytes ?: 0L)
                    val verification = ModelVerifier.verifyCandidate(
                        fileName = draft.fileName,
                        publisher = draft.publisher,
                        license = draft.license,
                        fileSizeBytes = effectiveSize,
                        downloadUrl = draft.downloadUrl,
                        architecture = draft.architecture,
                        quantization = draft.quantization,
                        tags = draft.tags,
                        isEmbeddingModel = draft.isEmbeddingModel,
                        ramRequiredBytes = draft.ramRequiredBytes,
                        deviceTotalRamBytes = deviceTotalRamBytes,
                        probe = probe,
                        allowLocalhost = allowLocalhostForTesting
                    )
                    if (!verification.isVerified) {
                        null
                    } else {
                        CatalogueModel(
                            id = draft.id,
                            source = draft.source,
                            name = draft.name,
                            fileName = draft.fileName,
                            repoId = draft.repoId,
                            publisher = draft.publisher,
                            license = draft.license,
                            fileFormat = "GGUF",
                            quantization = draft.quantization,
                            architecture = draft.architecture,
                            parameters = draft.parameters,
                            ramRequiredBytes = draft.ramRequiredBytes,
                            fileSizeBytes = effectiveSize,
                            downloadUrl = draft.downloadUrl,
                            expectedSha256 = resolvedSha256,
                            expectedMd5 = draft.expectedMd5,
                            description = draft.description,
                            verification = verification,
                            isFeatured = draft.isFeatured,
                            approximateSizeLabel = draft.approximateSizeLabel
                        )
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun selectMobilePreferredFiles(
        files: List<HfTreeFile>,
        maxPerRepo: Int
    ): List<HfTreeFile> {
        val quantPriority = listOf(
            "Q4_K_M", "Q4_0", "Q4_K_S", "Q5_K_M", "Q5_K_S",
            "Q3_K_M", "IQ4_XS", "Q8_0", "Q6_K", "Q3_K_S", "Q2_K"
        )
        return files.sortedWith(
            compareBy<HfTreeFile> { file ->
                val q = ModelVerifier.inferQuantizationFromName(file.path.substringAfterLast('/'))
                val idx = if (q != null) quantPriority.indexOf(q) else -1
                if (idx >= 0) idx else quantPriority.size
            }.thenBy { it.sizeBytes }
        ).take(maxPerRepo)
    }

    private fun buildHfResolveUrl(repoId: String, filePath: String): String {
        val encodedPath = filePath.split("/")
            .joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
            }
        return "${huggingFaceBaseUrl.trimEnd('/')}/$repoId/resolve/main/$encodedPath"
    }

    private fun extractHfRepoIdFromResolveUrl(url: String): String? {
        val match = Regex("^https?://[^/]*huggingface\\.co/([^/]+/[^/]+)/resolve/").find(url)
        return match?.groupValues?.getOrNull(1)
    }

    private fun inferPublisherFromUrl(url: String): String? {
        val hfRepo = extractHfRepoIdFromResolveUrl(url)
        if (hfRepo != null) return hfRepo.substringBefore('/')
        if (url.contains("gpt4all.io", ignoreCase = true)) return "Nomic AI / GPT4All"
        return null
    }

    private fun extractHfLicense(cardData: JsonObject?, tags: List<String>): String? {
        val cardLicElem = cardData?.get("license")
        val fromCard = when (cardLicElem) {
            is JsonPrimitive -> cardLicElem.contentOrNull
            is JsonArray -> cardLicElem.mapNotNull { it.stringOrNull() }.joinToString(", ")
            else -> null
        }?.trim()?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }

        if (!fromCard.isNullOrBlank()) return fromCard

        val fromTag = tags.firstOrNull { it.startsWith("license:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }

        return fromTag
    }

    private fun extractHfArchitecture(cardData: JsonObject?, tags: List<String>, repoId: String): String? {
        val known = listOf(
            "llama", "qwen2", "qwen", "phi3", "phi2", "phi", "gemma2", "gemma",
            "mistral", "mixtral", "smollm", "tinyllama", "deepseek2", "deepseek",
            "starcoder2", "stablelm", "falcon", "yi", "granite", "olmo", "internlm2"
        )
        val fromCard = cardData?.get("base_model").stringOrNull()
        val combined = (tags + listOfNotNull(fromCard, repoId)).joinToString(" ").lowercase(Locale.US)
        return known.firstOrNull { arch -> combined.contains(arch) }
    }

    private fun JsonElement?.jsonObjectOrNull(): JsonObject? = this as? JsonObject
    private fun JsonElement?.jsonArrayOrNull(): JsonArray? = this as? JsonArray
    private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.booleanOrFalse(): Boolean =
        (this as? JsonPrimitive)?.booleanOrNull ?: false

    private fun JsonElement?.isGatedRepo(): Boolean {
        val prim = this as? JsonPrimitive ?: return false
        if (prim.booleanOrNull != null) return prim.booleanOrNull == true
        val content = prim.contentOrNull?.lowercase() ?: return false
        return content != "false" && content.isNotBlank()
    }

    private fun JsonElement?.longFlexible(): Long? {
        val prim = this as? JsonPrimitive ?: return null
        return prim.longOrNull ?: prim.contentOrNull?.trim()?.toLongOrNull()
    }

    private fun JsonElement?.booleanFlexible(): Boolean {
        val prim = this as? JsonPrimitive ?: return false
        return prim.booleanOrNull ?: prim.contentOrNull.equals("true", ignoreCase = true)
    }
}
