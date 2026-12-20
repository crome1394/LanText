package app.lantext.sms

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupNamesTest {
    @Test
    fun groupIsNamedForEveryMemberNotTheLastSender() {
        assertEquals("Ann, Bob, +1 555-0101", groupTitle(listOf("Ann", " Bob ", "", "+1 555-0101")))
        assertEquals("Group", groupTitle(emptyList()))
    }

    @Test
    fun ownNumberIsLeftOutOfMembersHoweverItIsWritten() {
        val members = listOf("+19185550674", "+14255550469", "+16185132218")
        assertEquals(
            listOf("+14255550469", "+16185132218"),
            withoutOwnNumbers(members, listOf("(918) 555-0674"), "US"),
        )
        assertEquals(members, withoutOwnNumbers(members, emptyList(), "US"))
    }

    @Test
    fun aThreadWithOnlyYourOwnNumberKeepsIt() {
        assertEquals(listOf("+19185550674"), withoutOwnNumbers(listOf("+19185550674"), listOf("+19185550674"), "US"))
    }
}
