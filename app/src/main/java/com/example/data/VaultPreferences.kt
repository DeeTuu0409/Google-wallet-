package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vaultDataStore: DataStore<Preferences> by preferencesDataStore(name = "vaultpass_prefs")

data class VaultSettings(
    val biometricLockEnabled: Boolean = true,
    val requireBiometricForSensitive: Boolean = true,
    val requireBiometricForFileAccess: Boolean = true,
    val blockScreenshots: Boolean = true,
    val autoLockSeconds: Int = 60,
    val clearClipboardSeconds: Int = 30,
    val darkThemeEnabled: Boolean = true,
    val completedChecklistIds: Set<String> = emptySet(),
    val showWalletSandboxBanner: Boolean = true
)

class VaultPreferences(private val context: Context) {
    private object Keys {
        val BIOMETRIC_LOCK = booleanPreferencesKey("biometric_lock_enabled")
        val BIOMETRIC_SENSITIVE = booleanPreferencesKey("biometric_sensitive_enabled")
        val BIOMETRIC_FILE_ACCESS = booleanPreferencesKey("biometric_file_access_enabled")
        val BLOCK_SCREENSHOTS = booleanPreferencesKey("block_screenshots")
        val AUTO_LOCK_SECONDS = intPreferencesKey("auto_lock_seconds")
        val CLEAR_CLIPBOARD_SECONDS = intPreferencesKey("clear_clipboard_seconds")
        val DARK_THEME = booleanPreferencesKey("dark_theme_enabled")
        val CHECKLIST_IDS = stringSetPreferencesKey("completed_checklist_ids")
        val SHOW_SANDBOX_BANNER = booleanPreferencesKey("show_sandbox_banner")
    }

    val settingsFlow: Flow<VaultSettings> = context.vaultDataStore.data.map { prefs ->
        VaultSettings(
            biometricLockEnabled = prefs[Keys.BIOMETRIC_LOCK] ?: true,
            requireBiometricForSensitive = prefs[Keys.BIOMETRIC_SENSITIVE] ?: true,
            requireBiometricForFileAccess = prefs[Keys.BIOMETRIC_FILE_ACCESS] ?: true,
            blockScreenshots = prefs[Keys.BLOCK_SCREENSHOTS] ?: true,
            autoLockSeconds = prefs[Keys.AUTO_LOCK_SECONDS] ?: 60,
            clearClipboardSeconds = prefs[Keys.CLEAR_CLIPBOARD_SECONDS] ?: 30,
            darkThemeEnabled = prefs[Keys.DARK_THEME] ?: true,
            completedChecklistIds = prefs[Keys.CHECKLIST_IDS] ?: emptySet(),
            showWalletSandboxBanner = prefs[Keys.SHOW_SANDBOX_BANNER] ?: true
        )
    }

    suspend fun setBiometricLock(enabled: Boolean) {
        context.vaultDataStore.edit { it[Keys.BIOMETRIC_LOCK] = enabled }
    }

    suspend fun setBiometricForSensitive(enabled: Boolean) {
        context.vaultDataStore.edit { it[Keys.BIOMETRIC_SENSITIVE] = enabled }
    }

    suspend fun setBiometricForFileAccess(enabled: Boolean) {
        context.vaultDataStore.edit { it[Keys.BIOMETRIC_FILE_ACCESS] = enabled }
    }

    suspend fun setBlockScreenshots(enabled: Boolean) {
        context.vaultDataStore.edit { it[Keys.BLOCK_SCREENSHOTS] = enabled }
    }

    suspend fun setAutoLockSeconds(seconds: Int) {
        context.vaultDataStore.edit { it[Keys.AUTO_LOCK_SECONDS] = seconds }
    }

    suspend fun setClearClipboardSeconds(seconds: Int) {
        context.vaultDataStore.edit { it[Keys.CLEAR_CLIPBOARD_SECONDS] = seconds }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.vaultDataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun toggleChecklistItem(id: String) {
        context.vaultDataStore.edit { prefs ->
            val current = prefs[Keys.CHECKLIST_IDS]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(id)) {
                current.remove(id)
            }
            prefs[Keys.CHECKLIST_IDS] = current
        }
    }

    suspend fun setShowSandboxBanner(show: Boolean) {
        context.vaultDataStore.edit { it[Keys.SHOW_SANDBOX_BANNER] = show }
    }
}
