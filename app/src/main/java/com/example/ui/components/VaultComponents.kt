package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.ConfirmationNumber
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Loyalty
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.BarcodeKind
import com.example.data.DecryptedPass
import com.example.data.FileCategory
import com.example.data.PassCategory
import com.example.ui.UnitTotal
import com.example.ui.theme.CardBronzeEnd
import com.example.ui.theme.CardBronzeStart
import com.example.ui.theme.CardEmeraldEnd
import com.example.ui.theme.CardEmeraldStart
import com.example.ui.theme.CardGraphiteEnd
import com.example.ui.theme.CardGraphiteStart
import com.example.ui.theme.CardPlumEnd
import com.example.ui.theme.CardPlumStart
import com.example.ui.theme.CardSapphireEnd
import com.example.ui.theme.CardSapphireStart
import com.example.ui.theme.CardTealEnd
import com.example.ui.theme.CardTealStart
import com.example.ui.theme.Emerald300
import com.example.ui.theme.Emerald400
import com.example.ui.theme.Obsidian900
import com.example.ui.theme.Obsidian950
import com.example.ui.theme.Slate300
import com.example.ui.theme.Slate50

fun passCategoryGradient(category: PassCategory): List<Color> = when (category) {
    PassCategory.PAYMENT -> listOf(CardSapphireStart, CardSapphireEnd)
    PassCategory.BOARDING -> listOf(CardTealStart, CardTealEnd)
    PassCategory.LOYALTY -> listOf(CardPlumStart, CardPlumEnd)
    PassCategory.EVENT -> listOf(CardBronzeStart, CardBronzeEnd)
    PassCategory.ID_DOCUMENT -> listOf(CardEmeraldStart, CardEmeraldEnd)
    PassCategory.MEMBERSHIP -> listOf(CardGraphiteStart, CardSapphireStart)
    PassCategory.OTHER -> listOf(CardGraphiteStart, CardGraphiteEnd)
}

fun passCategoryIcon(category: PassCategory): ImageVector = when (category) {
    PassCategory.PAYMENT -> Icons.Outlined.CreditCard
    PassCategory.BOARDING -> Icons.Outlined.Flight
    PassCategory.LOYALTY -> Icons.Outlined.Loyalty
    PassCategory.EVENT -> Icons.Outlined.ConfirmationNumber
    PassCategory.ID_DOCUMENT -> Icons.Outlined.Badge
    PassCategory.MEMBERSHIP -> Icons.Outlined.VpnKey
    PassCategory.OTHER -> Icons.Outlined.AccountBalanceWallet
}

