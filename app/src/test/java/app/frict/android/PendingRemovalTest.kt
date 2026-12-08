package app.frict.android

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Remove anyway", then asking the server again until it confirms. */
class PendingRemovalTest {
    private val own = testAccount("DUABCDEFGHIJKLMNOPQRSTUVWXYZ")
    private val admin = testAccount("DU234567234567234567234567AB", host = "admin.frict.test")
    private val store = MemoryAccountStore(own, admin)
    private val events = mutableListOf<String>()
    private val deleteKey = { alias: String -> events += "deleted $alias, ${store.removals.size} pending" }
    private val deleteInstallation = { events += "installation deleted" }

    private fun server(answer: ServerRemoval): (PendingRemoval) -> ServerRemoval = {
        events += "server told for ${it.userId}"
        answer
    }

    @Test
    fun removeAnywayKeepsOnlyTheDeviceKeyAndARecord() {
        assertTrue(removeAnyway(own, store, deleteKey, deleteInstallation))
        assertEquals(listOf(admin), store.load())
        assertEquals(listOf(PendingRemoval(own.host, own.userId, own.keys.device)), store.pendingRemovals())
        assertEquals(listOf("deleted ${own.keys.approval}, 1 pending"), events)
    }

    @Test
    fun removingTheLastAccountAnywayDeletesTheFirebaseInstallationThoughARemovalIsPending() {
        assertTrue(removeAnyway(own, store, deleteKey, deleteInstallation))
        assertTrue(removeAnyway(admin, store, deleteKey, deleteInstallation))
        assertEquals(emptyList<Account>(), store.load())
        assertEquals(2, store.pendingRemovals().size)
        assertEquals(listOf("deleted ${own.keys.approval}, 1 pending", "deleted ${admin.keys.approval}, 2 pending", "installation deleted"), events)
    }

    @Test
    fun removeAnywayKeepsEverythingWhenTheAccountCannotBeRemoved() {
        store.writesSucceed = false
        assertFalse(removeAnyway(own, store, deleteKey, deleteInstallation))
        assertEquals(listOf(own, admin), store.load())
        assertEquals(emptyList<String>(), events)
    }

    private fun pending(): PendingRemoval {
        removeAnyway(own, store, deleteKey, deleteInstallation)
        events.clear()
        return store.pendingRemovals().single()
    }

    @Test
    fun aConfirmedRemovalDeletesTheRecordThenTheDeviceKey() {
        val removal = pending()
        assertEquals(listOf(removal to ServerRemoval.Removed), retryRemovals(listOf(removal), server(ServerRemoval.Removed), store, deleteKey))
        assertEquals(emptyList<PendingRemoval>(), store.pendingRemovals())
        assertEquals(listOf("server told for ${own.userId}", "deleted ${own.keys.device}, 0 pending"), events)
    }

    @Test
    fun anEnrollmentAlreadyGoneFromTheServerEndsTheRemoval() {
        val removal = pending()
        retryRemovals(listOf(removal), server(ServerRemoval.AlreadyGone), store, deleteKey)
        assertEquals(emptyList<PendingRemoval>(), store.pendingRemovals())
        assertEquals(listOf("server told for ${own.userId}", "deleted ${own.keys.device}, 0 pending"), events)
    }

    @Test
    fun theDeviceKeyAndRecordStayUntilTheServerConfirms() {
        val removal = pending()
        for (answer in listOf(ServerRemoval.NotTold("connection refused"), UpdateRequired)) {
            retryRemovals(listOf(removal), server(answer), store, deleteKey)
        }
        assertEquals(listOf(removal), store.pendingRemovals())
        assertEquals(listOf("server told for ${own.userId}", "server told for ${own.userId}"), events)
    }

