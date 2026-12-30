package app.lantext.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocketFactory

class TlsAcceptServerSocketTest {
    private var lost = 0
    private val tls = SSLSocketFactory.getDefault() as SSLSocketFactory

    @Test
    fun aFailedAcceptClosesTheSocketAndReportsItOnce() {
        // Not bound, so accept() fails while the socket still counts as open.
        val socket = TlsAcceptServerSocket(tls) { lost += 1 }
        repeat(2) { assertThrows(IOException::class.java) { socket.accept() } }
        assertTrue(socket.isClosed)
        assertEquals(1, lost)
    }

    @Test
    fun closingOnPurposeIsNotReported() {
        val socket = TlsAcceptServerSocket(tls) { lost += 1 }
        socket.bind(InetSocketAddress("127.0.0.1", 0))
        socket.close()
        assertThrows(IOException::class.java) { socket.accept() }
        assertEquals(0, lost)
    }
}
