package app.lantext.net

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Accepts plain TCP connections and wraps each one in TLS.
 *
 * NanoHTTPD's accept loop only catches IOException. On Android 12 an
 * SSLServerSocket can throw a RuntimeException from accept() when the Wi-Fi
 * drops ("Unable to create application data"), which killed the app. Here a
 * TLS setup failure closes that one connection and is reported as an
 * IOException, so the loop keeps running. The handshake itself happens on the
 * client thread when NanoHTTPD first reads.
 */
internal class TlsAcceptServerSocket(
    private val tls: SSLSocketFactory,
) : ServerSocket() {
    override fun accept(): Socket {
        val plain = super.accept()
        return try {
            val host = plain.inetAddress?.hostAddress
            (tls.createSocket(plain, host, plain.port, true) as SSLSocket).apply {
                useClientMode = false
                wantClientAuth = false
                needClientAuth = false
            }
        } catch (e: IOException) {
            closeQuietly(plain)
            throw e
        } catch (e: RuntimeException) {
            closeQuietly(plain)
            throw IOException("TLS setup failed", e)
        }
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }
}
