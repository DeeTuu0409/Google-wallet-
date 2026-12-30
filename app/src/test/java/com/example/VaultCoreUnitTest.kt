package com.example

import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import com.example.ai.VaultAiViewModel
import com.example.data.BarcodeKind
import com.example.data.DecryptedPass
import com.example.data.FinanceRepository
import com.example.data.FxRatesSnapshot
import com.example.data.GoogleWalletWebImporter
import com.example.data.PassCategory
import com.example.data.PassEntity
import com.example.data.PassMigrationScanner
import com.example.data.PassSource
import com.example.data.ScanSourceType
import com.example.data.UniversalFileImporter
import com.example.data.ValueUnit
import com.example.data.VaultSettings
import com.example.data.formatByteSize
import com.example.data.formatValueWithUnit
import com.example.security.BarcodeEngine
import com.example.security.VaultCrypto
import com.example.ui.VaultUiState
import com.example.ui.WalletChecklistCatalog
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VaultCoreUnitTest {

    // ---- VaultCrypto ----

    @Test
    fun `password backup encrypt and decrypt roundtrip succeeds`() {
        val secret = "VaultPass secret payload 12345".toByteArray(Charsets.UTF_8)
        val encrypted = VaultCrypto.encryptWithPassword(secret, "strongPass99".toCharArray())
        assertFalse("Ciphertext must differ from plaintext", secret.contentEquals(encrypted))

        val decrypted = VaultCrypto.decryptWithPassword(encrypted, "strongPass99".toCharArray())
        assertArrayEquals(secret, decrypted)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `encryptWithPassword rejects empty password`() {
        VaultCrypto.encryptWithPassword("data".toByteArray(), CharArray(0))
    }

    @Test
    fun `decryptWithPassword fails on wrong password or tampered bytes`() {
        val encrypted = VaultCrypto.encryptWithPassword("hello".toByteArray(), "correctPW".toCharArray())
        val wrongResult = runCatching {
            VaultCrypto.decryptWithPassword(encrypted, "wrongPW".toCharArray())
        }
        assertTrue("Expected failure on wrong password", wrongResult.isFailure)

        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()
        val tamperedResult = runCatching {
            VaultCrypto.decryptWithPassword(tampered, "correctPW".toCharArray())
        }
        assertTrue("Expected failure on tampered ciphertext", tamperedResult.isFailure)
    }

    @Test
    fun `sha256Hex returns known NIST digest`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            VaultCrypto.sha256Hex("abc".toByteArray(Charsets.UTF_8))
        )
    }

    // ---- VaultModels ----

    @Test
    fun `formatValueWithUnit handles negative currencies, points, and non-finite safely`() {
        assertEquals("-$12.50", formatValueWithUnit(-12.5, ValueUnit.USD))
        assertEquals("€1,234.50", formatValueWithUnit(1234.5, ValueUnit.EUR))
        assertEquals("2,500 pts", formatValueWithUnit(2500.0, ValueUnit.POINTS))
        assertEquals("12.5 mi", formatValueWithUnit(12.5, ValueUnit.MILES))
        assertEquals("$0.00", formatValueWithUnit(Double.NaN, ValueUnit.USD))
    }

    @Test
    fun `DecryptedPass maskedPrimary and JSON roundtrip`() {
        val pass = samplePass(
            category = PassCategory.PAYMENT,
            primaryValue = "4111222233334444",
            valueAmount = 150.75,
            valueUnit = ValueUnit.USD
        )
        assertEquals("•••• •••• •••• 4444", pass.maskedPrimary())
        assertEquals("$150.75", pass.formattedValue())

        val entity = PassEntity(
            id = pass.id,
            title = pass.title,
            issuer = pass.issuer,
            category = pass.category.name,
            barcodeKind = pass.barcodeKind.name,
            encryptedPayload = "",
            source = pass.source.name,
            isPinned = true,
            isFromGoogleWallet = true,
            createdAt = pass.createdAt,
            updatedAt = pass.updatedAt
        )
        val restored = DecryptedPass.fromPayloadJson(entity, pass.toPayloadJson())
        assertEquals(pass.primaryValue, restored.primaryValue)
        assertEquals(pass.valueAmount!!, restored.valueAmount!!, 0.001)
        assertEquals(ValueUnit.USD, restored.valueUnit)
        assertNull(samplePass(valueAmount = Double.POSITIVE_INFINITY, valueUnit = ValueUnit.USD).formattedValue())
    }

    @Test
    fun `formatByteSize clamps negative sizes and formats units`() {
        assertEquals("0 B", formatByteSize(-5))
        assertEquals("512 B", formatByteSize(512))
        assertEquals("2.0 KB", formatByteSize(2048))
        assertEquals("1.50 MB", formatByteSize((1.5 * 1024 * 1024).toLong()))
    }

    // ---- VaultUiState ----

    @Test
    fun `securityScorePercent reflects all security controls`() {
        val full = VaultUiState(
            keystoreActive = true,
            settings = VaultSettings(
                biometricLockEnabled = true,
                requireBiometricForSensitive = true,
                requireBiometricForFileAccess = true,
                blockScreenshots = true,
                autoLockSeconds = 60,
                clearClipboardSeconds = 30,
                completedChecklistIds = WalletChecklistCatalog.steps.map { it.id }.toSet()
            )
        )
        assertEquals(100, full.securityScorePercent)

        val lowered = full.copy(
            settings = full.settings.copy(
                requireBiometricForSensitive = false,
                requireBiometricForFileAccess = false,
                clearClipboardSeconds = 0
            )
        )
        assertEquals(75, lowered.securityScorePercent)
    }

    @Test
    fun `filteredPasses searches holderName and expiry and aggregates loyalty totals`() {
        val p1 = samplePass(id = "1", title = "Starbucks", category = PassCategory.LOYALTY, holderName = "Alex Mercer", expiry = "2027-08", valueAmount = 1200.0, valueUnit = ValueUnit.POINTS)
        val p2 = samplePass(id = "2", title = "Gift Card", category = PassCategory.PAYMENT, valueAmount = 50.0, valueUnit = ValueUnit.USD)
        val state = VaultUiState(passes = listOf(p1, p2), passSearchQuery = "mercer")
        assertEquals(listOf("1"), state.filteredPasses.map { it.id })
        assertEquals(listOf("1"), state.copy(passSearchQuery = "2027-08").filteredPasses.map { it.id })
        assertEquals("1,200 pts", state.loyaltyTotalsByUnit.first().formatted())
        assertEquals(2, state.allPassTotalsByUnit.size)
    }

    // ---- UniversalFileImporter ----

    @Test
    fun `sanitizeFileName strips traversal and illegal chars`() {
        assertEquals("ticket.pkpass", UniversalFileImporter.sanitizeFileName("../../etc/ticket.pkpass"))
        assertEquals("my_pass_.json", UniversalFileImporter.sanitizeFileName("my:pass?.json"))
        assertEquals("imported_file", UniversalFileImporter.sanitizeFileName("   ...   "))
    }

    @Test
    fun `extractPassesFromBytes parses pkpass zip with balance`() {
        val passJson = """
            {
              "organizationName": "CoffeeCo",
              "description": "CoffeeCo Rewards",
              "serialNumber": "SN-9988",
              "expirationDate": "2028-01-15T00:00:00Z",
              "barcodes": [{"message": "CC-123456", "format": "PKBarcodeFormatQR"}],
              "storeCard": {
                "primaryFields": [{"label": "Points", "value": "850 pts"}]
              }
            }
        """.trimIndent()
        val zipBytes = createZip(mapOf("pass.json" to passJson.toByteArray(Charsets.UTF_8)))
        val passes = UniversalFileImporter.extractPassesFromBytes(zipBytes, "reward.pkpass", "pkpass", "application/vnd.apple.pkpass", "f1")
        assertEquals(1, passes.size)
        assertEquals("CoffeeCo Rewards", passes[0].title)
        assertEquals(PassCategory.LOYALTY, passes[0].category)
        assertEquals(BarcodeKind.QR_CODE, passes[0].barcodeKind)
        assertEquals("CC-123456", passes[0].primaryValue)
        assertEquals(850.0, passes[0].valueAmount!!, 0.01)
        assertEquals(ValueUnit.POINTS, passes[0].valueUnit)
        assertEquals("2028-01-15", passes[0].expiry)
    }

    @Test
    fun `extractPassesFromBytes parses CSV category synonyms including ID and Flight`() {
        val csv = """
            title,issuer,code,category,balance
            My Passport,Gov,P123,ID,
            NYC Trip,Delta,DL45,Flight,5000 miles
            Club Gym,Equinox,EQ9,Gym,
        """.trimIndent()
        val passes = UniversalFileImporter.extractPassesFromBytes(csv.toByteArray(), "passes.csv", "csv", "text/csv", "f2")
        assertEquals(3, passes.size)
        assertEquals(PassCategory.ID_DOCUMENT, passes[0].category)
        assertEquals(PassCategory.BOARDING, passes[1].category)
        assertEquals(ValueUnit.MILES, passes[1].valueUnit)
        assertEquals(PassCategory.MEMBERSHIP, passes[2].category)
    }

    @Test
    fun `extractPassesFromBytes parses ICS and VCF`() {
        val ics = "BEGIN:VEVENT\nSUMMARY:Tech Summit\nLOCATION:SF Hall\nDTSTART:20270510T090000Z\nUID:EVT-42\nEND:VEVENT"
        val icsPasses = UniversalFileImporter.extractPassesFromBytes(ics.toByteArray(), "summit.ics", "ics", "text/calendar", "f3")
        assertEquals(1, icsPasses.size)
        assertEquals("Tech Summit", icsPasses[0].title)
        assertEquals(PassCategory.EVENT, icsPasses[0].category)

        val vcf = "BEGIN:VCARD\nFN:Jordan Lee\nORG:Vault Lab\nTEL:+15551234\nEND:VCARD"
        val vcfPasses = UniversalFileImporter.extractPassesFromBytes(vcf.toByteArray(), "card.vcf", "vcf", "text/vcard", "f4")
        assertEquals(1, vcfPasses.size)
        assertEquals("Jordan Lee", vcfPasses[0].title)
        assertEquals(PassCategory.MEMBERSHIP, vcfPasses[0].category)
    }

    // ---- GoogleWalletWebImporter ----

    @Test
    fun `GoogleWalletWebImporter decodes Save JWT link with loyalty points and gift card PAN masking`() {
        val header = Base64.encodeToString("""{"alg":"RS256","typ":"JWT"}""".toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val payloadJson = """
            {
              "payload": {
                "loyaltyObjects": [{
                  "id": "iss.loy1",
                  "issuerName": "Roast Cafe",
                  "programName": "Roast Rewards",
                  "accountId": "RC-7788",
                  "barcode": {"type": "QR_CODE", "value": "RC-7788"},
                  "loyaltyPoints": {"balance": {"int": 1450}}
                }],
                "giftCardObjects": [{
                  "id": "iss.gc1",
                  "merchantName": "MegaMart",
                  "cardNumber": "4111111111111111",
                  "balance": {"currencyCode": "EUR", "micros": 25500000}
                }],
                "eventTicketObjects": [{
                  "eventName": {"defaultValue": {"value": "Indie Night"}},
                  "seatInfo": {"section": {"defaultValue": {"value": "A"}}, "row": {"defaultValue": {"value": "4"}}, "seat": {"defaultValue": {"value": "12"}}},
                  "barcode": {"type": "AZTEC", "value": "TIX-901"}
                }]
              }
            }
        """.trimIndent()
        val payload = Base64.encodeToString(payloadJson.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val link = "Check out https://pay.google.com/gp/v/save/$header.$payload.sig123)."

        assertTrue(GoogleWalletWebImporter.containsWalletSignal(link))
        val res = GoogleWalletWebImporter.parseSharedTextOrLink(link)
        assertEquals(1, res.detectedJwtCount)
        assertEquals(3, res.passes.size)

        val loyalty = res.passes.first { it.category == PassCategory.LOYALTY }
        assertEquals("Roast Rewards", loyalty.title)
        assertEquals(1450.0, loyalty.valueAmount!!, 0.01)
        assertEquals(ValueUnit.POINTS, loyalty.valueUnit)
        assertEquals(PassSource.WALLET_WEB, loyalty.source)

        val gift = res.passes.first { it.category == PassCategory.PAYMENT }
        assertEquals("•••• 1111", gift.primaryValue)
        assertEquals(BarcodeKind.NONE, gift.barcodeKind)
        assertEquals(25.5, gift.valueAmount!!, 0.001)
        assertEquals(ValueUnit.EUR, gift.valueUnit)

        val event = res.passes.first { it.category == PassCategory.EVENT }
        assertEquals("Indie Night", event.title)
        assertEquals(BarcodeKind.AZTEC, event.barcodeKind)
        assertTrue(event.notes.contains("Sec A · Row 4 · Seat 12"))
    }

    @Test
    fun `GoogleWalletWebImporter parses Takeout ZIP and wallet page links`() {
        val takeoutJson = """
            {
              "loyaltyObjects": [
                {"issuerName": "SkyMiles", "programName": "SkyMiles Gold", "accountId": "SM999", "points": 42000}
              ]
            }
        """.trimIndent()
        val zipBytes = createZip(mapOf("Takeout/Google Wallet/loyalty.json" to takeoutJson.toByteArray()))
        val fromZip = GoogleWalletWebImporter.parseTakeoutZipOrJson(zipBytes, "takeout.zip")
        assertEquals(1, fromZip.size)
        assertEquals("SkyMiles Gold", fromZip[0].title)
        assertEquals(42000.0, fromZip[0].valueAmount!!, 0.01)
        assertEquals(ValueUnit.POINTS, fromZip[0].valueUnit)

        val linkOnly = GoogleWalletWebImporter.parseSharedTextOrLink("https://wallet.google.com/wallet/passes/loyalty123")
        assertEquals(1, linkOnly.passes.size)
        assertEquals(PassSource.WALLET_WEB, linkOnly.passes[0].source)

        assertTrue(GoogleWalletWebImporter.containsWalletSignal("""{"transitObjects":[]}"""))
        assertTrue(GoogleWalletWebImporter.containsWalletSignal("""{"offerObjects":[]}"""))
    }

    // ---- PassMigrationScanner ----

    @Test
    fun `parseEmailOrTextForPasses extracts confirmation code, value, expiry, wallet url, and detects duplicate`() {
        val email = """
            Subject: Your Delta Boarding Pass
            From: Delta Air Lines <no-reply@delta.com>
            <html><body>
            <p>Confirmation Code: DLX992</p>
            <p>Balance: $120.50</p>
            <p>Event Date: 2027-03-14</p>
            <p>Save here: https://pay.google.com/gp/v/save/abc123).</p>
            </body></html>
        """.trimIndent()

        val found = PassMigrationScanner.parseEmailOrTextForPasses(
            text = email,
            fileName = "delta.eml",
            uri = Uri.parse("content://test/delta.eml"),
            sourceType = ScanSourceType.EMAIL,
            existingPasses = emptyList()
        )
        assertEquals(1, found.size)
        val cand = found[0]
        assertEquals("DLX992", cand.pass.primaryValue)
        assertEquals(PassCategory.BOARDING, cand.pass.category)
        assertEquals("2027-03-14", cand.pass.expiry)
        assertEquals("https://pay.google.com/gp/v/save/abc123", cand.walletSaveUrl)
        assertFalse(cand.isDuplicate)

        val dupFound = PassMigrationScanner.parseEmailOrTextForPasses(
            text = email,
            fileName = "delta.eml",
            uri = Uri.parse("content://test/delta.eml"),
            sourceType = ScanSourceType.EMAIL,
            existingPasses = listOf(cand.pass)
        )
        assertTrue(dupFound[0].isDuplicate)
        assertFalse(dupFound[0].isSelected)
    }

    // ---- VaultAiViewModel ----

    @Test
    fun `VaultAiViewModel Luhn PAN redaction and batch JSON parsing work safely`() {
        assertTrue(VaultAiViewModel.passesLuhnCheck("4111111111111111"))
        assertFalse(VaultAiViewModel.passesLuhnCheck("4111111111111112"))
        assertEquals("•••• 1111", VaultAiViewModel.redactPaymentCardPan("4111 1111 1111 1111"))
        assertEquals("CONF-ABC123", VaultAiViewModel.redactPaymentCardPan("CONF-ABC123"))

        val batchJson = """
            {
              "summary": "Found two items.",
              "passes": [
                {
                  "title": "Concert Pass",
                  "issuer": "LiveNation",
                  "category": "EVENT",
                  "barcodeKind": "QR_CODE",
                  "primaryValue": "LN-7744",
                  "valueAmount": 89.5,
                  "valueUnit": "USD",
                  "summary": "Concert ticket"
                },
                {
                  "title": "Exposed Card",
                  "issuer": "Bank",
                  "category": "PAYMENT",
                  "barcodeKind": "CODE_128",
                  "primaryValue": "4111111111111111",
                  "valueUnit": "NONE",
                  "summary": "Card"
                }
              ]
            }
        """.trimIndent()
        val (passes, summary) = VaultAiViewModel.parseBatchExtractedJson(batchJson)
        assertEquals("Found two items.", summary)
        assertEquals(2, passes.size)
        assertEquals("LN-7744", passes[0].primaryValue)
        assertEquals("•••• 1111", passes[1].primaryValue)
        assertEquals(BarcodeKind.NONE, passes[1].barcodeKind)

        val badResult = runCatching { VaultAiViewModel.parseExtractedPassJson("{not valid json") }
        assertTrue(badResult.isFailure)
    }

    // ---- BarcodeEngine ----

    @Test
    fun `BarcodeEngine encodes and decodes QR and Code 128 roundtrip`() {
        for ((kind, payload) in listOf(
            BarcodeKind.QR_CODE to "VAULTPASS-QR-2027",
            BarcodeKind.CODE_128 to "VP123456789"
        )) {
            val bitmap = BarcodeEngine.generateBarcodeBitmap(payload, kind, widthPx = 420, heightPx = 420)
            assertNotNull("Expected bitmap for $kind", bitmap)
            val stream = ByteArrayOutputStream()
            bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, stream)
            val decoded = BarcodeEngine.decodeFromImageBytes(stream.toByteArray())
            assertNotNull("Expected decode for $kind", decoded)
            assertEquals(payload, decoded!!.content)
            assertEquals(kind, decoded.kind)
        }
    }

    @Test
    fun `BarcodeEngine smartParseScannedPayload detects WiFi, Wallet links, and masks PANs`() {
        val wifi = BarcodeEngine.smartParseScannedPayload("WIFI:T:WPA;S:AirportGuest;P:secret123;;", BarcodeKind.QR_CODE)
        assertEquals("Wi-Fi: AirportGuest", wifi.pass.title)
        assertEquals("secret123", wifi.pass.secondaryValue)
        assertFalse(wifi.isWalletWebLink)

        val wallet = BarcodeEngine.smartParseScannedPayload("https://wallet.google.com/wallet/passes/abc", BarcodeKind.QR_CODE)
        assertTrue(wallet.isWalletWebLink)
        assertEquals(PassSource.WALLET_WEB, wallet.pass.source)

        val pan = BarcodeEngine.smartParseScannedPayload("4539148803436467", BarcodeKind.CODE_128)
        assertEquals("•••• 6467", pan.pass.primaryValue)
        assertEquals(PassCategory.PAYMENT, pan.pass.category)
        assertEquals(BarcodeKind.NONE, pan.pass.barcodeKind)
    }

    @Test
    fun `FinanceRepository parses Google Finance CSV, converts FX rates, and builds quote URLs`() {
        val csv = """
            Ticker,Exchange,Name,Shares,Cost,Price,Currency
            GOOGL,NASDAQ,Alphabet Inc.,10,140.00,185.00,USD
            NYSEARCA:VOO,,Vanguard S&P 500,5,400.00,520.00,USD
        """.trimIndent()
        val items = FinanceRepository.parseWatchlistCsv(csv)
        assertEquals(2, items.size)
        assertEquals("GOOGL", items[0].symbol)
        assertEquals(450.0, items[0].gainLossAmount, 0.01)
        assertEquals("VOO", items[1].symbol)
        assertEquals("NYSEARCA", items[1].exchange)
        assertTrue(items[0].googleFinanceUrl().contains("GOOGL%3ANASDAQ"))

        val fx = FxRatesSnapshot(
            baseCurrency = "USD",
            date = "2026-12-30",
            rates = mapOf("USD" to 1.0, "EUR" to 0.9, "GBP" to 0.8),
            isLive = true
        )
        assertEquals(90.0, fx.convert(100.0, "USD", "EUR")!!, 0.01)
        assertEquals(80.0, fx.convert(90.0, "EUR", "GBP")!!, 0.01)
    }

    // ---- Helpers ----

    private fun samplePass(
        id: String = "pass-1",
        title: String = "Test Pass",
        category: PassCategory = PassCategory.LOYALTY,
        holderName: String = "",
        primaryValue: String = "ABC123",
        expiry: String = "",
        valueAmount: Double? = null,
        valueUnit: ValueUnit = ValueUnit.NONE
    ) = DecryptedPass(
        id = id,
        title = title,
        issuer = "Issuer",
        category = category,
        barcodeKind = BarcodeKind.QR_CODE,
        holderName = holderName,
        primaryValue = primaryValue,
        secondaryValue = "",
        expiry = expiry,
        notes = "",
        source = PassSource.MANUAL,
        isPinned = false,
        isFromGoogleWallet = true,
        attachedFileId = null,
        createdAt = 1000L,
        updatedAt = 2000L,
        valueAmount = valueAmount,
        valueUnit = valueUnit
    )

    private fun createZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
