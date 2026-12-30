package com.example.data

import android.content.Context
import com.example.security.VaultCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

data class WatchlistItem(
    val id: String = UUID.randomUUID().toString(),
    val symbol: String,
    val exchange: String = "NASDAQ",
    val displayName: String = "",
    val shares: Double = 0.0,
    val costBasisPerShare: Double = 0.0,
    val currentPrice: Double = 0.0,
    val currency: String = "USD",
    val updatedAt: Long = System.currentTimeMillis()
) {
    val marketValue: Double get() = (shares * currentPrice).takeIf { it.isFinite() } ?: 0.0
    val costBasisTotal: Double get() = (shares * costBasisPerShare).takeIf { it.isFinite() } ?: 0.0
    val gainLossAmount: Double get() = marketValue - costBasisTotal
    val gainLossPercent: Double?
        get() = if (costBasisTotal > 0.0) ((gainLossAmount / costBasisTotal) * 100.0).takeIf { it.isFinite() } else null

    fun googleFinanceUrl(): String {
        val cleanSym = symbol.trim().uppercase(Locale.US)
        val cleanExch = exchange.trim().uppercase(Locale.US)
        val query = if (cleanSym.contains(":") || cleanExch.isBlank()) cleanSym else "$cleanSym:$cleanExch"
        return "https://www.google.com/finance/quote/${URLEncoder.encode(query, "UTF-8")}"
    }
}

data class FxRatesSnapshot(
    val baseCurrency: String,
    val date: String,
    val rates: Map<String, Double>,
    val isLive: Boolean
) {
    fun convert(amount: Double, from: String, to: String): Double? {
        if (!amount.isFinite()) return null
        val f = from.uppercase(Locale.US)
        val t = to.uppercase(Locale.US)
        if (f == t) return amount
        val base = baseCurrency.uppercase(Locale.US)
        val inBase = when {
            f == base -> amount
            else -> {
                val r = rates[f] ?: return null
                if (r <= 0.0) return null
                amount / r
            }
        }
        return when {
            t == base -> inBase
            else -> {
                val r = rates[t] ?: return null
                inBase * r
            }
        }
    }
}

object FinanceRepository {
    const val GOOGLE_FINANCE_HOME_URL = "https://www.google.com/finance/"
    val SUPPORTED_CURRENCIES = listOf("USD", "EUR", "GBP", "CAD", "AUD", "JPY", "CHF", "CNY", "INR", "MXN")

    private const val WATCHLIST_FILE_NAME = "finance_watchlist.enc"
    private const val FX_CACHE_FILE_NAME = "fx_rates_cache.json"

    fun googleFinanceSearchUrl(query: String): String {
        val clean = query.trim().uppercase(Locale.US)
        if (clean.isEmpty()) return GOOGLE_FINANCE_HOME_URL
        return if (clean.contains(":")) {
            "https://www.google.com/finance/quote/${URLEncoder.encode(clean, "UTF-8")}"
        } else {
            "https://www.google.com/finance/quote/${URLEncoder.encode(clean, "UTF-8")}:NASDAQ"
        }
    }

