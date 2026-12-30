package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.FinanceRepository
import com.example.data.FxRatesSnapshot
import com.example.data.WatchlistItem
import com.example.ui.UnitTotal
import java.util.Locale

data class FinanceUiState(
    val watchlist: List<WatchlistItem> = emptyList(),
    val fxRates: FxRatesSnapshot? = null,
    val isLoadingFx: Boolean = false,
    val homeCurrency: String = "USD"
) {
    val totalMarketValue: Double get() = watchlist.sumOf { it.marketValue }
    val totalCostBasis: Double get() = watchlist.sumOf { it.costBasisTotal }
    val totalGainLoss: Double get() = totalMarketValue - totalCostBasis
    val totalGainLossPercent: Double?
        get() = if (totalCostBasis > 0.0) (totalGainLoss / totalCostBasis) * 100.0 else null
}

@Composable
fun FinanceHubScreen(
    uiState: FinanceUiState,
    passCurrencyTotals: List<UnitTotal>,
    onBack: () -> Unit,
    onRefreshFx: (String) -> Unit,
    onHomeCurrencyChange: (String) -> Unit,
    onAddWatchlistItem: (WatchlistItem) -> Unit,
    onDeleteWatchlistItem: (String) -> Unit,
    onImportCsv: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    var tickerQuery by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    var convAmount by remember { mutableStateOf("100") }
    var convFrom by remember { mutableStateOf("USD") }
    var convTo by remember { mutableStateOf("EUR") }

    val convertedVaultTotal = remember(passCurrencyTotals, uiState.fxRates, uiState.homeCurrency) {
        val fx = uiState.fxRates ?: return@remember null
        var sum = 0.0
        var any = false
        passCurrencyTotals.forEach { t ->
            if (t.unit.isCurrency) {
                val c = fx.convert(t.total, t.unit.name, uiState.homeCurrency)
                if (c != null) {
                    sum += c
                    any = true
                }
            }
        }
        if (any) sum else null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .testTag("finance_hub_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(onClick = onBack, modifier = Modifier.testTag("finance_back_button")) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Finance & FX Hub",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Google Finance lookup, live FX & encrypted watchlist",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = { onRefreshFx(uiState.homeCurrency) },
                        modifier = Modifier.testTag("finance_refresh_fx_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Refresh live exchange rates",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (uiState.isLoadingFx) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // Creator Program policy transparency notice
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Read-only companion for Google Finance & multi-currency pass totals. Cryptocurrency wallets, exchanges, NFTs, live bank links, and brokerage trading are excluded for Google Play Creator Program compliance.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Unified Pass Currency Value Summary
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Converted Alt Vault Value",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = uiState.fxRates?.let {
                                    if (it.isLive) "Live · ${it.date}" else "Offline · ${it.date}"
                                } ?: "Tap refresh",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = if (convertedVaultTotal != null) {
                                String.format(Locale.US, "%.2f %s", convertedVaultTotal, uiState.homeCurrency)
                            } else {
                                "No currency passes recorded yet"
                            },
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(FinanceRepository.SUPPORTED_CURRENCIES.take(6)) { code ->
                                FilterChip(
                                    selected = uiState.homeCurrency == code,
                                    onClick = { onHomeCurrencyChange(code) },
                                    label = { Text(code) },
                                    modifier = Modifier.testTag("finance_home_${code.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            // Google Finance Quick Quote Lookup
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.TrendingUp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Google Finance Lookup",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = tickerQuery,
                                onValueChange = { tickerQuery = it.uppercase(Locale.US) },
                                placeholder = { Text("GOOGL, AAPL, VOO:NYSEARCA") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("finance_ticker_search_input")
                            )
                            Button(
                                onClick = {
                                    onOpenUrl(FinanceRepository.googleFinanceSearchUrl(tickerQuery))
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("finance_open_google_button")
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.Launch, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                        OutlinedButton(
                            onClick = { onOpenUrl(FinanceRepository.GOOGLE_FINANCE_HOME_URL) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("finance_open_home_button")
                        ) {
                            Text("Open Google Finance Portfolio & Markets")
                        }
                    }
                }
            }

            // Live Currency Converter
            item {
                val amt = convAmount.toDoubleOrNull() ?: 0.0
                val converted = uiState.fxRates?.convert(amt, convFrom, convTo)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CurrencyExchange,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Currency Converter",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = convAmount,
                                onValueChange = { s -> convAmount = s.filter { it.isDigit() || it == '.' } },
                                label = { Text("Amount ($convFrom)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("finance_fx_amount_input")
                            )
                            IconButton(
                                onClick = {
                                    val old = convFrom
                                    convFrom = convTo
                                    convTo = old
                                },
                                modifier = Modifier.testTag("finance_fx_swap_button")
                            ) {
                                Icon(Icons.Outlined.SwapHoriz, contentDescription = "Swap currencies")
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(convTo, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = if (converted != null) String.format(Locale.US, "%.2f", converted) else "—",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(FinanceRepository.SUPPORTED_CURRENCIES) { code ->
                                FilterChip(
                                    selected = convTo == code,
                                    onClick = { convTo = code },
                                    label = { Text(code) }
                                )
                            }
                        }
                    }
                }
            }

            // Encrypted Watchlist Header & Summary
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "Encrypted Watchlist",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "AES-256 local portfolio & Google Sheets CSV import",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (uiState.watchlist.isNotEmpty()) {
                            val gl = uiState.totalGainLoss
                            val glPct = uiState.totalGainLossPercent
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text("Est. Value", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = String.format(Locale.US, "$%,.2f", uiState.totalMarketValue),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text("Total P/L", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    val sign = if (gl >= 0) "+" else "-"
                                    val pctStr = glPct?.let { String.format(Locale.US, " (%s%.1f%%)", sign, kotlin.math.abs(it)) }.orEmpty()
                                    Text(
                                        text = String.format(Locale.US, "%s$%,.2f%s", sign, kotlin.math.abs(gl), pctStr),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (gl >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { showAddDialog = true },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("finance_add_ticker_button")
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Add Ticker")
                            }
                            OutlinedButton(
                                onClick = onImportCsv,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("finance_import_csv_button")
                            ) {
                                Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Import CSV")
                            }
                        }
                    }
                }
            }

            items(uiState.watchlist, key = { it.id }) { item ->
                WatchlistItemCard(
                    item = item,
                    onOpenGoogleFinance = { onOpenUrl(item.googleFinanceUrl()) },
                    onDelete = { onDeleteWatchlistItem(item.id) }
                )
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    if (showAddDialog) {
        AddWatchlistDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { newItem ->
                showAddDialog = false
                onAddWatchlistItem(newItem)
            }
        )
    }
}

@Composable
private fun WatchlistItemCard(
    item: WatchlistItem,
    onOpenGoogleFinance: () -> Unit,
    onDelete: () -> Unit
) {
    val gl = item.gainLossAmount
    val pct = item.gainLossPercent
    Surface(
        onClick = onOpenGoogleFinance,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("watchlist_item_${item.symbol.lowercase()}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${item.symbol} · ${item.exchange}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val subtitle = buildString {
                    if (item.displayName.isNotBlank()) append("${item.displayName} · ")
                    append(String.format(Locale.US, "%.2f sh @ %.2f %s", item.shares, item.currentPrice, item.currency))
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = String.format(Locale.US, "$%,.2f", item.marketValue),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (pct != null) {
                        val sign = if (gl >= 0) "+" else "-"
                        Text(
                            text = String.format(Locale.US, "%s%.1f%%", sign, kotlin.math.abs(pct)),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (gl >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Remove ${item.symbol}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AddWatchlistDialog(
    onDismiss: () -> Unit,
    onConfirm: (WatchlistItem) -> Unit
) {
    var symbol by remember { mutableStateOf("") }
    var exchange by remember { mutableStateOf("NASDAQ") }
    var name by remember { mutableStateOf("") }
    var shares by remember { mutableStateOf("") }
    var cost by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text("Add Market Ticker") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = symbol,
                        onValueChange = { symbol = it.uppercase(Locale.US) },
                        label = { Text("Ticker *") },
                        placeholder = { Text("GOOGL") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("watchlist_symbol_input")
                    )
                    OutlinedTextField(
                        value = exchange,
                        onValueChange = { exchange = it.uppercase(Locale.US) },
                        label = { Text("Exchange") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = shares,
                        onValueChange = { s -> shares = s.filter { it.isDigit() || it == '.' } },
                        label = { Text("Shares") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = cost,
                        onValueChange = { s -> cost = s.filter { it.isDigit() || it == '.' } },
                        label = { Text("Avg Cost") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = price,
                    onValueChange = { s -> price = s.filter { it.isDigit() || it == '.' } },
                    label = { Text("Current Price") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        WatchlistItem(
                            symbol = symbol.trim(),
                            exchange = exchange.trim().ifBlank { "NASDAQ" },
                            displayName = name.trim(),
                            shares = shares.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0,
                            costBasisPerShare = cost.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0,
                            currentPrice = price.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                        )
                    )
                },
                enabled = symbol.isNotBlank(),
                modifier = Modifier.testTag("watchlist_dialog_save_button")
            ) {
                Text("Encrypt & Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
