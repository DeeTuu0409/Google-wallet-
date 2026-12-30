package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.security.AuthAvailability
import com.example.ui.VaultUiState
import com.example.ui.components.SecurityScoreRing
import com.example.ui.components.StatusBadge

@Composable
fun SecurityScreen(
    uiState: VaultUiState,
    onToggleBiometric: (Boolean) -> Unit,
    onToggleBiometricSensitive: (Boolean) -> Unit,
    onToggleBiometricFileAccess: (Boolean) -> Unit,
    onToggleBlockScreenshots: (Boolean) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onAutoLockChange: (Int) -> Unit,
    onClipboardClearChange: (Int) -> Unit,
    onEnrollBiometrics: () -> Unit,
    onLockNow: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onWipeAllData: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showWipeConfirm by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = "Security Center",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            // Protection Summary Card
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        SecurityScoreRing(scorePercent = uiState.securityScorePercent, size = 86.dp)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Vault Protection Status",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Cloud auto-backup is disabled so unencrypted data never leaves this device.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Sensor: ${uiState.biometricCapabilityLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusBadge(
                                    label = if (uiState.keystoreActive) "Keystore Active" else "Local Key",
                                    isActive = uiState.keystoreActive
                                )
                                StatusBadge(
                                    label = when (uiState.authAvailability) {
                                        AuthAvailability.AVAILABLE -> "Lock Ready"
                                        AuthAvailability.NOT_ENROLLED -> "No PIN Set"
                                        AuthAvailability.UNAVAILABLE -> "No Sensor"
                                    },
                                    isActive = uiState.authAvailability == AuthAvailability.AVAILABLE
                                )
                            }
                        }
                    }
                }
            }

            if (uiState.authAvailability == AuthAvailability.NOT_ENROLLED) {
                item {
                    OutlinedButton(
                        onClick = onEnrollBiometrics,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("enroll_biometrics_button")
                    ) {
                        Icon(Icons.Outlined.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.action_open_biometric_enroll))
                    }
                }
            }

            // Security Toggles
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ToggleRow(
                            title = "Biometric & Device Lock",
                            subtitle = "Require fingerprint, face, or screen lock to unlock Alt Vault",
                            checked = uiState.settings.biometricLockEnabled,
                            onCheckedChange = onToggleBiometric,
                            tag = "toggle_biometric"
                        )
                        ToggleRow(
                            title = "Protect Payment Cards & IDs",
                            subtitle = "Require fingerprint or face unlock before viewing payment cards, IDs, or revealing sensitive codes/PINs",
                            checked = uiState.settings.requireBiometricForSensitive,
                            onCheckedChange = onToggleBiometricSensitive,
                            tag = "toggle_biometric_sensitive"
                        )
                        ToggleRow(
                            title = "Protect Encrypted File Access",
                            subtitle = "Require fingerprint or face unlock before decrypting files to open or export",
                            checked = uiState.settings.requireBiometricForFileAccess,
                            onCheckedChange = onToggleBiometricFileAccess,
                            tag = "toggle_biometric_files"
                        )
                        ToggleRow(
                            title = "Block Screenshots & Recording",
                            subtitle = "Enables FLAG_SECURE so vault cards stay hidden in recents and captures",
                            checked = uiState.settings.blockScreenshots,
                            onCheckedChange = onToggleBlockScreenshots,
                            tag = "toggle_flag_secure"
                        )
                        ToggleRow(
                            title = "Obsidian Dark Theme",
                            subtitle = "Switch between dark vault mode and light platinum mode",
                            checked = uiState.settings.darkThemeEnabled,
                            onCheckedChange = onToggleDarkTheme,
                            tag = "toggle_dark_theme"
                        )
                    }
                }
            }

            // Timers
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
                        Text("Auto-Lock Timeout", style = MaterialTheme.typography.titleMedium)
                        val lockOptions = listOf(0 to "Immediate", 30 to "30s", 60 to "1 min", 300 to "5 min")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(lockOptions) { (sec, label) ->
                                FilterChip(
                                    selected = uiState.settings.autoLockSeconds == sec,
                                    onClick = { onAutoLockChange(sec) },
                                    label = { Text(label) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Clipboard Auto-Clear", style = MaterialTheme.typography.titleMedium)
                        val clipOptions = listOf(15 to "15s", 30 to "30s", 60 to "60s", 0 to "Off")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(clipOptions) { (sec, label) ->
                                FilterChip(
                                    selected = uiState.settings.clearClipboardSeconds == sec,
                                    onClick = { onClipboardClearChange(sec) },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }
            }

            // Encrypted Backups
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
                            Icon(Icons.Outlined.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Portable Encrypted Backups", style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            text = "Saves all passes, values, and attached files inside a single PBKDF2 + AES-256-GCM .vaultpass archive.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onExportBackup,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("security_export_backup")
                        ) {
                            Icon(Icons.Outlined.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.action_export_encrypted))
                        }
                        OutlinedButton(
                            onClick = onRestoreBackup,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("security_restore_backup")
                        ) {
                            Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.action_restore_encrypted))
                        }
                    }
                }
            }

            // Lock & Wipe
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onLockNow,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("security_lock_now_button")
                    ) {
                        Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Lock Vault Now")
                    }
                    OutlinedButton(
                        onClick = { showWipeConfirm = true },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("security_wipe_all_button")
                    ) {
                        Icon(Icons.Outlined.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Erase All Vault Data")
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(84.dp)) }
        }
    }

    if (showWipeConfirm) {
        AlertDialog(
            onDismissRequest = { showWipeConfirm = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Erase entire vault?") },
            text = {
                Text("This permanently deletes every pass, balance value, and encrypted file on this device. Export a backup first if needed.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showWipeConfirm = false
                        onWipeAllData()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Erase Everything") }
            },
            dismissButton = {
                TextButton(onClick = { showWipeConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
