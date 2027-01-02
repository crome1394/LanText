package app.lantext.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.lantext.theme.Palettes
import app.lantext.util.ListenPort
import app.lantext.widget.WidgetTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val Context.settingsStore by preferencesDataStore(name = "lantext_settings")

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.settingsStore
    private val json = Json { ignoreUnknownKeys = true }

    val settings: Flow<AppSettings> = store.data.map { prefs ->
        AppSettings(
            enabled = webAccessEnabled(prefs[KEY_ENABLED], (prefs[KEY_ALLOWED] ?: emptySet()).size),
            onboardingDone = prefs[KEY_ONBOARDING] == true,
            allowedSsids = prefs[KEY_ALLOWED] ?: emptySet(),
            knownSsids = prefs[KEY_KNOWN] ?: emptySet(),
            listenPort = prefs[KEY_PORT] ?: AppSettings.DEFAULT_PORT,
            webPalette = Palettes.resolve(prefs[KEY_PALETTE]),
            webMode = prefs[KEY_MODE] ?: "auto",
            lastNetworkSsid = prefs[KEY_LAST_SSID],
            lastNetworkIpv4 = prefs[KEY_LAST_IPV4],
            gifEnabled = prefs[KEY_GIF] ?: true,
            voiceEnabled = prefs[KEY_VOICE] ?: true,
            pinnedThreadIds = prefs[KEY_PINNED] ?: emptySet(),
            gifApiKey = prefs[KEY_GIF_KEY].orEmpty(),
            phoneWeb = decodePhone(prefs[KEY_PHONE_WEB]),
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setEnabled(enabled: Boolean) {
        store.edit { it[KEY_ENABLED] = enabled }
    }

    suspend fun setOnboardingDone() {
        store.edit { it[KEY_ONBOARDING] = true }
    }

    suspend fun addAllowedSsid(ssid: String) {
        val clean = ssid.trim().trim('"')
        if (clean.isEmpty()) return
        store.edit { prefs ->
            prefs[KEY_ALLOWED] = (prefs[KEY_ALLOWED] ?: emptySet()) + clean
            prefs[KEY_KNOWN] = (prefs[KEY_KNOWN] ?: emptySet()) + clean
            prefs[KEY_ENABLED] = true
        }
    }

    suspend fun removeAllowedSsid(ssid: String) {
        store.edit { prefs ->
            prefs[KEY_ALLOWED] = (prefs[KEY_ALLOWED] ?: emptySet()) - ssid
        }
    }

    suspend fun forgetSsid(ssid: String) {
        store.edit { prefs ->
            prefs[KEY_ALLOWED] = (prefs[KEY_ALLOWED] ?: emptySet()) - ssid
            prefs[KEY_KNOWN] = (prefs[KEY_KNOWN] ?: emptySet()) - ssid
            if (prefs[KEY_LAST_SSID] == ssid) {
                prefs.remove(KEY_LAST_SSID)
                prefs.remove(KEY_LAST_IPV4)
            }
        }
    }

    suspend fun setListenPort(port: Int) {
        require(ListenPort.isValid(port)) {
            "Port must be between ${ListenPort.MIN} and ${ListenPort.MAX}"
        }
        store.edit { it[KEY_PORT] = port }
    }

    suspend fun setGifEnabled(enabled: Boolean) {
        store.edit { it[KEY_GIF] = enabled }
    }

    suspend fun setGifApiKey(key: String) {
        val clean = key.trim()
        if (current().gifApiKey == clean) return
        store.edit { it[KEY_GIF_KEY] = clean }
    }

    suspend fun setPhoneWeb(web: PhoneWeb) {
        if (current().phoneWeb == web) return
        store.edit { it[KEY_PHONE_WEB] = json.encodeToString(PhoneWeb.serializer(), web) }
    }

    private fun decodePhone(raw: String?): PhoneWeb {
        if (raw.isNullOrBlank()) return PhoneWeb()
        return try {
            json.decodeFromString(PhoneWeb.serializer(), raw)
        } catch (_: Exception) {
            PhoneWeb()
        }
    }

    suspend fun setVoiceEnabled(enabled: Boolean) {
        store.edit { it[KEY_VOICE] = enabled }
    }

    suspend fun setThreadPinned(threadId: String, pinned: Boolean) {
        val id = threadId.trim()
        if (id.isEmpty()) return
        store.edit { prefs ->
            val cur = prefs[KEY_PINNED] ?: emptySet()
            prefs[KEY_PINNED] = if (pinned) cur + id else cur - id
        }
    }

    suspend fun setAppearance(palette: String, mode: String) {
        val p = WidgetTheme.normalizePalette(palette)
        val m = WidgetTheme.normalizeMode(mode)
        store.edit {
            it[KEY_PALETTE] = p
            it[KEY_MODE] = m
            // One write, so a computer Appearance change is not echoed back as the previous phone snapshot.
            val phone = decodePhone(it[KEY_PHONE_WEB])
            if (phone.palette.isNotBlank() && (phone.palette != p || phone.mode != m)) {
                it[KEY_PHONE_WEB] = json.encodeToString(PhoneWeb.serializer(), phone.copy(palette = p, mode = m))
            }
        }
    }

    suspend fun rememberSsid(ssid: String) {
        val clean = ssid.trim().trim('"')
        if (clean.isEmpty() || clean == UNKNOWN_SSID) return
        if (clean in current().knownSsids) return
        store.edit { prefs ->
            prefs[KEY_KNOWN] = (prefs[KEY_KNOWN] ?: emptySet()) + clean
        }
    }

    /**
     * Saves where the inbox last ran, for when Android hides the Wi-Fi name in the background.
     * Only an allowed network is saved, so a visit to another Wi-Fi does not replace home.
     */
    suspend fun rememberLastNetwork(ssid: String, ipv4: String) {
        val clean = ssid.trim().trim('"')
        val host = ipv4.trim()
        if (clean.isEmpty() || clean == UNKNOWN_SSID || host.isEmpty()) return
        val cur = current()
        if (cur.lastNetworkSsid == clean && cur.lastNetworkIpv4 == host) return
        if (clean !in cur.allowedSsids) return
        store.edit {
            // Checked again in the write: the network may have been turned off since the read.
            if (clean !in it[KEY_ALLOWED].orEmpty()) return@edit
            it[KEY_LAST_SSID] = clean
            it[KEY_LAST_IPV4] = host
        }
    }

    companion object {
        const val UNKNOWN_SSID = "<unknown ssid>"
        private val KEY_ENABLED = booleanPreferencesKey("enabled")
        private val KEY_ONBOARDING = booleanPreferencesKey("onboarding_done")
        private val KEY_ALLOWED = stringSetPreferencesKey("allowed_ssids")
        private val KEY_KNOWN = stringSetPreferencesKey("known_ssids")
        private val KEY_PORT = intPreferencesKey("listen_port")
        private val KEY_PALETTE = stringPreferencesKey("web_palette")
        private val KEY_MODE = stringPreferencesKey("web_mode")
        private val KEY_LAST_SSID = stringPreferencesKey("last_network_ssid")
        private val KEY_LAST_IPV4 = stringPreferencesKey("last_network_ipv4")
        private val KEY_GIF = booleanPreferencesKey("gif_enabled")
        private val KEY_VOICE = booleanPreferencesKey("voice_enabled")
        private val KEY_PINNED = stringSetPreferencesKey("pinned_threads")
        private val KEY_GIF_KEY = stringPreferencesKey("gif_api_key")
        private val KEY_PHONE_WEB = stringPreferencesKey("phone_web")
    }
}
