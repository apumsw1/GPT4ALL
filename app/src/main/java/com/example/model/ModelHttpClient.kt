package com.example.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class HttpTextResponse(
    val statusCode: Int,
    val body: String,
    val finalUrl: String
)

data class BinaryProbeResult(
    val isReachable: Boolean,
    val statusCode: Int,
    val finalUrl: String,
    val contentType: String?,
    val contentLengthBytes: Long?,
    val eTag: String?,
    val linkedSha256: String?,
    val acceptsRanges: Boolean,
    val hasGgufMagic: Boolean,
    val errorReason: String? = null
) {
    val isHtmlContent: Boolean
        get() = contentType?.contains("text/html", ignoreCase = true) == true
}

data class DownloadStreamResponse(
    val statusCode: Int,
    val finalUrl: String,
    val isPartialContent: Boolean,
    val contentLengthBytes: Long?,
    val totalBytes: Long?,
    val eTag: String?,
    val linkedSha256: String?,
    val contentType: String?,
    val inputStream: InputStream,
    private val connection: HttpURLConnection
) : Closeable {
    override fun close() {
        try {
            inputStream.close()
        } catch (_: Exception) {
        }
        try {
            connection.disconnect()
        } catch (_: Exception) {
        }
    }
}

interface ModelHttpClient {
    suspend fun getText(url: String, headers: Map<String, String> = emptyMap()): HttpTextResponse
    suspend fun probeBinary(url: String): BinaryProbeResult
    suspend fun openDownloadStream(
        url: String,
        startOffsetBytes: Long,
        ifRangeETag: String? = null
    ): DownloadStreamResponse
}

class HttpUrlConnectionModelHttpClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val allowInsecureLocalhostForTesting: Boolean = false
) : ModelHttpClient {

    companion object {
        private const val USER_AGENT = "GPT4All-Android/1.0"
        private const val MAX_REDIRECTS = 8
        private val SHA256_HEX_REGEX = Regex("^[a-fA-F0-9]{64}$")
    }

    override suspend fun getText(url: String, headers: Map<String, String>): HttpTextResponse =
        withContext(Dispatchers.IO) {
            val conn = openFollowingRedirects(
                initialUrl = url,
                method = "GET",
                headers = headers + mapOf("Accept" to "application/json, text/plain;q=0.9, */*;q=0.5")
            )
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                HttpTextResponse(
                    statusCode = code,
                    body = text,
                    finalUrl = conn.url.toString()
                )
            } finally {
                conn.disconnect()
            }
        }

    override suspend fun probeBinary(url: String): BinaryProbeResult = withContext(Dispatchers.IO) {
        var headLength: Long? = null
        var headAcceptsRanges = false
        var headEtag: String? = null
        var headLinkedSha256: String? = null
        var headContentType: String? = null
        var finalUrl = url

        try {
            val headConn = openFollowingRedirects(
                initialUrl = url,
                method = "HEAD",
                headers = emptyMap()
            )
            try {
                val headCode = headConn.responseCode
                finalUrl = headConn.url.toString()
                headContentType = headConn.contentType
                headEtag = cleanEtag(headConn.getHeaderField("ETag"))
                headLinkedSha256 = extractSha256FromHeaders(headConn)
                headAcceptsRanges = headConn.getHeaderField("Accept-Ranges")
                    ?.contains("bytes", ignoreCase = true) == true
                val cl = headConn.contentLengthLong
                val linkedSize = headConn.getHeaderField("X-Linked-Size")?.trim()?.toLongOrNull()
                if (cl > 0L) {
                    headLength = cl
                } else if (linkedSize != null && linkedSize > 0L) {
                    headLength = linkedSize
                }
                if (headCode == 404 || headCode == 410 || headCode == 451) {
                    return@withContext BinaryProbeResult(
                        isReachable = false,
                        statusCode = headCode,
                        finalUrl = finalUrl,
                        contentType = headContentType,
                        contentLengthBytes = headLength,
                        eTag = headEtag,
                        linkedSha256 = headLinkedSha256,
                        acceptsRanges = headAcceptsRanges,
                        hasGgufMagic = false,
                        errorReason = "HTTP $headCode"
                    )
                }
            } finally {
                headConn.disconnect()
            }

            // Range-peek first 4 bytes to confirm binary GGUF magic header and non-HTML response
            val peekConn = openFollowingRedirects(
                initialUrl = url,
                method = "GET",
                headers = mapOf("Range" to "bytes=0-3")
            )
            try {
                val code = peekConn.responseCode
                finalUrl = peekConn.url.toString()
                val contentType = peekConn.contentType ?: headContentType
                val eTag = cleanEtag(peekConn.getHeaderField("ETag")) ?: headEtag
                val linkedSha256 = extractSha256FromHeaders(peekConn) ?: headLinkedSha256

                if (code !in 200..299) {
                    return@withContext BinaryProbeResult(
                        isReachable = false,
                        statusCode = code,
                        finalUrl = finalUrl,
                        contentType = contentType,
                        contentLengthBytes = headLength,
                        eTag = eTag,
                        linkedSha256 = linkedSha256,
                        acceptsRanges = headAcceptsRanges,
                        hasGgufMagic = false,
                        errorReason = "HTTP $code"
                    )
                }

                if (contentType?.contains("text/html", ignoreCase = true) == true) {
                    return@withContext BinaryProbeResult(
                        isReachable = false,
                        statusCode = code,
                        finalUrl = finalUrl,
                        contentType = contentType,
                        contentLengthBytes = headLength,
                        eTag = eTag,
                        linkedSha256 = linkedSha256,
                        acceptsRanges = headAcceptsRanges,
                        hasGgufMagic = false,
                        errorReason = "URL returned HTML webpage instead of a GGUF binary."
                    )
                }

                val magicBuf = ByteArray(4)
                var readTotal = 0
                peekConn.inputStream.use { stream ->
                    while (readTotal < 4) {
                        val n = stream.read(magicBuf, readTotal, 4 - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                }
                val hasGgufMagic = readTotal == 4 &&
                    magicBuf[0] == 'G'.code.toByte() &&
                    magicBuf[1] == 'G'.code.toByte() &&
                    magicBuf[2] == 'U'.code.toByte() &&
                    magicBuf[3] == 'F'.code.toByte()

                val contentRangeTotal = parseContentRangeTotal(peekConn.getHeaderField("Content-Range"))
                val totalLength = contentRangeTotal
                    ?: headLength
                    ?: peekConn.contentLengthLong.takeIf { code == 200 && it > 0L }

                val acceptsRanges = code == 206 || headAcceptsRanges ||
                    peekConn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true

                BinaryProbeResult(
                    isReachable = hasGgufMagic,
                    statusCode = code,
                    finalUrl = finalUrl,
                    contentType = contentType,
                    contentLengthBytes = totalLength,
                    eTag = eTag,
                    linkedSha256 = linkedSha256,
                    acceptsRanges = acceptsRanges,
                    hasGgufMagic = hasGgufMagic,
                    errorReason = if (hasGgufMagic) null else "Remote file does not start with GGUF header."
                )
            } finally {
                peekConn.disconnect()
            }
        } catch (e: Exception) {
            BinaryProbeResult(
                isReachable = false,
                statusCode = 0,
                finalUrl = finalUrl,
                contentType = headContentType,
                contentLengthBytes = headLength,
                eTag = headEtag,
                linkedSha256 = headLinkedSha256,
                acceptsRanges = headAcceptsRanges,
                hasGgufMagic = false,
                errorReason = e.message ?: "Unable to verify download URL."
            )
        }
    }

    override suspend fun openDownloadStream(
        url: String,
        startOffsetBytes: Long,
        ifRangeETag: String?
    ): DownloadStreamResponse = withContext(Dispatchers.IO) {
        val headers = buildMap {
            if (startOffsetBytes > 0L) {
                put("Range", "bytes=$startOffsetBytes-")
                if (!ifRangeETag.isNullOrBlank()) {
                    put("If-Range", ifRangeETag)
                }
            }
        }

        val conn = openFollowingRedirects(
            initialUrl = url,
            method = "GET",
            headers = headers
        )
        val code = conn.responseCode
        val finalUrl = conn.url.toString()
        val contentType = conn.contentType

        if (code == 416) {
            val contentRangeTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
            conn.disconnect()
            throw RangeSatisfiedOrInvalidException(
                totalBytes = contentRangeTotal,
                message = "HTTP 416 Range Not Satisfiable"
            )
        }

        if (code !in 200..299) {
            conn.disconnect()
            throw IOException("Download failed with HTTP $code")
        }

        if (contentType?.contains("text/html", ignoreCase = true) == true) {
            conn.disconnect()
            throw IOException("Server returned an HTML webpage instead of a GGUF model binary.")
        }

        val isPartial = code == 206
        val contentLen = conn.contentLengthLong.takeIf { it > 0L }
        val rangeTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
        val totalBytes = rangeTotal ?: if (!isPartial) contentLen else contentLen?.let { startOffsetBytes + it }

        DownloadStreamResponse(
            statusCode = code,
            finalUrl = finalUrl,
            isPartialContent = isPartial,
            contentLengthBytes = contentLen,
            totalBytes = totalBytes,
            eTag = cleanEtag(conn.getHeaderField("ETag")),
            linkedSha256 = extractSha256FromHeaders(conn),
            contentType = contentType,
            inputStream = conn.inputStream,
            connection = conn
        )
    }

    private fun openFollowingRedirects(
        initialUrl: String,
        method: String,
        headers: Map<String, String>
    ): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0 until MAX_REDIRECTS) {
            validateScheme(currentUrl)
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("HTTP $code redirect without Location header.")
                }
                val resolved = URI(currentUrl).resolve(location).toString()
                validateScheme(resolved)
                currentUrl = resolved
                continue
            }
            return conn
        }
        throw IOException("Too many redirects while accessing $initialUrl")
    }

    private fun validateScheme(rawUrl: String) {
        val uri = URI(rawUrl)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        val allowed = when (scheme) {
            "https" -> !host.isNullOrBlank()
            "http" -> allowInsecureLocalhostForTesting && (host == "127.0.0.1" || host == "localhost")
            else -> false
        }
        if (!allowed) {
            throw SecurityException("Blocked non-HTTPS model URL: $rawUrl")
        }
    }

    private fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slashIdx = header.lastIndexOf('/')
        if (slashIdx < 0 || slashIdx + 1 >= header.length) return null
        return header.substring(slashIdx + 1).trim().toLongOrNull()
    }

    private fun cleanEtag(raw: String?): String? =
        raw?.trim()?.removePrefix("W/")?.trim('"')?.takeIf { it.isNotBlank() }

    private fun extractSha256FromHeaders(conn: HttpURLConnection): String? {
        val candidates = listOf(
            conn.getHeaderField("X-Linked-Etag"),
            conn.getHeaderField("ETag")
        )
        for (candidate in candidates) {
            val cleaned = cleanEtag(candidate) ?: continue
            if (SHA256_HEX_REGEX.matches(cleaned)) {
                return cleaned.lowercase()
            }
        }
        return null
    }
}

class RangeSatisfiedOrInvalidException(
    val totalBytes: Long?,
    message: String
) : IOException(message)
