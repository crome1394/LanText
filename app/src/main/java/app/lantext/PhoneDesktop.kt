package app.lantext

import app.lantext.sms.DesktopSchedule
import app.lantext.sms.DesktopTrash

/** Phone-only lists the computer inbox cannot read from telephony. */
interface PhoneDesktop {
    fun trashed(): List<DesktopTrash>
    fun scheduled(): List<DesktopSchedule>
    fun restoreTrash(threadId: String)
    fun deleteTrash(threadId: String)
    fun cancelScheduled(id: String)

    /**
     * Moves a conversation to the host's Trash, as its own Delete does. Returns false
     * when the host has no Trash; the computer inbox then deletes for good.
     */
    fun moveToTrash(threadId: String): Boolean = false

    /** The computer read this conversation, so the host can clear its notification. */
    fun conversationRead(threadId: String) = Unit

    /** Whether [moveToTrash] works, so the computer inbox words its Delete prompt right. */
    val hasTrash: Boolean get() = false

    /**
     * Schedules a text the host sends at [sendAt], the way its own composer
     * does. Returns the new item's id, or null when the host has no scheduler.
     */
    fun schedule(recipients: List<String>, body: String, sendAt: Long, subscriptionId: Int?): String? = null

    /**
     * This phone's own numbers, which carriers list among a group's members.
     * The computer inbox leaves them out of group names and replies.
     */
    fun ownNumbers(): List<String> = emptyList()

    /** Whether [schedule] works on this host, so the computer inbox can offer it. */
    val canSchedule: Boolean get() = false

    /**
     * Threads the host archived itself. Stock Android's provider has no writable
     * archived flag (a thread update lands on the sms and pdu tables), so hosts keep it.
     */
    fun archived(): List<String>
    fun setArchived(threadId: String, archived: Boolean)

    /**
     * Sends the way the host's own composer does: one group MMS to several people,
     * text included, and this phone's number left out. Returns the thread id.
     */
    suspend fun send(recipients: List<String>, body: String, attachment: ByteArray?, mime: String?, subscriptionId: Int?): Long
}
