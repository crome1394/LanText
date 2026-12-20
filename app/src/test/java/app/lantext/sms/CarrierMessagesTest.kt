package app.lantext.sms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarrierMessagesTest {
    @Test
    fun visualVoicemailSetupTextsAreRecognized() {
        assertTrue(isVisualVoicemailCommand("GET?c=ATTV:Pixel 9/17:4.2&v=...&dt=6"))
        assertTrue(isVisualVoicemailCommand("STATUS"))
        assertTrue(isVisualVoicemailCommand("Activate:pv=13;ct=Pixel;pt=5499;//VVM"))
        assertTrue(isVisualVoicemailCommand("Deactivate:pv=13;ct=Pixel"))
        assertTrue(isVisualVoicemailCommand("//VVM:STATUS:st=R;rc=0"))
    }

    @Test
    fun peoplesTextsAreNeverHidden() {
        assertFalse(isVisualVoicemailCommand(null))
        assertFalse(isVisualVoicemailCommand(""))
        assertFalse(isVisualVoicemailCommand("Status?"))
        assertFalse(isVisualVoicemailCommand("STATUS update: running late"))
        assertFalse(isVisualVoicemailCommand("Activate your card at example.com"))
        assertFalse(isVisualVoicemailCommand("get?c= what"))
        assertFalse(isVisualVoicemailCommand("Can you GET?c=ATTV:x for me"))
    }
}
