package app.frict.android

import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val ID = "AAAAAAAAAAAAAAAAAAAAAA"
private const val USER = "DUABCDEFGHIJKLMNOPQRSTUVWXYZ"
private const val OTHER = "DU234567234567234567234567AB"
private val account = testAccount(USER)
private val other = testAccount(OTHER, "other.frict.test")
private val login = mapOf("challenge_id" to ID, "user_id" to USER)

class PushTest {
    @Test
    fun loginPushNamesItsChallengeAndUser() {
        assertEquals(LoginPush(ID, USER), parsePush(mapOf("challenge_id" to ID, "user_id" to USER)))
    }

    @Test
    fun detailsInAPushAreIgnored() {
        assertEquals(LoginPush(ID, USER), parsePush(mapOf("challenge_id" to ID, "user_id" to USER, "username" to "mallory", "ipaddr" to "198.51.100.1")))
    }

    @Test
    fun aPushWithoutAValidChallengeIdIsIgnored() {
        assertNull(parsePush(mapOf("user_id" to USER)))
        assertNull(parsePush(mapOf("challenge_id" to "", "user_id" to USER)))
        assertNull(parsePush(mapOf("challenge_id" to "A".repeat(21), "user_id" to USER)))
        assertNull(parsePush(mapOf("challenge_id" to "A".repeat(21) + "/", "user_id" to USER)))
        assertNull(parsePush(mapOf("alert_id" to ID, "user_id" to USER)))
    }

    @Test
    fun aPushWithoutAValidUserIdIsIgnored() {
        assertNull(parsePush(mapOf("challenge_id" to ID)))
        assertNull(parsePush(mapOf("challenge_id" to ID, "user_id" to "")))
        assertNull(parsePush(mapOf("challenge_id" to ID, "user_id" to "DU" + "A".repeat(25))))
        assertNull(parsePush(mapOf("challenge_id" to ID, "user_id" to USER.lowercase())))
        assertNull(parsePush(mapOf("challenge_id" to ID, "username" to "mallory")))
    }

    @Test
    fun aPushForOneAccountIsNotifiedAtOnce() {
        assertEquals(PushAction.Notify(account, ID), pushAction(login, listOf(other, account), emptyList(), null))
    }

    @Test
    fun aPushForNoAccountIsDropped() {
        assertEquals(PushAction.NoAccount(USER, 0), pushAction(login, listOf(other), emptyList(), null))
    }

    @Test
    fun aPushForAUserIdOnTwoAccountsIsDropped() {
        val twin = account.copy(host = "twin.frict.test")
        assertEquals(PushAction.NoAccount(USER, 2), pushAction(login, listOf(account, twin), emptyList(), null))
    }

    @Test
    fun aPushForAPendingRemovalRetriesItWithoutANotification() {
        val removal = PendingRemoval(account)
        val elsewhere = PendingRemoval(other)
        assertEquals(PushAction.RetryRemoval(listOf(removal)), pushAction(login, listOf(other), listOf(elsewhere, removal), null))
        assertEquals(PushAction.RetryRemoval(listOf(removal)), pushAction(login, emptyList(), listOf(removal), NotificationsOff.APP))
    }

    @Test
    fun anAccountWinsOverAPendingRemovalOfTheSameUserId() {
        assertEquals(PushAction.Notify(account, ID), pushAction(login, listOf(account), listOf(PendingRemoval(account)), null))
    }

    @Test
    fun aMalformedPushIsDroppedBeforeLookingForItsAccount() {
        assertEquals(PushAction.Malformed(setOf("user_id")), pushAction(mapOf("user_id" to USER), listOf(account), emptyList(), null))
    }

    @Test
    fun aPushWhileNotificationsAreOffSaysWhy() {
        assertEquals(PushAction.Off(NotificationsOff.APP, account, ID), pushAction(login, listOf(account), emptyList(), NotificationsOff.APP))
        assertEquals(PushAction.Off(NotificationsOff.CHANNEL, account, ID), pushAction(login, listOf(account), emptyList(), NotificationsOff.CHANNEL))
    }

    @Test
    fun notificationsAreOffWhenTheAppsAreOrTheLoginChannelIs() {
        assertEquals(NotificationsOff.APP, notificationsOff(false, NotificationManager.IMPORTANCE_HIGH))
        assertEquals(NotificationsOff.APP, notificationsOff(false, null))
        assertEquals(NotificationsOff.CHANNEL, notificationsOff(true, NotificationManager.IMPORTANCE_NONE))
        assertNull(notificationsOff(true, NotificationManager.IMPORTANCE_HIGH))
        assertNull(notificationsOff(true, NotificationManager.IMPORTANCE_LOW))
        assertNull(notificationsOff(true, null))
    }

    @Test
    fun theFidIsSentOnlyOnceRegistrationSucceeds() {
        var done: ((Exception?) -> Unit)? = null
        val events = mutableListOf<String>()
        registerThenSendFid({ done = it }, { events += "sent" }, { events += "failed: ${it.message}" })
        assertEquals(emptyList<String>(), events)
        checkNotNull(done)(null)
        assertEquals(listOf("sent"), events)
    }

    @Test
    fun aFailedRegistrationSendsNoFidAndSaysWhy() {
        val events = mutableListOf<String>()
        registerThenSendFid({ it(IllegalStateException("API_UNAVAILABLE")) }, { events += "sent" }, { events += "failed: ${it.message}" })
        assertEquals(listOf("failed: API_UNAVAILABLE"), events)
    }
}
