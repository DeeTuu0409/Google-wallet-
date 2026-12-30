package com.example.ui.screens

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BrightnessHigh
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.BarcodeKind
import com.example.data.DecryptedPass
import com.example.data.PassCategory
import com.example.data.PassSource
import com.example.data.ValueUnit
import com.example.security.BarcodeEngine
import com.example.ui.components.passCategoryGradient
import com.example.ui.components.passCategoryIcon
import com.example.ui.theme.Emerald300
import com.example.ui.theme.Slate300
import com.example.ui.theme.Slate50
import java.util.UUID

@Composable
fun PassDetailScreen(
    pass: DecryptedPass,
    hasAttachedFile: Boolean,
    requireBiometricToReveal: Boolean = false,
    onAuthenticateReveal: (reason: String, onSuccess: () -> Unit) -> Unit = { _, ok -> ok() },
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenAttachedFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    var revealCode by remember(pass.id) { mutableStateOf(false) }
    var boostBrightness by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val context = LocalContext.current
    DisposableEffect(boostBrightness) {
        val window = (context as? Activity)?.window
        val original = window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (boostBrightness && window != null) {
            window.attributes = window.attributes.apply { screenBrightness = 1.0f }
        }
        onDispose {
            if (window != null) {
                window.attributes = window.attributes.apply { screenBrightness = original }
            }
        }
    }

    val barcodeBitmap = remember(pass.primaryValue, pass.barcodeKind) {
        if (pass.primaryValue.isNotBlank() && pass.barcodeKind != BarcodeKind.NONE) {
            BarcodeEngine.generateBarcodeBitmap(pass.primaryValue, pass.barcodeKind)
        } else null
    }

    val gradient = passCategoryGradient(pass.category)
    val valueText = pass.formattedValue()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top Bar
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("pass_detail_back")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                    Text(
                        text = pass.category.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row {
                        IconButton(onClick = onTogglePin, modifier = Modifier.testTag("pass_detail_pin")) {
                            Icon(
                                imageVector = if (pass.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                contentDescription = stringResource(R.string.cd_pin),
                                tint = if (pass.isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = onEdit, modifier = Modifier.testTag("pass_detail_edit")) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "Edit pass"
                            )
                        }
                    }
                }
            }

            // Hero Card
            item {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    shadowElevation = 8.dp,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .background(Brush.linearGradient(gradient))
                            .padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = passCategoryIcon(pass.category),
                                    contentDescription = null,
                                    tint = Emerald300,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pass.issuer.ifBlank { pass.category.label },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Slate300
                                )
                                Text(
                                    text = pass.title,
                                    style = MaterialTheme.typography.headlineLarge,
                                    color = Slate50
                                )
                            }
                        }

                        if (valueText != null) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.12f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Balance / Value",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Slate300
                                    )
                                    Text(
                                        text = valueText,
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Emerald300
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = "SOURCE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Slate300.copy(alpha = 0.7f)
                                )
                                Text(
                                    text = pass.source.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Slate50
                                )
                            }
                            if (pass.expiry.isNotBlank()) {
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = "EXPIRES",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Slate300.copy(alpha = 0.7f)
                                    )
                                    Text(
                                        text = pass.expiry,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Slate50
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Scannable Barcode Card
            if (barcodeBitmap != null) {
                item {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = Color.White,
                        shadowElevation = 4.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Image(
                                bitmap = barcodeBitmap.asImageBitmap(),
                                contentDescription = stringResource(R.string.cd_barcode),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(
                                        if (pass.barcodeKind == BarcodeKind.CODE_128 ||
                                            pass.barcodeKind == BarcodeKind.EAN_13 ||
                                            pass.barcodeKind == BarcodeKind.PDF_417
                                        ) 140.dp else 220.dp
                                    )
                            )
                            Text(
                                text = pass.barcodeKind.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF334155)
                            )
                            TextButton(
                                onClick = { boostBrightness = !boostBrightness },
                                modifier = Modifier.testTag("boost_brightness_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.BrightnessHigh,
                                    contentDescription = null,
                                    tint = Color(0xFF059669),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (boostBrightness) "Max Brightness On" else "Boost Scan Brightness",
                                    color = Color(0xFF059669)
                                )
                            }
                        }
                    }
                }
            }

            // Protected Fields
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        SensitiveFieldRow(
                            label = "Pass Code / Number",
                            value = if (revealCode) pass.primaryValue.ifBlank { "None" } else pass.maskedPrimary(),
                            canReveal = pass.primaryValue.isNotBlank(),
                            isRevealed = revealCode,
                            onToggleReveal = {
                                if (revealCode) {
                                    revealCode = false
                                } else if (requireBiometricToReveal) {
                                    onAuthenticateReveal("Authenticate to reveal ${pass.title} number") {
                                        revealCode = true
                                    }
                                } else {
                                    revealCode = true
                                }
                            },
                            onCopy = {
                                if (!revealCode && requireBiometricToReveal) {
                                    onAuthenticateReveal("Authenticate to copy ${pass.title} number") {
                                        onCopy("code", pass.primaryValue)
                                    }
                                } else {
                                    onCopy("code", pass.primaryValue)
                                }
                            }
                        )
                        if (pass.secondaryValue.isNotBlank()) {
                            SensitiveFieldRow(
                                label = "PIN / Secondary Info",
                                value = if (revealCode) pass.secondaryValue else "••••••",
                                canReveal = pass.primaryValue.isBlank(),
                                isRevealed = revealCode,
                                onToggleReveal = {
                                    if (revealCode) {
                                        revealCode = false
                                    } else if (requireBiometricToReveal) {
                                        onAuthenticateReveal("Authenticate to reveal PIN / security code") {
                                            revealCode = true
                                        }
                                    } else {
                                        revealCode = true
                                    }
                                },
                                onCopy = {
                                    if (!revealCode && requireBiometricToReveal) {
                                        onAuthenticateReveal("Authenticate to copy PIN / security code") {
                                            onCopy("PIN", pass.secondaryValue)
                                        }
                                    } else {
                                        onCopy("PIN", pass.secondaryValue)
                                    }
                                }
                            )
                        }
                        if (pass.holderName.isNotBlank()) {
                            Column {
                                Text(
                                    text = "Holder Name",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = pass.holderName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (pass.notes.isNotBlank()) {
                            Column {
                                Text(
                                    text = "Encrypted Notes",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = pass.notes,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            if (hasAttachedFile) {
                item {
                    OutlinedButton(
                        onClick = onOpenAttachedFile,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("open_attached_file_button")
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Inspect Original Encrypted File")
                    }
                }
            }

            item {
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("delete_pass_button")
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Delete Pass")
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Delete pass?") },
            text = { Text("\"${pass.title}\" will be permanently erased from this encrypted vault.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SensitiveFieldRow(
    label: String,
    value: String,
    canReveal: Boolean,
    isRevealed: Boolean,
    onToggleReveal: () -> Unit,
    onCopy: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Row {
            if (canReveal) {
                IconButton(onClick = onToggleReveal) {
                    Icon(
                        imageVector = if (isRevealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = stringResource(R.string.cd_toggle_visibility),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun PassEditorScreen(
    existingPass: DecryptedPass?,
    onBack: () -> Unit,
    onSave: (DecryptedPass) -> Unit,
    onScanBarcode: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    var title by remember { mutableStateOf(existingPass?.title ?: "") }
    var issuer by remember { mutableStateOf(existingPass?.issuer ?: "") }
    var category by remember { mutableStateOf(existingPass?.category ?: PassCategory.LOYALTY) }
    var barcodeKind by remember { mutableStateOf(existingPass?.barcodeKind ?: BarcodeKind.QR_CODE) }
    var valueText by remember {
        mutableStateOf(
            existingPass?.valueAmount?.let {
                if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()
            } ?: ""
        )
    }
    var valueUnit by remember {
        mutableStateOf(
            existingPass?.valueUnit ?: if (category == PassCategory.LOYALTY) ValueUnit.POINTS else ValueUnit.USD
        )
    }
    var primaryValue by remember { mutableStateOf(existingPass?.primaryValue ?: "") }
    var secondaryValue by remember { mutableStateOf(existingPass?.secondaryValue ?: "") }
    var holderName by remember { mutableStateOf(existingPass?.holderName ?: "") }
    var expiry by remember { mutableStateOf(existingPass?.expiry ?: "") }
    var notes by remember { mutableStateOf(existingPass?.notes ?: "") }
    var fromWallet by remember { mutableStateOf(existingPass?.isFromGoogleWallet ?: true) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back)
                    )
                }
                Text(
                    text = if (existingPass == null) "Add Encrypted Pass" else "Edit Pass",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Pass Title *") },
                placeholder = { Text("e.g., Starbucks Rewards, Delta Flight") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_title_input")
            )

            OutlinedTextField(
                value = issuer,
                onValueChange = { issuer = it },
                label = { Text("Issuer / Brand") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_issuer_input")
            )

            Text("Category", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(PassCategory.entries) { cat ->
                    FilterChip(
                        selected = category == cat,
                        onClick = {
                            category = cat
                            if (existingPass == null && valueText.isBlank()) {
                                valueUnit = when (cat) {
                                    PassCategory.LOYALTY -> ValueUnit.POINTS
                                    PassCategory.BOARDING -> ValueUnit.MILES
                                    else -> ValueUnit.USD
                                }
                            }
                        },
                        label = { Text(cat.shortLabel) }
                    )
                }
            }

            // Total Value / Balance Input + Unit
            val valueParseInvalid = valueText.isNotBlank() && valueText.toDoubleOrNull()?.isFinite() != true
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = valueText,
                    onValueChange = { input ->
                        val cleaned = buildString {
                            var hasDot = false
                            input.forEachIndexed { idx, ch ->
                                when {
                                    ch.isDigit() -> append(ch)
                                    ch == '.' && !hasDot -> {
                                        hasDot = true
                                        append(ch)
                                    }
                                    ch == '-' && idx == 0 && isEmpty() -> append(ch)
                                }
                            }
                        }
                        valueText = cleaned
                    },
                    isError = valueParseInvalid,
                    supportingText = if (valueParseInvalid) {
                        { Text("Enter a valid number (e.g., 45.00)") }
                    } else null,
                    label = { Text("Value / Balance") },
                    placeholder = { Text("e.g., 45.00 or 2500") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_value_input")
                )
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ValueUnit.entries) { unit ->
                    FilterChip(
                        selected = valueUnit == unit,
                        onClick = { valueUnit = unit },
                        label = { Text(unit.label) },
                        modifier = Modifier.testTag("unit_chip_${unit.name.lowercase()}")
                    )
                }
            }

            OutlinedTextField(
                value = primaryValue,
                onValueChange = { primaryValue = it },
                label = { Text("Barcode Data / Card Number") },
                singleLine = true,
                trailingIcon = if (onScanBarcode != null) {
                    {
                        IconButton(
                            onClick = onScanBarcode,
                            modifier = Modifier.testTag("editor_scan_barcode_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.QrCodeScanner,
                                contentDescription = "Scan barcode or QR code",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_code_input")
            )

            Text("Barcode Format", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(BarcodeKind.entries) { kind ->
                    FilterChip(
                        selected = barcodeKind == kind,
                        onClick = { barcodeKind = kind },
                        label = { Text(kind.label) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = secondaryValue,
                    onValueChange = { secondaryValue = it },
                    label = { Text("PIN / CVV / Gate") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = expiry,
                    onValueChange = { expiry = it },
                    label = { Text("Expiry") },
                    placeholder = { Text("MM/YY") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedTextField(
                value = holderName,
                onValueChange = { holderName = it },
                label = { Text("Account / Holder Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Encrypted Notes") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Transferred from Google Wallet",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Marks this pass with a Wallet migration badge",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = fromWallet, onCheckedChange = { fromWallet = it })
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Button(
                onClick = {
                    val parsedVal = valueText.toDoubleOrNull()
                    val finalUnit = if (parsedVal != null && valueUnit == ValueUnit.NONE) ValueUnit.USD else valueUnit
                    val now = System.currentTimeMillis()
                    onSave(
                        DecryptedPass(
                            id = existingPass?.id ?: UUID.randomUUID().toString(),
                            title = title.trim(),
                            issuer = issuer.trim(),
                            category = category,
                            barcodeKind = barcodeKind,
                            holderName = holderName.trim(),
                            primaryValue = primaryValue.trim(),
                            secondaryValue = secondaryValue.trim(),
                            expiry = expiry.trim(),
                            notes = notes.trim(),
                            source = existingPass?.source ?: PassSource.MANUAL,
                            isPinned = existingPass?.isPinned ?: false,
                            isFromGoogleWallet = fromWallet,
                            attachedFileId = existingPass?.attachedFileId,
                            createdAt = existingPass?.createdAt ?: now,
                            updatedAt = now,
                            valueAmount = parsedVal,
                            valueUnit = if (parsedVal != null) finalUnit else ValueUnit.NONE
                        )
                    )
                },
                enabled = title.isNotBlank() && (valueText.isBlank() || valueText.toDoubleOrNull()?.isFinite() == true),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("editor_save_button")
            ) {
                Text(
                    text = if (existingPass == null) "Encrypt & Save Pass" else "Update Pass",
                    style = MaterialTheme.typography.labelLarge
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
