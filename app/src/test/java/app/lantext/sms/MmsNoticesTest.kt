package app.lantext.sms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsNoticesTest {
    @Test
    fun onlyTheDownloadNoticeIsLeftOut() {
        assertTrue(isMmsNotice(130))
        assertFalse(isMmsNotice(132))
        assertFalse(isMmsNotice(-1))
    }

    @Test
    fun rowsWithoutATypeStillCount() {
        assertEquals("(m_type IS NULL OR m_type!=130)", MMS_NOT_NOTICE)
    }
}
