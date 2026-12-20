package app.lantext.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class WebAssetsTest {
    @Test
    fun appJsParses() {
        val node = nodeBinary()
        assumeTrue("node is required to syntax-check the web shell", node != null)
        val js = webAsset("app.js")
        val proc = ProcessBuilder(node, "--check", js.absolutePath)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals(out, 0, proc.waitFor())
    }

    @Test
    fun gifPreviewsStayOnThePhone() {
        val js = webAsset("app.js").readText()
        assertTrue(js.contains("function gifFileSrc"))
        assertTrue(js.contains("/api/v1/gif-file?u="))
        assertTrue(!js.contains("src=\"\${escapeHtml(hit.url)}\""))
    }

    @Test
    fun desktopShellFollowsGoogleMessagesLayout() {
        val html = webAsset("index.html").readText()
        val css = webAsset("styles.css").readText()
        val js = webAsset("app.js").readText()
        assertTrue(html.contains("class=\"view mail-shell\""))
        assertTrue(html.contains("id=\"new-btn\" class=\"compose-btn\""))
        assertTrue(html.contains(">Compose</button>"))
        assertTrue(html.contains("class=\"thread-title\""))
        assertTrue(html.contains("class=\"compose-field\""))
        assertTrue(!html.contains("class=\"compose-hint\""))
        assertTrue(css.contains("#new-btn.compose-btn"))
        assertTrue(css.substringAfter("#new-btn.compose-btn {").substringBefore("}").contains("background: var(--primary);"))
        assertTrue(js.contains("function joinBubbleRuns"))
        // Message bodies are cached in memory only, never in browser storage.
        assertTrue(js.contains("const threadCache = new Map()"))
        assertTrue(!Regex("""(local|session)Storage\.setItem\([^)]*threadCache""").containsMatchIn(js))
        // The send button is an icon; sending must not replace it with text.
        assertTrue(!js.contains("sendBtn.textContent"))
    }

    @Test
    fun threadHeaderLabels() {
        val html = webAsset("index.html").readText()
        val js = webAsset("app.js").readText()
        val head = html.substringAfter("class=\"thread-head\"").substringBefore("</header>")
        assertTrue(head.contains("aria-label=\"Details\""))
        assertTrue(head.contains("id=\"thread-more-btn\""))
        val more = html.substringAfter("id=\"thread-menu\"").substringBefore("</div>")
        assertTrue(more.contains("id=\"copy-number-btn\"") && more.contains("Copy number"))
        assertTrue(more.contains("id=\"save-contact-btn\""))
        assertTrue(more.contains("id=\"read-btn\"") && more.contains("Mark as read"))
        assertTrue(more.contains("id=\"pdf-btn\"") && more.contains("Download conversation"))
        assertTrue(more.contains("id=\"delete-thread-btn\"") && more.contains("Delete conversation"))
        assertTrue(js.contains("function showThreadMenu"))
        assertTrue(js.contains("class=\"row-pin"))
        assertTrue(js.contains("data-pin="))
        // Each inbox row has a ⋮ that opens the same menu as right-click.
        assertTrue(js.contains("class=\"row-more\"") && js.contains("showConvoMenu(e, more.dataset.more, more)"))
        assertTrue(html.contains("id=\"thread-avatar\""))
        assertTrue(html.contains("id=\"convo-menu\""))
        assertTrue(html.contains("id=\"nav-btn\""))
        val nav = html.substringAfter("id=\"nav-menu\"").substringBefore("</div>")
        assertTrue(nav.contains("id=\"nav-archived\"") && nav.contains("Archived"))
        assertTrue(nav.contains("id=\"nav-trash\"") && nav.contains("Trash"))
        assertTrue(nav.contains("id=\"nav-blocked\"") && nav.contains("Blocked"))
        assertTrue(nav.contains("id=\"nav-scheduled\"") && nav.contains("Scheduled"))
        assertTrue(nav.contains("id=\"nav-settings\"") && nav.contains("Appearance"))
        assertTrue(nav.contains("id=\"refresh-btn\""))
        assertTrue(nav.contains("id=\"nav-help\""))
        assertTrue(nav.contains("id=\"logout-btn\""))
        assertTrue(html.contains("aria-label=\"Mark as unread\""))
        assertTrue(html.contains("aria-label=\"Copy\""))
        assertTrue(html.contains("aria-label=\"Download\""))
        val icons = html.substringAfter("class=\"menu-icons\"")
        val unreadAt = icons.indexOf("id=\"message-menu-unread\"")
        val downloadAt = icons.indexOf("id=\"message-menu-download\"")
        val deleteAt = icons.indexOf("id=\"message-menu-delete\"")
        assertTrue(unreadAt in 0 until downloadAt && downloadAt < deleteAt)
        assertTrue(html.contains("id=\"message-menu-download\""))
        assertTrue(js.contains("function reactionLayout"))
        assertTrue(js.contains("react-chip"))
        assertTrue(!html.contains("id=\"message-menu-share\""))
        assertTrue(!html.contains("id=\"pin-btn\""))
        assertTrue(html.contains(">Close<"))
        assertTrue(js.contains("function copyImage"))
        assertTrue(!html.contains("id=\"voice-btn\""))
        assertTrue(!html.contains("id=\"new-voice-btn\""))
        assertTrue(js.contains("applyLauncherIcon"))
        assertTrue(js.contains("Nothing to react to"))
        assertTrue(!js.contains("voice-btn"))
    }

    @Test
    fun scheduleSendIsOfferedOnlyWhenThePhoneCanSchedule() {
        val html = webAsset("index.html").readText()
        val js = webAsset("app.js").readText()
        assertTrue(html.contains("id=\"schedule-btn\"") && html.substringAfter("id=\"schedule-btn\"").substringBefore(">").contains("hidden"))
        assertTrue(html.contains("id=\"schedule-modal\""))
        assertTrue(js.contains("src.scheduleEnabled"))
        assertTrue(js.contains("api(\"/api/v1/scheduled\""))
    }

    @Test
    fun groupThreadsShowWhoSentEachMessage() {
        val js = webAsset("app.js").readText()
        assertTrue(js.contains("who.className = \"sender\""))
        // A run only joins messages from the same sender.
        assertTrue(js.contains("prev.from === from"))
        assertTrue(js.contains("avatarHtml(c.displayName, c.avatarColor, c.photoUrl, c.isGroup)"))
        assertTrue(js.contains("function conversationNameHtml(c)") && js.contains("class=\"starter\""))
    }

    @Test
    fun pageReloadsItselfAfterThePhoneAppUpdates() {
        val js = webAsset("app.js").readText()
        assertTrue(js.contains("session.pageVersion"))
        assertTrue(js.contains("checkPageVersion();"))
        // A message being written is never thrown away by the reload.
        assertTrue(js.contains("const busy = (composeText.value || \"\").trim()"))
    }

    @Test
    fun bothConversationMenusOfferArchiveAndBlock() {
        val html = webAsset("index.html").readText()
        val js = webAsset("app.js").readText()
        for (id in listOf("archive-thread-btn", "block-thread-btn", "convo-menu-archive", "convo-menu-block")) {
            assertTrue(id, html.contains("id=\"$id\""))
        }
        assertTrue(js.contains("\"/archive\", { method: \"POST\" }"))
        // Delete, Archive and Block each ask first, in the page's own dialog.
        assertTrue(html.contains("id=\"confirm-modal\""))
        assertTrue(js.split("await confirmDialog(").size >= 4)
        assertFalse(js.contains("window.confirm(\"Delete this conversation"))
        // A group has no single number to block.
        assertTrue(js.contains("blockBtn.hidden = !convo || convo.isGroup"))
    }

    @Test
    fun pairFormIsNotDialogMethod() {
        val html = webAsset("index.html").readText()
        assertTrue(html.contains("id=\"pair-form\""))
        assertTrue(
            "method=dialog swallows submit when the form is not inside a <dialog>",
            !html.contains("method=\"dialog\""),
        )
        assertTrue(html.contains("id=\"pair-status\""))
    }

    private fun webAsset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/web/$name"),
            File("app/src/main/assets/web/$name"),
        )
        return candidates.first { it.isFile }
    }

    private fun nodeBinary(): String? {
        val proc = ProcessBuilder("which", "node").redirectErrorStream(true).start()
        if (proc.waitFor() != 0) return null
        return proc.inputStream.bufferedReader().readText().trim().ifBlank { null }
    }
}
