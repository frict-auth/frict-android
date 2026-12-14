package app.frict.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val LINK = "frict://enroll?code=ABC&host=example.com&user_id=DUABC"

class EnrollLinkTest {
    private val link = EnrollLink()

    @Test
    fun anOpenedLinkWasStartedFromTheBrowser() {
        link.open(LINK)
        assertEquals(LINK, link.text)
        assertTrue(link.opened)
    }

    @Test
    fun aScannedOrPastedLinkWasNot() {
        link.enter(LINK)
        assertEquals(LINK, link.text)
        assertFalse(link.opened)
    }

    @Test
    fun editingAnOpenedLinkMakesItTyped() {
        link.open(LINK)
        link.enter("$LINK&x")
        assertFalse(link.opened)
    }

    @Test
    fun clearingForgetsWhereItCameFrom() {
        link.open(LINK)
        link.clear()
        assertEquals("", link.text)
        assertFalse(link.opened)
    }
}