fun fileCategoryIcon(category: FileCategory): ImageVector = when (category) {
    FileCategory.PASS_BUNDLE -> Icons.Outlined.ConfirmationNumber
    FileCategory.DOCUMENT -> Icons.Outlined.Description
    FileCategory.IMAGE -> Icons.Outlined.Image
    FileCategory.ARCHIVE -> Icons.Outlined.Archive
    FileCategory.DATA -> Icons.Outlined.DataObject
    FileCategory.BINARY_OTHER -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PassTotalsSummaryCard(
    allTotals: List<UnitTotal>,
    loyaltyTotals: List<UnitTotal>,
    totalPassCount: Int,
    loyaltyCount: Int,
    hideTotals: Boolean,
    onToggleHide: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primaryCurrency = allTotals.firstOrNull { it.unit.isCurrency }
    val primaryLoyaltyPoints = loyaltyTotals.firstOrNull { !it.unit.isCurrency }
        ?: allTotals.firstOrNull { !it.unit.isCurrency }
    val extraTotals = allTotals.filter { it != primaryCurrency && it != primaryLoyaltyPoints }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            Color.Transparent,
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.08f)
                        )
                    )
                )
                .padding(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "TOTAL PASS & LOYALTY VALUE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val headline = when {
                            hideTotals -> "••••••"
                            primaryCurrency != null -> primaryCurrency.formatted()
                            allTotals.isNotEmpty() -> allTotals.first().formatted()
                            else -> "$0.00"
                        }
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(
                        onClick = onToggleHide,
                        modifier = Modifier.testTag("toggle_totals_visibility")
                    ) {
                        Icon(
                            imageVector = if (hideTotals) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = stringResource(R.string.cd_toggle_visibility),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Dual breakdown row: All Passes vs Loyalty Rewards
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MiniTotalPill(
                        label = "All Passes ($totalPassCount)",
                        value = when {
                            hideTotals -> "••••"
                            allTotals.isEmpty() -> "No values set"
                            else -> allTotals.joinToString(" · ") { it.formatted() }
                        },
                        icon = Icons.Outlined.AccountBalanceWallet,
                        modifier = Modifier.weight(1f)
                    )
                    MiniTotalPill(
                        label = "Loyalty ($loyaltyCount)",
                        value = when {
                            hideTotals -> "••••"
                            loyaltyTotals.isNotEmpty() -> loyaltyTotals.joinToString(" · ") { it.formatted() }
                            primaryLoyaltyPoints != null -> primaryLoyaltyPoints.formatted()
                            else -> "0 pts"
                        },
                        icon = Icons.Outlined.Loyalty,
                        modifier = Modifier.weight(1f)
                    )
                }

                AnimatedVisibility(visible = extraTotals.isNotEmpty() && !hideTotals) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        extraTotals.forEach { ut ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = "${ut.formatted()} (${ut.count})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniTotalPill(
    label: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.75f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun PassWalletCard(
    pass: DecryptedPass,
    hideValues: Boolean,
    showBiometricBadge: Boolean = false,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gradientColors = passCategoryGradient(pass.category)
    val valueText = pass.formattedValue()

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .testTag("pass_card_${pass.id}"),
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(colors = gradientColors))
        ) {
            // Subtle diagonal sheen
            Canvas(modifier = Modifier.matchParentSize()) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.06f),
                    radius = size.width * 0.45f,
                    center = Offset(size.width * 0.92f, size.height * 0.15f)
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = passCategoryIcon(pass.category),
                                contentDescription = null,
                                tint = Emerald300,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pass.issuer.ifBlank { pass.category.label },
                                style = MaterialTheme.typography.bodySmall,
                                color = Slate300,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = pass.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = Slate50,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (valueText != null) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Emerald400.copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, Emerald400.copy(alpha = 0.45f))
                            ) {
                                Text(
                                    text = if (hideValues) "••••" else valueText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Emerald300,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = onTogglePin,
                            modifier = Modifier.testTag("pin_pass_${pass.id}")
                        ) {
                            Icon(
                                imageVector = if (pass.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                contentDescription = stringResource(R.string.cd_pin),
                                tint = if (pass.isPinned) Emerald300 else Slate300.copy(alpha = 0.7f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (hideValues) "•••• ••••" else pass.maskedPrimary(),
                        style = MaterialTheme.typography.labelMedium,
                        color = Slate50.copy(alpha = 0.9f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (pass.isFromGoogleWallet) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color.White.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "WALLET",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Slate50,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                        if (showBiometricBadge) {
                            Icon(
                                imageVector = Icons.Outlined.Fingerprint,
                                contentDescription = "Biometric protected",
                                tint = Emerald300,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (pass.barcodeKind != BarcodeKind.NONE && pass.primaryValue.isNotBlank()) {
                            Icon(
                                imageVector = Icons.Outlined.QrCode2,
                                contentDescription = stringResource(R.string.cd_barcode),
                                tint = Emerald300,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (pass.expiry.isNotBlank()) {
                            Text(
                                text = pass.expiry,
                                style = MaterialTheme.typography.labelSmall,
                                color = Slate300
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SecurityScoreRing(
    scorePercent: Int,
    size: Dp = 88.dp,
    modifier: Modifier = Modifier
) {
    val animatedProgress by animateFloatAsState(
        targetValue = scorePercent.coerceIn(0, 100) / 100f,
        animationSpec = tween(durationMillis = 700),
        label = "score_ring"
    )
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round)
            val inset = stroke.width / 2f
            val arcSize = Size(this.size.width - stroke.width, this.size.height - stroke.width)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = stroke
            )
            drawArc(
                brush = Brush.sweepGradient(listOf(primaryColor, secondaryColor, primaryColor)),
                startAngle = -90f,
                sweepAngle = animatedProgress * 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = stroke
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "$scorePercent%",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Score",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun VaultLockOverlay(
    hasBiometrics: Boolean,
    onUnlockClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.ic_vault_logo_src)
    } else null

    androidx.compose.runtime.LaunchedEffect(hasBiometrics) {
        if (hasBiometrics) {
            onUnlockClick()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Obsidian900, Obsidian950)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .padding(32.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = Obsidian900,
                border = BorderStroke(1.dp, Emerald400.copy(alpha = 0.35f)),
                shadowElevation = 16.dp,
                modifier = Modifier.size(104.dp)
            ) {
                AsyncImage(
                    model = R.drawable.ic_vault_logo_src,
                    contentDescription = stringResource(R.string.cd_vault_logo),
                    placeholder = previewPainter,
                    error = previewPainter,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Emerald400.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, Emerald400.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = Emerald300,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.lock_hardware_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = Emerald300
                    )
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.lock_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = Slate50
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.lock_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Slate300
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = onUnlockClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Emerald400,
                    contentColor = Obsidian950
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("unlock_vault_button")
            ) {
                Icon(
                    imageVector = if (hasBiometrics) Icons.Outlined.Fingerprint else Icons.Outlined.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(
                        if (hasBiometrics) R.string.lock_unlock_button else R.string.lock_unlock_fallback
                    ),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
fun BackupPasswordDialog(
    title: String,
    subtitle: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Passphrase (min 6 chars)") },
                    singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(
                                imageVector = if (visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                contentDescription = stringResource(R.string.cd_toggle_visibility)
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("backup_passphrase_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(password) },
                enabled = password.length >= 6,
                modifier = Modifier.testTag("backup_confirm_button")
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun StatusBadge(
    label: String,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val bg = if (isActive) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
    }
    val fg = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Outlined.Shield,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = fg
            )
        }
    }
}
