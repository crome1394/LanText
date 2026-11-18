package app.lantext.net

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.lantext.data.AppSettings
import app.lantext.data.GateReason
import app.lantext.data.GatewaySnapshot
import app.lantext.data.PairingManager
import app.lantext.data.SettingsRepository
import app.lantext.sms.SmsRepository
import app.lantext.widget.ToggleWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class GatewayController(
    private val context: Context,
    private val settingsRepo: SettingsRepository,
    private val pairing: PairingManager,
    private val certs: TlsCertificateStore,
    private val sms: SmsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _snapshot = MutableStateFlow(GatewaySnapshot())
    val snapshot: StateFlow<GatewaySnapshot> = _snapshot
    val clientCount = MutableStateFlow(0)

    @Volatile var server: GatewayServer? = null
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var stopDebounceArmed = false
    private val stopIfStillIneligible = Runnable {
        stopDebounceArmed = true
        onNetworkChanged()
    }

    init {
        scope.launch {
            combine(settingsRepo.settings, pairing.pairingPin, clientCount) { settings, pin, clients ->
                Triple(settings, pin, clients)
            }.collectLatest { (settings, pin, clients) ->
                refresh(settings, pin, clients)
            }
        }
    }

    fun onNetworkChanged() {
        scope.launch {
            val settings = settingsRepo.current()
            refresh(settings, pairing.pairingPin.value, clientCount.value)
        }
    }

    @Synchronized
    fun refresh(settings: AppSettings = _lastSettings, pin: String? = pairing.pairingPin.value, clients: Int = clientCount.value) {
        _lastSettings = settings
        val previous = _snapshot.value
        val reason = WifiGate.evaluate(context, settings)
        val ssid = WifiGate.currentSsid(context)
        val ip = WifiGate.wifiIpv4(context)
        val boundIp = previous.bindAddress
        // Same bound IPv4 with a momentarily hidden SSID is still the LAN we
        // already opened. A different IPv4 must prove its SSID before listen.
        val keepOnSameIp = server != null &&
            ip != null &&
            ip == boundIp &&
            settings.enabled &&
            reason == GateReason.SSID_HIDDEN
        val eligible = reason == GateReason.LISTENING && ip != null
        val listening = eligible || keepOnSameIp
        val transientDrop = settings.enabled &&
            server != null &&
            (reason == GateReason.NO_WIFI || reason == GateReason.SSID_HIDDEN)
        if (listening) {
            stopDebounceArmed = false
            mainHandler.removeCallbacks(stopIfStillIneligible)
            val bindChanged = server == null ||
                !previous.listening ||
                previous.bindAddress != ip ||
                previous.port != settings.listenPort
            if (bindChanged) ensureService()
        } else if (transientDrop && !stopDebounceArmed) {
            mainHandler.removeCallbacks(stopIfStillIneligible)
            mainHandler.postDelayed(stopIfStillIneligible, STOP_DEBOUNCE_MS)
        } else {
            stopDebounceArmed = false
            mainHandler.removeCallbacks(stopIfStillIneligible)
            stopServer()
            if (settings.enabled) {
                ensureService()
            } else {
                context.stopService(Intent(context, GatewayService::class.java))
            }
        }
        val url = if (listening) "https://${LanDns.HOST}:${settings.listenPort}" else null
        val snap = GatewaySnapshot(
            enabled = settings.enabled,
            listening = listening && server != null,
            ssid = ssid,
            bindAddress = if (listening) ip else null,
            port = settings.listenPort,
            url = url,
            fingerprintSha256 = certs.fingerprintSha256.ifBlank { null },
            pairingPin = if (listening) pin else null,
            reason = reason,
            clientCount = clients,
            webPalette = settings.webPalette,
            webMode = settings.webMode,
        )
        if (snap != previous) {
            _snapshot.value = snap
            ToggleWidget.updateAll(context, snap)
        }
        if (listening && ip != null) {
            LanDns.advertise(context, ip)
            val persistSsid = ssid ?: WifiGate.lastSsid
            if (persistSsid != null) {
                scope.launch { settingsRepo.rememberLastNetwork(persistSsid, ip) }
            }
        } else {
            LanDns.stop()
        }
    }

    @Synchronized
    fun startServerIfEligible(): Boolean {
        val settings = _lastSettings
        val reason = WifiGate.evaluate(context, settings)
        val ip = WifiGate.wifiIpv4(context) ?: return false
        val alreadyBound = server != null &&
            _snapshot.value.bindAddress == ip &&
            _snapshot.value.port == settings.listenPort
        if (alreadyBound && (reason == GateReason.LISTENING || reason == GateReason.SSID_HIDDEN)) {
            return true
        }
        if (reason != GateReason.LISTENING) {
            stopServer()
            return false
        }
        stopServer()
        certs.keyStore(ip)
        pairing.rotatePin()
        sms.startWatching()
        val created = GatewayServer(
            context = context,
            bindAddress = ip,
            listenPort = settings.listenPort,
            certs = certs,
            pairing = pairing,
            sms = sms,
            contacts = app.lantext.LanTextApp.instance.contacts,
            clientCount = clientCount,
        )
        try {
            created.start()
        } catch (t: Throwable) {
            created.stop()
            sms.stopWatching()
            android.util.Log.e("LanText", "Failed to start HTTPS server", t)
            return false
        }
        server = created
        refresh(settings, pairing.pairingPin.value, clientCount.value)
        return true
    }

    /** New PIN only. A new certificate makes a browser that already connected fail with no warning page. */
    @Synchronized
    fun recyclePairing() {
        pairing.cancelPending()
        pairing.rotatePin()
    }

    @Synchronized
    fun stopServer() {
        server?.stop()
        server = null
        sms.stopWatching()
    }

    private fun ensureService() {
        val intent = Intent(context, GatewayService::class.java)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: IllegalStateException) {
            // Android 12+ refuses a foreground service started from the
            // background (ForegroundServiceStartNotAllowedException). The
            // inbox starts the next time the app is opened instead.
            android.util.Log.w("LanText", "Computer inbox could not start in the background", e)
        }
    }

    private var _lastSettings: AppSettings = AppSettings()

    companion object {
        private const val STOP_DEBOUNCE_MS = 5_000L
    }
}