    suspend fun loadWatchlist(context: Context): List<WatchlistItem> = withContext(Dispatchers.IO) {
        val file = File(context.filesDir, WATCHLIST_FILE_NAME)
        if (!file.exists()) return@withContext emptyList()
        runCatching {
            val encrypted = file.readText(Charsets.UTF_8)
            val json = VaultCrypto.decryptString(encrypted)
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val symbol = o.optString("symbol").trim().uppercase(Locale.US)
                    if (symbol.isEmpty()) continue
                    add(
                        WatchlistItem(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            symbol = symbol,
                            exchange = o.optString("exchange", "NASDAQ").trim().uppercase(Locale.US),
                            displayName = o.optString("displayName").trim(),
                            shares = o.optDouble("shares", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                            costBasisPerShare = o.optDouble("costBasisPerShare", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                            currentPrice = o.optDouble("currentPrice", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                            currency = o.optString("currency", "USD").trim().uppercase(Locale.US).ifBlank { "USD" },
                            updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveWatchlist(context: Context, items: List<WatchlistItem>): Unit = withContext(Dispatchers.IO) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("symbol", item.symbol.trim().uppercase(Locale.US))
                    put("exchange", item.exchange.trim().uppercase(Locale.US))
                    put("displayName", item.displayName.trim())
                    put("shares", item.shares)
                    put("costBasisPerShare", item.costBasisPerShare)
                    put("currentPrice", item.currentPrice)
                    put("currency", item.currency.trim().uppercase(Locale.US))
                    put("updatedAt", item.updatedAt)
                }
            )
        }
        val encrypted = VaultCrypto.encryptString(arr.toString())
        File(context.filesDir, WATCHLIST_FILE_NAME).writeText(encrypted, Charsets.UTF_8)
    }

    fun clearWatchlistFile(context: Context) {
        runCatching { File(context.filesDir, WATCHLIST_FILE_NAME).delete() }
        runCatching { File(context.filesDir, FX_CACHE_FILE_NAME).delete() }
    }

    /**
     * Parses CSV exports (including Google Sheets GOOGLEFINANCE() exports) into watchlist entries.
     * Accepted header columns: symbol/ticker, exchange, name, shares/qty/quantity, cost/basis, price, currency.
     */
    fun parseWatchlistCsv(csvText: String): List<WatchlistItem> {
        val lines = csvText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val header = splitCsvLine(lines.first()).map { it.lowercase(Locale.US).trim() }
        val symIdx = header.indexOfFirst { it in setOf("symbol", "ticker", "code") }
        val hasHeader = symIdx >= 0
        val startRow = if (hasHeader) 1 else 0

        val exchIdx = if (hasHeader) header.indexOfFirst { "exchange" in it || "market" in it } else 1
        val nameIdx = if (hasHeader) header.indexOfFirst { "name" in it || "company" in it || "title" in it } else 2
        val sharesIdx = if (hasHeader) header.indexOfFirst { "share" in it || "qty" in it || "quantity" in it || "units" in it } else 3
        val costIdx = if (hasHeader) header.indexOfFirst { "cost" in it || "basis" in it || "avg" in it } else 4
        val priceIdx = if (hasHeader) header.indexOfFirst { "price" in it || "last" in it || "close" in it } else 5
        val currIdx = if (hasHeader) header.indexOfFirst { "curr" in it } else 6
        val effectiveSymIdx = if (hasHeader) symIdx else 0

        return buildList {
            for (i in startRow until lines.size) {
                val cols = splitCsvLine(lines[i])
                val rawSym = cols.getOrNull(effectiveSymIdx)?.trim().orEmpty().uppercase(Locale.US)
                if (rawSym.isEmpty()) continue
                val symbolPart: String
                val parsedExch: String
                if (rawSym.contains(":")) {
                    parsedExch = rawSym.substringBefore(":").trim()
                    symbolPart = rawSym.substringAfter(":").trim()
                } else {
                    symbolPart = rawSym
                    parsedExch = cols.getOrNull(exchIdx)?.trim()?.uppercase(Locale.US).orEmpty().ifBlank { "NASDAQ" }
                }
                if (symbolPart.isEmpty() || symbolPart.length > 16) continue
                add(
                    WatchlistItem(
                        symbol = symbolPart,
                        exchange = parsedExch,
                        displayName = cols.getOrNull(nameIdx)?.trim().orEmpty(),
                        shares = parseDoubleCol(cols.getOrNull(sharesIdx)),
                        costBasisPerShare = parseDoubleCol(cols.getOrNull(costIdx)),
                        currentPrice = parseDoubleCol(cols.getOrNull(priceIdx)),
                        currency = cols.getOrNull(currIdx)?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 3 } ?: "USD"
                    )
                )
            }
        }
    }

    /**
     * Fetches live public fiat exchange rates from the keyless ECB-backed Frankfurter API.
     * Falls back cleanly to cached rates if offline.
     */
    suspend fun fetchFxRates(context: Context, baseCurrency: String = "USD"): FxRatesSnapshot = withContext(Dispatchers.IO) {
        val base = baseCurrency.uppercase(Locale.US).takeIf { it.length == 3 } ?: "USD"
        val targets = SUPPORTED_CURRENCIES.filter { it != base }.joinToString(",")
        val live = runCatching {
            val url = URL("https://api.frankfurter.app/latest?from=$base&to=$targets")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
            }
            try {
                if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(body)
                val date = json.optString("date", "")
                val ratesObj = json.optJSONObject("rates") ?: JSONObject()
                val map = buildMap {
                    put(base, 1.0)
                    val keys = ratesObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = ratesObj.optDouble(k)
                        if (v.isFinite() && v > 0.0) put(k.uppercase(Locale.US), v)
                    }
                }
                File(context.filesDir, FX_CACHE_FILE_NAME).writeText(body, Charsets.UTF_8)
                FxRatesSnapshot(baseCurrency = json.optString("base", base), date = date, rates = map, isLive = true)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()

        if (live != null) return@withContext live

        val cached = runCatching {
            val file = File(context.filesDir, FX_CACHE_FILE_NAME)
            if (!file.exists()) return@runCatching null
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val cBase = json.optString("base", "USD").uppercase(Locale.US)
            val ratesObj = json.optJSONObject("rates") ?: return@runCatching null
            val map = buildMap {
                put(cBase, 1.0)
                val keys = ratesObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = ratesObj.optDouble(k)
                    if (v.isFinite() && v > 0.0) put(k.uppercase(Locale.US), v)
                }
            }
            FxRatesSnapshot(baseCurrency = cBase, date = json.optString("date", "cached"), rates = map, isLive = false)
        }.getOrNull()

        cached ?: FxRatesSnapshot(
            baseCurrency = "USD",
            date = "offline",
            rates = mapOf("USD" to 1.0),
            isLive = false
        )
    }

    private fun parseDoubleCol(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val cleaned = raw.replace(Regex("[^0-9.\\-]"), "")
        return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    }

    private fun splitCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    result.add(cur.toString())
                    cur.clear()
                }
                else -> cur.append(ch)
            }
        }
        result.add(cur.toString())
        return result
    }
}
