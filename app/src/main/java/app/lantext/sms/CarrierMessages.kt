package app.lantext.sms

/**
 * Visual voicemail setup texts: the phone's dialer asks the carrier's voicemail
 * server for status ("GET?c=ATTV:Pixel 9/17:4.2…" to AT&T, "STATUS" or
 * "Activate:pv=…" under OMTP), and servers answer with "//VVM:…". They land in
 * the message store as ordinary texts but nobody wrote them, so the inbox hides
 * them, as Google Messages does. Matched exactly, so a person's text is never hidden.
 */
private val VISUAL_VOICEMAIL_COMMAND = Regex(
    "^(?:GET\\?c=[A-Z0-9]+:\\S|STATUS$|(?:Activate|Deactivate):pv=\\d|//VVM:[A-Z]+:)",
)

fun isVisualVoicemailCommand(body: String?): Boolean =
    body != null && VISUAL_VOICEMAIL_COMMAND.containsMatchIn(body.trim())
