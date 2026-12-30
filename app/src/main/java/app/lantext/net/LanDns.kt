package app.lantext.net

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Answers mDNS for [HOST] with the phone's current Wi-Fi address.
 * The TLS certificate already names that host, so a computer can keep the
 * same page open when the phone leaves and comes back with a new address.
 */
object LanDns {
    const val HOST = "blurttext.local"
    private const val PORT = 5353
    private const val TAG = "LanText"
    private const val REOPEN_DELAY_MS = 10_000L
    private const val ANNOUNCE_INTERVAL_MS = 15_000L

    private var session: Session? = null

    @Synchronized
    fun advertise(context: Context, ip: String) {
        if (session?.ip == ip) return
        session?.close()
        session = Session(context.applicationContext, ip).also { it.start() }
    }

    @Synchronized
    fun stop() {
        session?.close()
        session = null
    }

    internal fun queryWantsHost(packet: ByteArray): Boolean {
        if (packet.size < 12) return false
        val flags = ((packet[2].toInt() and 0xff) shl 8) or (packet[3].toInt() and 0xff)
        if (flags and 0x8000 != 0) return false
        val questions = ((packet[4].toInt() and 0xff) shl 8) or (packet[5].toInt() and 0xff)
        var index = 12
        repeat(questions) {
            val read = readName(packet, index) ?: return false
            index = read.second
            if (index + 4 > packet.size) return false
            val type = ((packet[index].toInt() and 0xff) shl 8) or (packet[index + 1].toInt() and 0xff)
            index += 4
            if (read.first.equals(HOST, true) && (type == 1 || type == 255)) return true
        }
        return false
    }

    internal fun answerA(queryId0: Int, queryId1: Int, ipv4: String): ByteArray {
        val name = encodeName(HOST)
        val parts = ipv4.split('.')
        require(parts.size == 4) { "ipv4" }
        val out = ByteArray(12 + name.size + 14)
        out[0] = queryId0.toByte()
        out[1] = queryId1.toByte()
        out[2] = 0x84.toByte()
        out[7] = 1
        var index = 12
        name.copyInto(out, index)
        index += name.size
        out[index + 1] = 1
        out[index + 3] = 1
        out[index + 7] = 120
        out[index + 9] = 4
        index += 10
        parts.forEach { out[index++] = (it.toInt() and 0xff).toByte() }
        return out
    }

    internal fun encodeName(host: String): ByteArray {
        val out = ArrayList<Byte>()
        for (label in host.split('.')) {
            out += label.length.toByte()
            label.forEach { out += it.code.toByte() }
        }
        out += 0
        return out.toByteArray()
    }

    private fun openMdnsSocket(): MulticastSocket {
        fun prepare(socket: MulticastSocket) {
            socket.reuseAddress = true
            socket.timeToLive = 255
            socket.loopbackMode = true
        }
        val preferred = MulticastSocket(null)
        prepare(preferred)
        try {
            preferred.bind(InetSocketAddress(PORT))
            return preferred
        } catch (_: Exception) {
            try {
                preferred.close()
            } catch (_: Exception) {
            }
        }
        val fallback = MulticastSocket(null)
        prepare(fallback)
        fallback.bind(InetSocketAddress(0))
        return fallback
    }

    private fun readName(packet: ByteArray, start: Int): Pair<String, Int>? {
        val labels = ArrayList<String>()
        var index = start
        var jumped = false
        var next = start
        var guard = 0
        while (index < packet.size && guard++ < 40) {
            val len = packet[index].toInt() and 0xff
            if (len == 0) {
                if (!jumped) next = index + 1
                return labels.joinToString(".") to next
            }
            if (len and 0xC0 == 0xC0) {
                if (index + 1 >= packet.size) return null
                if (!jumped) next = index + 2
                index = ((len and 0x3F) shl 8) or (packet[index + 1].toInt() and 0xff)
                jumped = true
                continue
            }
            if (index + 1 + len > packet.size) return null
            labels += packet.copyOfRange(index + 1, index + 1 + len).toString(Charsets.US_ASCII)
            index += 1 + len
            if (!jumped) next = index
        }
        return null
    }

    /**
     * Answers for one address until closed. Each session owns its socket and lock, so an old
     * one shutting down cannot close its replacement. A socket error, such as Wi-Fi
     * dropping, reopens the socket after a pause instead of ending the answers.
     */
    private class Session(private val context: Context, val ip: String) {
        private val group = InetAddress.getByName("224.0.0.251")
        private val closed = CountDownLatch(1)

        @Volatile private var socket: MulticastSocket? = null

        private val active: Boolean get() = closed.count > 0

        fun start() {
            Thread(::run, "lantext-mdns").also {
                it.isDaemon = true
                it.start()
            }
        }

        fun close() {
            closed.countDown()
            socket?.close()
        }

        private fun run() {
            val lock = acquireLock()
            try {
                while (active) {
                    try {
                        openMdnsSocket().use { answer(it) }
                    } catch (e: IOException) {
                        if (active) Log.w(TAG, "mDNS socket closed, reopening", e)
                    }
                    pause(REOPEN_DELAY_MS)
                }
            } finally {
                lock?.release()
            }
        }

        private fun answer(opened: MulticastSocket) {
            socket = opened
            // close() may have run before the socket was visible to it.
            if (!active) return
            if (opened.localPort != PORT) {
                while (active) {
                    send(opened, 0, 0)
                    pause(ANNOUNCE_INTERVAL_MS)
                }
                return
            }
            join(opened)
            send(opened, 0, 0)
            val buf = ByteArray(900)
            while (active) {
                val packet = DatagramPacket(buf, buf.size)
                opened.receive(packet)
                val data = buf.copyOf(packet.length)
                if (queryWantsHost(data)) send(opened, data[0].toInt() and 0xff, data[1].toInt() and 0xff)
            }
        }

        private fun join(opened: MulticastSocket) {
            val iface = NetworkInterface.getByInetAddress(InetAddress.getByName(ip))
            if (iface != null) {
                opened.joinGroup(InetSocketAddress(group, PORT), iface)
            } else {
                @Suppress("DEPRECATION")
                opened.joinGroup(group)
            }
        }

        private fun send(opened: MulticastSocket, id0: Int, id1: Int) {
            val bytes = answerA(id0, id1, ip)
            try {
                opened.send(DatagramPacket(bytes, bytes.size, group, PORT))
            } catch (_: IOException) {
                // The network can be unreachable for a moment. The next query gets an answer.
            }
        }

        private fun pause(ms: Long) {
            closed.await(ms, TimeUnit.MILLISECONDS)
        }

        private fun acquireLock(): WifiManager.MulticastLock? = try {
            context.getSystemService(WifiManager::class.java)?.createMulticastLock("lantext-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "No multicast lock", e)
            null
        }
    }
}