    @Test
    fun theDeviceKeyStaysWhenTheRecordCannotBeDeleted() {
        val removal = pending()
        store.writesSucceed = false
        retryRemovals(listOf(removal), server(ServerRemoval.Removed), store, deleteKey)
        assertEquals(listOf(removal), store.pendingRemovals())
        assertEquals(listOf("server told for ${own.userId}"), events)
    }

    @Test
    fun aLostDeviceKeyEndsTheRemovalAsNothingCanBeSigned() {
        val removal = pending()
        retryRemovals(listOf(removal), server(ServerRemoval.KeyLost("the device_key is gone")), store, deleteKey)
        assertEquals(emptyList<PendingRemoval>(), store.pendingRemovals())
        assertEquals(listOf("server told for ${own.userId}"), events)
    }

    @Test
    fun aPendingRemovalIsNotCountedTowardTheCap() {
        val full = MemoryAccountStore(*Array(MAX_ACCOUNTS) { testAccount(own.userId, host = "h$it.frict.test") })
        assertTrue(removeAnyway(full.accounts.first(), full, {}, {}))
        val enroller = Enroller({ _, _, _ -> error("no keys in this test") }, {}, full, { error("no server") }, { NO_FID }, { 0 })
        val link = "frict://enroll?code=c&host=new.frict.test&user_id=${admin.userId}"
        assertEquals(EnrollResult.KeysUnavailable("no keys in this test"), enroller.enroll(link, UnlockMode.FINGERPRINT_ONLY))
    }

    @Test
    fun pendingRemovalsSurviveJson() {
        val removals = listOf(PendingRemoval(own), PendingRemoval(legacy))
        assertEquals(removals, pendingRemovalsFromJson(pendingRemovalsToJson(removals)))
    }

    @Test
    fun theRetryIsSignedWithTheDeviceKeyAndRemovesTheEnrollment() {
        val device = p256()
        FakeFrictServer(own.userId, "unused").use { server ->
            server.enrolled(device.public, p256().public)
            val removal = pending()
            val tell = { r: PendingRemoval -> removeEnrollment(DeviceApi(server.url), r.userId, signerOf(device), { 1762345678L }) }
            assertEquals(listOf(removal to ServerRemoval.Removed), retryRemovals(listOf(removal), tell, store, deleteKey))
            assertEquals(listOf(removal to ServerRemoval.AlreadyGone), retryRemovals(listOf(removal), tell, store, deleteKey))
            assertEquals(listOf(REMOVE_PATH, REMOVE_PATH), server.requests.map { it.path })
            assertEquals(emptyList<PendingRemoval>(), store.pendingRemovals())
        }
    }

    @Test
    fun aRetryTheServerAnswers401ForKeepsTheRecordAndDeviceKey() {
        FakeFrictServer(own.userId, "unused").use { server ->
            server.enrolled(p256().public, p256().public)
            val removal = pending()
            val tell = { r: PendingRemoval -> removeEnrollment(DeviceApi(server.url), r.userId, signerOf(p256()), { 1762345678L }) }
            assertEquals(listOf(removal to ServerRemoval.NotTold("HTTP 401 unauthorized")), retryRemovals(listOf(removal), tell, store, deleteKey))
            assertEquals(listOf(removal), store.pendingRemovals())
            assertEquals(emptyList<String>(), events)
        }
    }

    @Test
    fun aSignerThatLostItsKeyIsReportedAsKeyLost() {
        val lost = Signer { throw KeyLostException(LostKey.DEVICE_KEY) }
        assertEquals(ServerRemoval.KeyLost("the device_key is gone"), removeEnrollment(DeviceApi("http://127.0.0.1:9"), own.userId, lost, { 0 }))
    }
}

private val legacy = Account("legacy.frict.test", "DU7777777777777777777777777A", UnlockMode.FINGERPRINT_ONLY, KeyAliases.LEGACY)

private fun p256(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

private fun signerOf(kp: KeyPair) = Signer { data ->
    Signature.getInstance("SHA256withECDSA").run {
        initSign(kp.private)
        update(data)
        sign()
    }
}
