package app.lantext.net

import android.content.Context
import android.webkit.MimeTypeMap
import app.lantext.data.PairedDevice
import app.lantext.data.PairingManager
import app.lantext.sms.AddPhoneRequest
import app.lantext.sms.AppearanceRequest
import app.lantext.sms.BlockRequest
import app.lantext.sms.ContactsRepository
import app.lantext.sms.ConversationDto
import app.lantext.sms.CreateContactRequest
import app.lantext.sms.DesktopFoldersDto
import app.lantext.sms.GifSearch
import app.lantext.sms.PinRequest
import app.lantext.sms.ScheduleRequest
import app.lantext.sms.SendRequest
import app.lantext.sms.SmsRepository
import app.lantext.sms.ThreadPdf
import app.lantext.util.PrivateNetwork
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class GatewayServer(
    private val context: Context,
    val bindAddress: String,
    val listenPort: Int,
    private val certs: TlsCertificateStore,
    private val pairing: PairingManager,
    private val sms: SmsRepository,
    private val contacts: ContactsRepository,
    private val clientCount: MutableStateFlow<Int>,
    private val onLost: () -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val connected = AtomicInteger(0)
    private var http: LanHttp? = null

    val isAlive: Boolean get() = http?.isAlive == true

    fun serves(ip: String, port: Int): Boolean = isAlive && bindAddress == ip && listenPort == port

    fun start() {
        val keyStore = certs.keyStore(bindAddress)
            ?: error("Computer inbox certificate could not be opened")
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, certs.password)
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(kmf.keyManagers, null, SecureRandom())
        val server = LanHttp(bindAddress, listenPort)
        val tls = ssl.socketFactory
        server.setServerSocketFactory { TlsAcceptServerSocket(tls, onLost) }
        // 0 = no read timeout. The events WebSocket sits idle until a text
        // arrives; NanoHTTPD's default 5s timeout closed it on a timer and
        // made the browser reconnect-loop.
        server.start(0, false)
        http = server
    }

    fun stop() {
        http?.stop()
        http = null
        connected.set(0)
        clientCount.value = 0
    }

    private fun phoneFields(settings: app.lantext.data.AppSettings): Map<String, Any> {
        val web = settings.phoneWeb
        return mapOf(
            "palette" to web.palette,
            "mode" to web.mode,
            "fontScale" to web.fontScale.toDouble(),
            "striped" to web.striped,
            "searchAtBottom" to web.searchAtBottom,
            "enterSends" to web.enterSends,
            "showSim" to web.showSim,
            "detailDirection" to web.detailDirection,
            "detailParty" to web.detailParty,
            "detailTime" to web.detailTime,
            "detailType" to web.detailType,
            "detailSim" to web.detailSim,
            "defaultSubId" to web.defaultSubId,
            "ribbonRead" to web.ribbonRead,
            "ribbonDelete" to web.ribbonDelete,
            "ribbonPin" to web.ribbonPin,
            "launcherIcon" to web.launcherIcon.ifBlank { "cyan" },
            "inboxGroup" to web.inboxGroup.ifBlank { "none" },
        )
    }

    private fun folderSnapshot(): DesktopFoldersDto {
        val desk = app.lantext.LanTextApp.instance.phoneDesktop
        return DesktopFoldersDto(
            archivedIds = (sms.archivedThreadIds() + desk?.archived().orEmpty()).distinct(),
            trash = desk?.trashed().orEmpty(),
            blocked = sms.blockedNumbers(),
            scheduled = desk?.scheduled().orEmpty(),
        )
    }

    private inner class LanHttp(host: String, port: Int) : NanoWSD(host, port) {
        override fun serve(session: IHTTPSession): Response {
            val remote = session.remoteIpAddress.orEmpty()
            if (!PrivateNetwork.isPrivateHost(remote)) {
                return json(Response.Status.FORBIDDEN, mapOf("error" to "lan_only"))
            }
            if (isWebsocketRequested(session)) {
                return super.serve(session)
            }
            return try {
                route(session, remote)
            } catch (e: IllegalArgumentException) {
                json(Response.Status.BAD_REQUEST, mapOf("error" to (e.message ?: "bad request")))
            } catch (e: IllegalStateException) {
                json(Response.Status.BAD_REQUEST, mapOf("error" to (e.message ?: "send failed")))
            } catch (e: SecurityException) {
                json(Response.Status.FORBIDDEN, mapOf("error" to "forbidden"))
            } catch (e: Exception) {
                android.util.Log.e("LanText", "request failed", e)
                json(Response.Status.INTERNAL_ERROR, mapOf("error" to (e.message ?: "internal")))
            }
        }

        override fun openWebSocket(handshake: IHTTPSession): WebSocket {
            return EventSocket(handshake)
        }

        private fun route(session: IHTTPSession, remote: String): Response {
            val uri = session.uri.substringBefore('?')
            val method = session.method
            fun q(name: String) = session.parameters[name]?.firstOrNull().orEmpty()

            if ((method == Method.GET || method == Method.POST) && (uri == "/" || uri.isEmpty())) {
                if (method == Method.POST) {
                    try {
                        preferUtf8ContentType(session)
                        session.parseBody(HashMap())
                    } catch (_: Exception) {
                    }
                }
                return asset("web/index.html", "text/html")
            }
            if (method == Method.GET && uri == "/favicon.ico") {
                return asset("web/favicon.svg", "image/svg+xml")
            }

            if (method == Method.GET && uri == "/api/v1/meta") {
                val settings = currentSettings()
                return json(
                    Response.Status.OK,
                    mapOf(
                        "fingerprint" to certs.fingerprintSha256,
                        "listening" to true,
                        "paired" to (deviceFor(session) != null),
                        "gifEnabled" to settings.gifEnabled,
                        "voiceEnabled" to settings.voiceEnabled,
                    ) + phoneFields(settings),
                )
            }

            if (method == Method.POST && uri == "/api/v1/pair") {
                val body = readJson(session)
                val pin = body["pin"] ?: ""
                val name = body["clientName"].orEmpty().ifBlank { session.headers["user-agent"]?.take(60) ?: "Browser" }
                val (ok, extra) = kotlinx.coroutines.runBlocking {
                    pairing.beginPair(
                        pin,
                        name,
                        remote,
                    )
                }
                if (!ok) {
                    val status = if (extra == "locked") Response.Status.FORBIDDEN else Response.Status.UNAUTHORIZED
                    return json(status, mapOf("error" to (extra ?: "invalid")))
                }
                return json(Response.Status.ACCEPTED, mapOf("requestId" to extra))
            }

            if (method == Method.GET && uri.startsWith("/api/v1/pair/")) {
                val id = uri.removePrefix("/api/v1/pair/")
                return when (pairing.pairStatus(id)) {
                    PairingManager.PairStatus.PENDING -> json(Response.Status.OK, mapOf("status" to "pending"))
                    PairingManager.PairStatus.DENIED -> json(Response.Status.OK, mapOf("status" to "denied"))
                    PairingManager.PairStatus.APPROVED -> {
                        val token = pairing.consumeApprovedToken(id)
                            ?: return json(Response.Status.NOT_FOUND, mapOf("status" to "unknown"))
                        val res = json(Response.Status.OK, mapOf("status" to "approved", "token" to token))
                        res.addHeader("Set-Cookie", sessionCookie(token))
                        res
                    }
                    PairingManager.PairStatus.UNKNOWN ->
                        json(Response.Status.NOT_FOUND, mapOf("status" to "unknown"))
                }
            }

            if (uri.startsWith("/api/v1/") && uri != "/api/v1/events") {
                val device = deviceFor(session) ?: return json(Response.Status.UNAUTHORIZED, mapOf("error" to "unpaired"))
                kotlinx.coroutines.runBlocking { pairing.touch(device.id) }
                return rememberBrowserSession(session, api(session, uri, method))
            }

            if (method == Method.GET && !uri.startsWith("/api/")) {
                val rel = uri.trimStart('/')
                if (".." in rel) return json(Response.Status.BAD_REQUEST, mapOf("error" to "bad path"))
                val ext = rel.substringAfterLast('.', "")
                val res = asset("web/$rel", mime(ext))
                if (rel == "sw.js") {
                    res.addHeader("Service-Worker-Allowed", "/")
                }
                return res
            }
            return json(Response.Status.NOT_FOUND, mapOf("error" to "not_found"))
        }

        private fun api(session: IHTTPSession, uri: String, method: Method): Response {
            fun q(name: String) = session.parameters[name]?.firstOrNull().orEmpty()
            return kotlinx.coroutines.runBlocking {
                when {
                    method == Method.GET && uri == "/api/v1/session" -> {
                        val settings = currentSettings()
                        json(
                            Response.Status.OK,
                            mapOf(
                                "ok" to true,
                                "gifEnabled" to settings.gifEnabled,
                                "voiceEnabled" to settings.voiceEnabled,
                                "pageVersion" to pageVersion,
                                "trashEnabled" to (app.lantext.LanTextApp.instance.phoneDesktop?.hasTrash == true),
                                "scheduleEnabled" to (app.lantext.LanTextApp.instance.phoneDesktop?.canSchedule == true),
                            ) + phoneFields(settings),
                        )
                    }
                    method == Method.DELETE && uri == "/api/v1/session" -> {
                        deviceFor(session)?.let { pairing.revoke(it.id) }
                        val res = json(Response.Status.OK, mapOf("ok" to true))
                        res.addHeader(
                            "Set-Cookie",
                            "$COOKIE=; Path=/; Max-Age=0; Secure; HttpOnly; SameSite=Strict",
                        )
                        res
                    }
                    method == Method.GET && uri == "/api/v1/conversations" ->
                        jsonRaw(json.encodeToString(decorateConversations(sms.conversations())))
                    method == Method.GET && uri.matches(Regex("/api/v1/conversations/[^/]+/messages")) -> {
                        val id = uri.split("/")[4]
                        val before = q("before").toLongOrNull()
                        val limit = q("limit").toIntOrNull()?.coerceIn(1, 100) ?: 40
                        jsonRaw(json.encodeToString(sms.messages(id, before, limit)))
                    }
                    method == Method.POST && uri.matches(Regex("/api/v1/conversations/[^/]+/read")) -> {
                        sms.markRead(uri.split("/")[4])
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.DELETE && uri.matches(Regex("/api/v1/conversations/[^/]+/messages/[^/]+")) -> {
                        val messageId = uri.split("/").getOrNull(6).orEmpty()
                        if (sms.deleteMessage(messageId)) {
                            json(Response.Status.OK, mapOf("ok" to true))
                        } else {
                            json(Response.Status.BAD_REQUEST, mapOf("error" to "Could not delete that message."))
                        }
                    }
                    method == Method.DELETE && uri.matches(Regex("/api/v1/conversations/[^/]+")) -> {
                        val id = uri.split("/").getOrNull(4).orEmpty()
                        val desk = app.lantext.LanTextApp.instance.phoneDesktop
                        if (desk != null && desk.hasTrash && desk.moveToTrash(id)) {
                            sms.emitRefresh()
                            json(Response.Status.OK, mapOf("ok" to true, "trashed" to true))
                        } else if (sms.deleteConversation(id)) {
                            json(Response.Status.OK, mapOf("ok" to true))
                        } else {
                            json(Response.Status.BAD_REQUEST, mapOf("error" to "Could not delete that conversation."))
                        }
                    }
                    method == Method.GET && uri == "/api/v1/folders" ->
                        jsonRaw(json.encodeToString(folderSnapshot()))
                    method == Method.POST && uri.matches(Regex("/api/v1/conversations/[^/]+/unread")) -> {
                        val id = uri.split("/")[4]
                        json(Response.Status.OK, mapOf("ok" to sms.markUnread(id)))
                    }
                    method == Method.POST && uri.matches(Regex("/api/v1/conversations/[^/]+/archive")) -> {
                        val id = uri.split("/")[4]
                        val desk = app.lantext.LanTextApp.instance.phoneDesktop
                        if (desk != null) desk.setArchived(id, true) else sms.setArchived(id, true)
                        sms.emitRefresh()
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.POST && uri.matches(Regex("/api/v1/conversations/[^/]+/unarchive")) -> {
                        val id = uri.split("/")[4]
                        val desk = app.lantext.LanTextApp.instance.phoneDesktop
                        if (desk != null) desk.setArchived(id, false) else sms.setArchived(id, false)
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.POST && uri == "/api/v1/blocked" -> {
                        val req = json.decodeFromString<BlockRequest>(readBody(session))
                        sms.blockNumber(req.number)
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.DELETE && uri == "/api/v1/blocked" -> {
                        sms.unblockNumber(q("number"))
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.POST && uri.matches(Regex("/api/v1/trash/[^/]+/restore")) -> {
                        val desk = app.lantext.LanTextApp.instance.phoneDesktop
                            ?: return@runBlocking json(Response.Status.NOT_FOUND, mapOf("error" to "not_found"))
                        desk.restoreTrash(uri.split("/")[4])
                        sms.emitRefresh()
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.DELETE && uri.matches(Regex("/api/v1/trash/[^/]+")) -> {
                        val desk = app.lantext.LanTextApp.instance.phoneDesktop
                            ?: return@runBlocking json(Response.Status.NOT_FOUND, mapOf("error" to "not_found"))
                        desk.deleteTrash(uri.split("/")[4])
                        sms.emitRefresh()
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.POST && uri == "/api/v1/scheduled" -> {
                        val desk = app.lantext.LanTextApp.instance.phoneDesktop
                        if (desk == null || !desk.canSchedule) {
                            return@runBlocking json(Response.Status.NOT_FOUND, mapOf("error" to "Scheduling is not available on this phone"))
                        }
                        val req = json.decodeFromString<ScheduleRequest>(readBody(session))
                        val recipients = req.recipients.map { it.trim() }.filter { it.isNotEmpty() }
                        val problem = when {
                            req.body.isBlank() -> "Write a message first"
                            recipients.isEmpty() -> "No recipients"
                            req.sendAt <= System.currentTimeMillis() -> "Pick a time in the future"
                            req.body.length > MAX_SCHEDULED_CHARS -> "That message is too long to schedule"
                            else -> null
                        }
                        if (problem != null) return@runBlocking json(Response.Status.BAD_REQUEST, mapOf("error" to problem))
                        val id = desk.schedule(recipients, req.body.trim(), req.sendAt, req.subscriptionId)
                            ?: return@runBlocking json(Response.Status.INTERNAL_ERROR, mapOf("error" to "Could not schedule that message"))
                        sms.emitRefresh()
                        json(Response.Status.CREATED, mapOf("ok" to true, "id" to id))
                    }
                    method == Method.DELETE && uri.matches(Regex("/api/v1/scheduled/[^/]+")) -> {
                        val desk = app.lantext.LanTextApp.instance.phoneDesktop
                            ?: return@runBlocking json(Response.Status.NOT_FOUND, mapOf("error" to "not_found"))
                        desk.cancelScheduled(uri.split("/")[4])
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.POST && uri.matches(Regex("/api/v1/conversations/[^/]+/pin")) -> {
                        val id = uri.split("/")[4]
                        val req = json.decodeFromString<PinRequest>(readBody(session))
                        app.lantext.LanTextApp.instance.settings.setThreadPinned(id, req.pinned)
                        sms.emitRefresh()
                        json(Response.Status.OK, mapOf("ok" to true, "pinned" to req.pinned))
                    }
                    method == Method.POST && uri == "/api/v1/conversations" -> {
                        val req = json.decodeFromString<SendRequest>(readBody(session))
                        jsonRaw(json.encodeToString(sendOutgoing(req, req.recipients)), 202)
                    }
                    method == Method.POST && uri.matches(Regex("/api/v1/conversations/[^/]+/messages")) -> {
                        val threadId = uri.split("/")[4]
                        val req = json.decodeFromString<SendRequest>(readBody(session))
                        // The thread's own members, so a group reply goes to the whole group.
                        val dest = sms.participants(threadId, "")
                            .ifEmpty { req.recipients }
                            .ifEmpty { recipientsForThread(threadId) }
                        jsonRaw(json.encodeToString(sendOutgoing(req, dest)), 202)
                    }
                    method == Method.GET && uri == "/api/v1/search" -> {
                        val pinned = currentSettings().pinnedThreadIds
                        val hits = sms.search(q("q")).map { hit ->
                            hit.copy(conversation = hit.conversation.copy(pinned = hit.conversation.id in pinned))
                        }
                        jsonRaw(json.encodeToString(hits))
                    }
                    method == Method.GET && uri.matches(Regex("/api/v1/conversations/[^/]+/people")) -> {
                        val id = uri.split("/")[4]
                        contacts.refresh()
                        var numbers = sms.participants(id, "")
                        if (numbers.isEmpty()) {
                            val convo = sms.conversations().firstOrNull { it.id == id }
                            numbers = convo?.recipients.orEmpty()
                        }
                        jsonRaw(json.encodeToString(contacts.detailsForNumbers(numbers)))
                    }
                    method == Method.GET && uri == "/api/v1/contacts" -> {
                        contacts.refresh()
                        jsonRaw(json.encodeToString(contacts.search(q("q"))))
                    }
                    method == Method.POST && uri == "/api/v1/contacts" -> {
                        val req = json.decodeFromString<CreateContactRequest>(readBody(session))
                        val created = contacts.createContact(req.name, req.number)
                        sms.emitRefresh()
                        jsonRaw(json.encodeToString(created), 201)
                    }
                    method == Method.POST && uri.matches(Regex("/api/v1/contacts/[^/]+/phones")) -> {
                        val id = uri.split("/")[4]
                        val req = json.decodeFromString<AddPhoneRequest>(readBody(session))
                        val updated = contacts.addPhoneToContact(id, req.number)
                        sms.emitRefresh()
                        jsonRaw(json.encodeToString(updated))
                    }
                    method == Method.GET && uri == "/api/v1/contacts/photo" -> {
                        val photo = contacts.photo(q("number"))
                            ?: return@runBlocking notFound()
                        bytes(photo.bytes, photo.mime)
                    }
                    method == Method.GET && uri.startsWith("/api/v1/media/") -> {
                        val part = sms.mediaPart(uri.removePrefix("/api/v1/media/"))
                            ?: return@runBlocking notFound()
                        bytes(part.second, part.first)
                    }
                    method == Method.POST && uri == "/api/v1/appearance" -> {
                        val req = json.decodeFromString<AppearanceRequest>(readBody(session))
                        app.lantext.LanTextApp.instance.settings.setAppearance(req.palette, req.mode)
                        json(Response.Status.OK, mapOf("ok" to true))
                    }
                    method == Method.GET && uri == "/api/v1/gifs" -> {
                        val settings = currentSettings()
                        if (!settings.gifEnabled) {
                            json(Response.Status.FORBIDDEN, mapOf("error" to "GIF sending is turned off on the phone."))
                        } else {
                            jsonRaw(json.encodeToString(GifSearch.search(q("q"), settings.gifApiKey)))
                        }
                    }
                    method == Method.GET && uri == "/api/v1/gif-file" -> {
                        val target = q("u")
                        if (!GifSearch.isAllowed(target)) {
                            json(Response.Status.BAD_REQUEST, mapOf("error" to "That GIF source is not allowed"))
                        } else {
                            try {
                                bytes(GifSearch.download(target), "image/gif")
                            } catch (_: IllegalArgumentException) {
                                json(Response.Status.BAD_REQUEST, mapOf("error" to "Could not load that GIF"))
                            } catch (_: IllegalStateException) {
                                json(Response.Status.INTERNAL_ERROR, mapOf("error" to "Could not load that GIF"))
                            }
                        }
                    }
                    method == Method.GET && uri.matches(Regex("/api/v1/conversations/[^/]+/pdf")) -> {
                        val id = uri.split("/")[4]
                        val convo = sms.conversations().firstOrNull { it.id == id }
                        val msgs = sms.messages(id, null, 1500)
                        val pdf = ThreadPdf.render(
                            title = convo?.displayName ?: "Conversation",
                            subtitle = convo?.address.orEmpty(),
                            messages = msgs,
                            loadImage = { partId -> sms.mediaPart(partId)?.second },
                        )
                        val filename = ThreadPdf.fileName(convo?.displayName ?: "thread")
                        val res = bytes(pdf, "application/pdf")
                        res.addHeader("Content-Disposition", "attachment; filename=\"$filename\"")
                        res
                    }
                    else -> json(Response.Status.NOT_FOUND, mapOf("error" to "not_found"))
                }
            }
        }

        private suspend fun sendOutgoing(
            req: SendRequest,
            recipients: List<String>,
        ): app.lantext.sms.MessageDto {
            val url = req.mediaUrl?.takeIf { it.isNotBlank() }
            val image = req.imageBase64?.takeIf { it.isNotBlank() }
            val settings = currentSettings()
            val mime = req.imageMime.orEmpty()
            val sub = req.subscriptionId ?: settings.phoneWeb.defaultSubId.takeIf { it >= 0 }
            val desk = app.lantext.LanTextApp.instance.phoneDesktop
            if (desk != null) return sendThroughHost(desk, req, recipients, sub)
            return when {
                url != null -> {
                    require(settings.gifEnabled) { "GIF sending is turned off on the phone." }
                    val bytes = GifSearch.download(url)
                    sms.sendMms(recipients, req.body, bytes, "image/gif", sub)
                }
                image != null -> {
                    if (mime.contains("gif", ignoreCase = true)) {
                        require(settings.gifEnabled) { "GIF sending is turned off on the phone." }
                    }
                    if (mime.startsWith("audio/")) {
                        require(settings.voiceEnabled) { "Voice messages are turned off on the phone." }
                    }
                    val bytes = android.util.Base64.decode(image, android.util.Base64.DEFAULT)
                    require(bytes.isNotEmpty()) { "Attachment was empty" }
                    sms.sendMms(recipients, req.body, bytes, req.imageMime, sub)
                }
                else -> sms.sendSms(recipients, req.body, sub)
            }
        }

        private suspend fun sendThroughHost(
            desk: app.lantext.PhoneDesktop,
            req: SendRequest,
            recipients: List<String>,
            sub: Int?,
        ): app.lantext.sms.MessageDto {
            val settings = currentSettings()
            val url = req.mediaUrl?.takeIf { it.isNotBlank() }
            val image = req.imageBase64?.takeIf { it.isNotBlank() }
            var mime = req.imageMime.orEmpty()
            val bytes = when {
                url != null -> {
                    require(settings.gifEnabled) { "GIF sending is turned off on the phone." }
                    mime = "image/gif"
                    GifSearch.download(url)
                }
                image != null -> {
                    if (mime.contains("gif", ignoreCase = true)) {
                        require(settings.gifEnabled) { "GIF sending is turned off on the phone." }
                    }
                    if (mime.startsWith("audio/")) {
                        require(settings.voiceEnabled) { "Voice messages are turned off on the phone." }
                    }
                    android.util.Base64.decode(image, android.util.Base64.DEFAULT)
                        .also { require(it.isNotEmpty()) { "Attachment was empty" } }
                }
                else -> null
            }
            require(recipients.isNotEmpty()) { "No recipients" }
            val thread = desk.send(recipients, req.body, bytes, mime.ifBlank { null }, sub)
            val mms = bytes != null || recipients.size > 1
            return app.lantext.sms.MessageDto(
                id = "local-${System.currentTimeMillis()}",
                threadId = thread.toString(),
                address = recipients.joinToString(", "),
                displayName = recipients.first(),
                body = req.body,
                timestamp = System.currentTimeMillis(),
                incoming = false,
                type = if (mms) "mms" else "sms",
                status = "sent",
            )
        }

        private suspend fun recipientsForThread(threadId: String): List<String> {
            val convo = sms.conversations().firstOrNull { it.id == threadId }
            val fromList = convo?.recipients.orEmpty()
            if (fromList.isNotEmpty()) return fromList
            return convo?.address?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
        }

        private fun deviceFor(session: IHTTPSession): PairedDevice? {
            val token = presentedToken(session.headers)
            return token?.let { kotlinx.coroutines.runBlocking { pairing.deviceForToken(it) } }
        }

        private fun rememberBrowserSession(session: IHTTPSession, response: Response): Response {
            val header = session.headers["authorization"] ?: return response
            if (!header.startsWith("Bearer ", ignoreCase = true)) return response
            val bearer = header.substring("Bearer ".length).trim()
            if (bearer.isEmpty() || cookie(session, COOKIE) == bearer) return response
            response.addHeader("Set-Cookie", sessionCookie(bearer))
            return response
        }

        private fun cookie(session: IHTTPSession, name: String): String? {
            val raw = session.headers["cookie"].orEmpty()
            return raw.split(';').map { it.trim() }
                .firstOrNull { it.startsWith("$name=") }
                ?.substringAfter("=")
        }

        /** Fingerprint of the page's files, so an open tab can tell the phone app was updated. */
        private val pageVersion: String by lazy {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            for (name in listOf("index.html", "app.js", "styles.css")) {
                runCatching { context.assets.open("web/$name").use { digest.update(it.readBytes()) } }
            }
            digest.digest().take(6).joinToString("") { "%02x".format(it) }
        }

        private fun asset(path: String, mime: String): Response {
            val stream = try {
                context.assets.open(path)
            } catch (_: Exception) {
                return json(Response.Status.NOT_FOUND, mapOf("error" to "not_found"))
            }
            val bytes = brandAsset(mime, stream.use { it.readBytes() })
            val res = newFixedLengthResponse(Response.Status.OK, mime, bytes.inputStream(), bytes.size.toLong())
            secure(res, cacheable = true)
            return res
        }

        private fun brandAsset(mime: String, bytes: ByteArray): ByteArray {
            val name = (context.applicationContext as? app.lantext.LanTextApp)?.productLabel?.trim().orEmpty()
            if (name.isEmpty()) return bytes
            val textual = mime.startsWith("text/") ||
                mime.contains("javascript") ||
                mime.contains("json") ||
                mime.contains("svg") ||
                mime.contains("xml")
            if (!textual) return bytes
            val text = bytes.toString(Charsets.UTF_8)
            val branded = app.lantext.brandProductText(text, name)
            return if (branded == text) bytes else branded.toByteArray(Charsets.UTF_8)
        }

        private fun json(status: Response.IStatus, body: Map<String, Any?>): Response {
            val encoded = org.json.JSONObject(body).toString()
            val res = newFixedLengthResponse(status, "application/json; charset=utf-8", encoded)
            secure(res)
            return res
        }

        private fun jsonRaw(encoded: String, code: Int = 200): Response {
            val st = Response.Status.lookup(code) ?: Response.Status.OK
            val res = newFixedLengthResponse(st, "application/json; charset=utf-8", encoded)
            secure(res)
            return res
        }

        private fun bytes(data: ByteArray, mime: String): Response {
            val res = newFixedLengthResponse(Response.Status.OK, mime, data.inputStream(), data.size.toLong())
            secure(res)
            return res
        }

        private fun notFound(): Response = json(Response.Status.NOT_FOUND, mapOf("error" to "not_found"))

        private fun secure(res: Response, cacheable: Boolean = false) {
            res.addHeader("X-Content-Type-Options", "nosniff")
            res.addHeader("X-Frame-Options", "DENY")
            res.addHeader("Referrer-Policy", "no-referrer")
            res.addHeader(
                "Content-Security-Policy",
                "default-src 'self'; img-src 'self' data: blob: https://upload.wikimedia.org; " +
                    "media-src 'self' blob:; style-src 'self' 'unsafe-inline'; script-src 'self'; " +
                    "worker-src 'self'; connect-src 'self'; frame-ancestors 'none'; " +
                    "base-uri 'self'; form-action 'self'",
            )
            res.addHeader("Cache-Control", if (cacheable) "no-cache" else "no-store")
        }

        private fun preferUtf8ContentType(session: IHTTPSession) {
            val headers = session.headers
            val type = headers["content-type"]
            if (type != null && type.contains("charset", ignoreCase = true)) return
            headers["content-type"] = NanoHTTPD.ContentType(type).tryUTF8().contentTypeHeader
        }

        private fun readBody(session: IHTTPSession): String {
            preferUtf8ContentType(session)
            val files = HashMap<String, String>()
            session.parseBody(files)
            val len = session.headers["content-length"]?.toIntOrNull() ?: 0
            if (files.containsKey("postData")) return files["postData"].orEmpty()
            val posted = session.parameters["postData"]?.firstOrNull()
            if (posted != null) return posted
            if (len == 0) return ""
            val buf = ByteArray(len)
            session.inputStream.read(buf)
            return String(buf, Charsets.UTF_8)
        }

        private fun currentSettings() = kotlinx.coroutines.runBlocking {
            app.lantext.LanTextApp.instance.settings.current()
        }

        private fun decorateConversations(list: List<ConversationDto>): List<ConversationDto> {
            val pinned = currentSettings().pinnedThreadIds
            return list
                .map { it.copy(pinned = it.id in pinned) }
                .sortedWith(
                    compareByDescending<ConversationDto> { it.pinned }
                        .thenByDescending { it.timestamp },
                )
        }

        private fun readJson(session: IHTTPSession): Map<String, String> {
            val raw = readBody(session)
            if (raw.isBlank()) return emptyMap()
            val obj = org.json.JSONObject(raw)
            return obj.keys().asSequence().associateWith { obj.optString(it) }
        }

        private fun mime(ext: String): String = when (ext.lowercase()) {
            "html" -> "text/html"
            "js" -> "application/javascript"
            "css" -> "text/css"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "pdf" -> "application/pdf"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    private inner class EventSocket(handshake: NanoHTTPD.IHTTPSession) : NanoWSD.WebSocket(handshake) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var job: Job? = null
        private var counted = false

        override fun onOpen() {
            val token = presentedToken(handshakeRequest.headers)
            val device = token?.let { kotlinx.coroutines.runBlocking { pairing.deviceForToken(it) } }
            if (device == null) {
                close(NanoWSD.WebSocketFrame.CloseCode.PolicyViolation, "unpaired", false)
                return
            }
            clientCount.value = connected.incrementAndGet()
            counted = true
            job = scope.launch {
                launch {
                    while (isActive) {
                        delay(PING_INTERVAL_MS)
                        try {
                            ping(ByteArray(0))
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
                launch {
                    app.lantext.LanTextApp.instance.settings.settings.collect { s ->
                        try {
                            val event = org.json.JSONObject()
                                .put("type", "settings")
                                .put("gifEnabled", s.gifEnabled)
                                .put("voiceEnabled", s.voiceEnabled)
                            phoneFields(s).forEach { (key, value) -> event.put(key, value) }
                            send(event.toString())
                        } catch (_: Exception) {
                        }
                    }
                }
                sms.events.collect { payload ->
                    try {
                        send(payload)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        override fun onClose(code: NanoWSD.WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) {
            job?.cancel()
            scope.cancel()
            if (counted) {
                counted = false
                clientCount.value = connected.updateAndGet { (it - 1).coerceAtLeast(0) }
            }
        }

        override fun onMessage(message: NanoWSD.WebSocketFrame?) = Unit
        override fun onPong(pong: NanoWSD.WebSocketFrame?) = Unit
        override fun onException(exception: java.io.IOException?) {
            job?.cancel()
            scope.cancel()
        }
    }

    companion object {
        const val COOKIE = "lt_session"
        private const val PING_INTERVAL_MS = 120_000L

        /** Scheduled texts go out as SMS; this keeps a pasted novel from being queued. */
        private const val MAX_SCHEDULED_CHARS = 5_000

        internal fun presentedToken(headers: Map<String, String>?): String? {
            val header = headers?.get("authorization")
            if (header != null && header.startsWith("Bearer ", ignoreCase = true)) {
                return header.substring("Bearer ".length).trim().ifBlank { null }
            }
            return headers?.get("cookie").orEmpty()
                .split(';')
                .map { it.trim() }
                .firstOrNull { it.startsWith("$COOKIE=") }
                ?.substringAfter("=")
                ?.ifBlank { null }
        }

        internal fun sessionCookie(token: String): String =
            "$COOKIE=$token; Path=/; Max-Age=34560000; Secure; HttpOnly; SameSite=Strict"
    }
}
