package com.example.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.model.CatalogueModel
import com.example.model.CatalogueSourceFilter
import com.example.model.CatalogueUiState
import com.example.model.CatalogueVerification
import com.example.model.DeviceMemoryInfo
import com.example.model.DownloadTaskState
import com.example.model.EngineStatus
import com.example.model.ImportedModel
import com.example.model.ModelCatalogueRepository
import com.example.model.ModelSource
import com.example.ui.screens.ModelHubDialog
import com.example.ui.theme.GPT4AllTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelCatalogueDialogTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `featured SmolLM2 card displays required metadata and Download Model triggers downloader then Load Model`() {
        val featured = CatalogueModel(
            id = "hf:bartowski/SmolLM2-1.7B-Instruct-GGUF:SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            source = ModelSource.HUGGING_FACE,
            name = "SmolLM2 1.7B Instruct",
            fileName = ModelCatalogueRepository.FEATURED_SMOLLM2_FILENAME,
            repoId = ModelCatalogueRepository.FEATURED_SMOLLM2_REPO_ID,
            publisher = "bartowski",
            license = "Apache-2.0",
            fileFormat = "GGUF",
            quantization = "Q4_K_M",
            architecture = "llama",
            parameters = "1.7B",
            ramRequiredBytes = null,
            fileSizeBytes = 1_055_609_824L,
            downloadUrl = ModelCatalogueRepository.FEATURED_SMOLLM2_URL,
            expectedSha256 = null,
            expectedMd5 = null,
            description = null,
            verification = CatalogueVerification(
                formatVerified = true,
                fileSizeVerified = true,
                publisherVerified = true,
                licenseVerified = true,
                downloadUrlVerified = true,
                compatibilityVerified = true,
                compatibilityNote = "ARM64 CPU compatible (llama)"
            ),
            isFeatured = true,
            approximateSizeLabel = "Approx. 1.06 GB"
        )

        var downloadedModelClicked: CatalogueModel? = null
        var loadedModelClicked: ImportedModel? = null
        val localModelsState = mutableStateOf<List<ImportedModel>>(emptyList())
        val downloadStatesMap = mutableStateOf<Map<String, DownloadTaskState>>(emptyMap())

        composeTestRule.setContent {
            GPT4AllTheme {
                ModelHubDialog(
                    initialTab = 1,
                    models = localModelsState.value,
                    loadedModel = null,
                    engineStatus = EngineStatus.NoModelLoaded,
                    engineVersion = "GPT4All Test Engine",
                    deviceMemory = DeviceMemoryInfo(8L * 1024 * 1024 * 1024, 4L * 1024 * 1024 * 1024),
                    isImporting = false,
                    importProgress = null,
                    catalogueState = CatalogueUiState.Loaded(models = listOf(featured)),
                    catalogueSourceFilter = CatalogueSourceFilter.PRIMARY_HUGGING_FACE,
                    catalogueSearchQuery = "",
                    downloadStates = downloadStatesMap.value,
                    onImportClick = {},
                    onLoadClick = { loadedModelClicked = it },
                    onUnloadClick = {},
                    onDeleteClick = {},
                    onSelectCatalogueSource = {},
                    onCatalogueSearchQueryChange = {},
                    onRefreshCatalogue = {},
                    onDownloadClick = { downloadedModelClicked = it },
                    onPauseDownloadClick = {},
                    onResumeDownloadClick = {},
                    onRetryDownloadClick = {},
                    onCancelDownloadClick = {},
                    onDismiss = {},
                    formatBytes = { "1.06 GB" }
                )
            }
        }

        composeTestRule.onNodeWithText("SmolLM2 1.7B Instruct").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Publisher: bartowski").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("License: Apache-2.0").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("GGUF | Q4_K_M | 1.06 GB (Approx. 1.06 GB) | llama")
            .performScrollTo()
            .assertIsDisplayed()

        // Tap Download Model -> triggers actual downloader callback with exact URL
        composeTestRule.onNodeWithTag("download_model_button_${featured.fileName}")
            .performScrollTo()
            .performClick()
        assertEquals(ModelCatalogueRepository.FEATURED_SMOLLM2_URL, downloadedModelClicked?.downloadUrl)

        // Simulate completed download registered in Model Library -> shows Load Model button
        val imported = ImportedModel(
            id = "/data/files/models/${featured.fileName}",
            fileName = featured.fileName,
            filePath = "/data/files/models/${featured.fileName}",
            sizeBytes = 1_055_609_824L,
            architecture = "llama",
            displayName = "SmolLM2 1.7B Instruct",
            quantization = "Q4_K_M",
            maxContextLength = 8192,
            chatTemplate = null,
            isValidGguf = true
        )
        localModelsState.value = listOf(imported)
        downloadStatesMap.value = mapOf(
            featured.id to DownloadTaskState.Completed(
                filePath = imported.filePath,
                hashStatus = "SHA-256 verified"
            )
        )

        composeTestRule.onNodeWithTag("load_downloaded_model_button_${featured.fileName}")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertTrue(loadedModelClicked?.fileName == featured.fileName)
    }
}
