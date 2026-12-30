package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.example.ai.AiChatMessage
import com.example.ai.AiChatUiState
import com.example.ai.AiExtractUiState
import com.example.data.BarcodeKind
import com.example.data.DecryptedPass
import com.example.data.FxRatesSnapshot
import com.example.data.PassCategory
import com.example.data.PassSource
import com.example.data.ValueUnit
import com.example.data.WatchlistItem
import com.example.ui.UnitTotal
import com.example.ui.VaultUiState
import com.example.ui.screens.FinanceHubScreen
import com.example.ui.screens.FinanceUiState
import com.example.ui.screens.PassDetailScreen
import com.example.ui.screens.PassEditorScreen
import com.example.ui.screens.SecurityScreen
import com.example.ui.screens.VaultAiScreen
import com.example.ui.screens.VaultScreen
import com.example.ui.screens.WalletWebImportScreen
import com.example.ui.screens.WalletWebUiState
import com.example.ui.theme.VaultPassTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VaultComposeUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `VaultScreen hides totals when toggled`() {
        var hideToggled = false
        val pass = testPass(title = "Coffee Rewards", valueAmount = 25.0, valueUnit = ValueUnit.USD)
        composeTestRule.setContent {
            VaultPassTheme {
                VaultScreen(
                    uiState = VaultUiState(passes = listOf(pass), hideTotals = false),
                    onSearchChange = {},
                    onSelectCategory = {},
                    onToggleHideTotals = { hideToggled = true },
                    onOpenPass = {},
                    onTogglePin = {},
                    onAddPass = {},
                    onImportAnyFile = {},
                    onLockNow = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(
            composeTestRule.onAllNodesWithText("$25.00", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        )
        composeTestRule.onNodeWithTag("toggle_totals_visibility").performClick()
        composeTestRule.waitForIdle()
        assertTrue(hideToggled)
    }

    @Test
    fun `PassEditorScreen validates decimal input and saves pass`() {
        var saved: DecryptedPass? = null
        composeTestRule.setContent {
            VaultPassTheme {
                PassEditorScreen(
                    existingPass = null,
                    onBack = {},
                    onSave = { saved = it }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("editor_save_button").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("editor_title_input").performScrollTo().performTextInput("Metro Card")
        composeTestRule.onNodeWithTag("editor_value_input").performScrollTo().performTextInput(".")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("editor_save_button").performScrollTo().assertIsNotEnabled()

        composeTestRule.onNodeWithTag("editor_value_input").performScrollTo().performTextReplacement("42.50")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("editor_save_button").performScrollTo().assertIsEnabled()
        composeTestRule.onNodeWithTag("editor_save_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertEquals("Metro Card", saved?.title)
        assertEquals(42.5, saved?.valueAmount!!, 0.001)
    }

    @Test
    fun `PassDetailScreen allows independent PIN reveal when primary code is blank`() {
        var authTriggered = false
        val pass = testPass(
            title = "Locker PIN",
            category = PassCategory.MEMBERSHIP,
            primaryValue = "",
            secondaryValue = "7749"
        )
        composeTestRule.setContent {
            VaultPassTheme {
                PassDetailScreen(
                    pass = pass,
                    hasAttachedFile = false,
                    requireBiometricToReveal = true,
                    onAuthenticateReveal = { _, onSuccess ->
                        authTriggered = true
                        onSuccess()
                    },
                    onBack = {},
                    onEdit = {},
                    onTogglePin = {},
                    onDelete = {},
                    onCopy = { _, _ -> },
                    onOpenAttachedFile = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("••••••").assertIsDisplayed()
        composeTestRule.onNodeWithText("PIN / Secondary Info").assertIsDisplayed()
        composeTestRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Toggle sensitive value visibility"))[0].performClick()
        composeTestRule.waitForIdle()
        assertTrue(authTriggered)
        composeTestRule.onNodeWithText("7749").assertIsDisplayed()
    }

    @Test
    fun `VaultAiScreen shows Auto AI file import, batch review, and advisor chat copy`() {
        var autoImportClicked = false
        var batchSavedCount = 0
        var copiedText = ""
        val extracted = listOf(
            testPass(id = "a1", title = "Airline Ticket", valueAmount = 320.0, valueUnit = ValueUnit.USD),
            testPass(id = "a2", title = "Cafe Rewards", valueAmount = 900.0, valueUnit = ValueUnit.POINTS)
        )
        composeTestRule.setContent {
            VaultPassTheme {
                VaultAiScreen(
                    messages = listOf(AiChatMessage(isUser = false, text = "Welcome advisor tip")),
                    chatUiState = AiChatUiState.Idle,
                    extractUiState = AiExtractUiState.BatchSuccess(extracted, "Found 2 passes."),
                    vaultSummaryText = "2 passes",
                    onPickScreenshot = {},
                    onAutoAiFileImport = { autoImportClicked = true },
                    onExtractText = {},
                    onResetExtraction = {},
                    onSaveExtractedPass = {},
                    onSaveBatchPasses = { batchSavedCount = it.size },
                    onSendChat = {},
                    onClearChat = {},
                    onCopyText = { copiedText = it }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("ai_auto_file_import_button").performClick()
        assertTrue(autoImportClicked)

        composeTestRule.onNodeWithTag("ai_extract_batch_success").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("ai_save_batch_button").performScrollTo().performClick()
        assertEquals(2, batchSavedCount)

        composeTestRule.onNodeWithTag("ai_mode_advisor").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("ai_bubble_copy_button").performClick()
        assertEquals("Welcome advisor tip", copiedText)
    }

    @Test
    fun `WalletWebImportScreen parses input and confirms import`() {
        var parsedText = ""
        var confirmed = false
        val cand = testPass(title = "Wallet Loyalty", valueAmount = 500.0, valueUnit = ValueUnit.POINTS)
        composeTestRule.setContent {
            VaultPassTheme {
                WalletWebImportScreen(
                    uiState = WalletWebUiState(candidates = listOf(cand), statusSummary = "Decoded 1 pass"),
                    onBack = {},
                    onOpenWalletWeb = {},
                    onOpenGoogleTakeout = {},
                    onImportTakeoutFiles = {},
                    onCheckClipboard = {},
                    onParseInput = { parsedText = it },
                    onConfirmImportAll = { confirmed = true },
                    onRemoveCandidate = {},
                    onClearResults = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("wallet_web_list").performScrollToNode(hasTestTag("wallet_web_input"))
        composeTestRule.onNodeWithTag("wallet_web_input").performTextInput("https://wallet.google.com/wallet/passes")
        composeTestRule.onNodeWithTag("wallet_web_list").performScrollToNode(hasTestTag("wallet_web_parse_button"))
        composeTestRule.onNodeWithTag("wallet_web_parse_button").performClick()
        assertEquals("https://wallet.google.com/wallet/passes", parsedText)

        composeTestRule.onNodeWithTag("wallet_web_list").performScrollToNode(hasTestTag("wallet_web_confirm_import_button"))
        composeTestRule.onNodeWithTag("wallet_web_confirm_import_button").performClick()
        assertTrue(confirmed)
    }

    @Test
    fun `SecurityScreen displays reactive security score`() {
        composeTestRule.setContent {
            VaultPassTheme {
                SecurityScreen(
                    uiState = VaultUiState(keystoreActive = true),
                    onToggleBiometric = {},
                    onToggleBiometricSensitive = {},
                    onToggleBiometricFileAccess = {},
                    onToggleBlockScreenshots = {},
                    onToggleDarkTheme = {},
                    onAutoLockChange = {},
                    onClipboardClearChange = {},
                    onEnrollBiometrics = {},
                    onLockNow = {},
                    onExportBackup = {},
                    onRestoreBackup = {},
                    onWipeAllData = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("80%").assertIsDisplayed()
    }

    @Test
    fun `FinanceHubScreen shows converted totals, lookup, and watchlist`() {
        var openedUrl = ""
        val state = FinanceUiState(
            watchlist = listOf(
                WatchlistItem(
                    symbol = "GOOGL",
                    exchange = "NASDAQ",
                    displayName = "Alphabet",
                    shares = 2.0,
                    costBasisPerShare = 150.0,
                    currentPrice = 180.0
                )
            ),
            fxRates = FxRatesSnapshot(
                baseCurrency = "USD",
                date = "2026-12-30",
                rates = mapOf("USD" to 1.0, "EUR" to 0.9),
                isLive = true
            ),
            homeCurrency = "EUR"
        )
        composeTestRule.setContent {
            VaultPassTheme {
                FinanceHubScreen(
                    uiState = state,
                    passCurrencyTotals = listOf(UnitTotal(ValueUnit.USD, 100.0, 1)),
                    onBack = {},
                    onRefreshFx = {},
                    onHomeCurrencyChange = {},
                    onAddWatchlistItem = {},
                    onDeleteWatchlistItem = {},
                    onImportCsv = {},
                    onOpenUrl = { openedUrl = it }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("90.00 EUR").assertIsDisplayed()
        composeTestRule.onNodeWithTag("finance_hub_list").performScrollToNode(hasTestTag("finance_open_home_button"))
        composeTestRule.onNodeWithTag("finance_open_home_button").performClick()
        assertEquals("https://www.google.com/finance/", openedUrl)
    }

    private fun testPass(
        id: String = "p1",
        title: String = "Sample Pass",
        category: PassCategory = PassCategory.LOYALTY,
        primaryValue: String = "CODE123",
        secondaryValue: String = "",
        valueAmount: Double? = null,
        valueUnit: ValueUnit = ValueUnit.NONE
    ) = DecryptedPass(
        id = id,
        title = title,
        issuer = "Issuer",
        category = category,
        barcodeKind = if (primaryValue.isNotBlank()) BarcodeKind.QR_CODE else BarcodeKind.NONE,
        holderName = "",
        primaryValue = primaryValue,
        secondaryValue = secondaryValue,
        expiry = "",
        notes = "",
        source = PassSource.WALLET_WEB,
        isPinned = false,
        isFromGoogleWallet = true,
        attachedFileId = null,
        createdAt = 1L,
        updatedAt = 1L,
        valueAmount = valueAmount,
        valueUnit = valueUnit
    )
}
