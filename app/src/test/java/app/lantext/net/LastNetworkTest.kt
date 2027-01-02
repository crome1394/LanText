package app.lantext.net

import android.Manifest
import android.app.Application
import android.content.Context
import android.net.DhcpInfo
import android.net.wifi.WifiManager
import app.lantext.data.GateReason
import app.lantext.data.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android shows the Wi-Fi name only while the app is open, so the saved network has to survive a trip. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LastNetworkTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val settings = SettingsRepository(app)

    @Before
    fun setUp() {
        WifiGate.remember(null)
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
        runBlocking {
            settings.forgetSsid(HOME)
            settings.forgetSsid(AWAY)
            settings.addAllowedSsid(HOME)
        }
    }

    @After
    fun tearDown() = WifiGate.remember(null)

    @Test
    fun homeListensAgainAfterAppWasOpenedOnAnotherNetwork() = runBlocking {
        appOpenOn(HOME, HOME_IP)
        assertEquals(GateReason.LISTENING, gate())

        appOpenOn(AWAY, AWAY_IP)
        assertEquals(GateReason.WRONG_NETWORK, gate())

        nameHiddenAt(HOME_IP)
        assertEquals(GateReason.LISTENING, gate())
    }

    @Test
    fun anotherNetworkStaysClosedWhileItsNameIsHidden() = runBlocking {
        appOpenOn(HOME, HOME_IP)
        nameHiddenAt(AWAY_IP)
        assertEquals(GateReason.SSID_HIDDEN, gate())
    }

    @Test
    fun allowedNetworkReplacesTheSavedOne() = runBlocking {
        settings.addAllowedSsid(AWAY)
        appOpenOn(HOME, HOME_IP)
        appOpenOn(AWAY, AWAY_IP)
        val saved = settings.current()
        assertEquals(AWAY, saved.lastNetworkSsid)
        assertEquals(AWAY_IP, saved.lastNetworkIpv4)
    }

    private suspend fun gate() = WifiGate.evaluate(app, settings.current())

    /** The name is visible, so it is remembered the way WifiMonitor does it. */
    private suspend fun appOpenOn(ssid: String, ip: String) {
        setWifi(ssid, ip)
        WifiGate.remember(ssid, ip)
        settings.rememberLastNetwork(ssid, ip)
    }

    private fun nameHiddenAt(ip: String) = setWifi(SettingsRepository.UNKNOWN_SSID, ip)

    private fun setWifi(ssid: String, ip: String) {
        val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        shadowOf(wifi.connectionInfo).setSSID(ssid)
        @Suppress("DEPRECATION")
        shadowOf(wifi).setDhcpInfo(DhcpInfo().apply { ipAddress = littleEndian(ip) })
    }

    private fun littleEndian(ip: String): Int =
        ip.split('.').foldIndexed(0) { i, acc, part -> acc or (part.toInt() shl (8 * i)) }

    private companion object {
        const val HOME = "Home"
        const val HOME_IP = "192.168.50.20"
        const val AWAY = "Away"
        const val AWAY_IP = "192.168.1.20"
    }
}
