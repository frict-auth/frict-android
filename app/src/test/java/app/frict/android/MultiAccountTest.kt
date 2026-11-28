package app.frict.android

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val OWN = "DUABCDEFGHIJKLMNOPQRSTUVWXYZ"
private const val ADMIN = "DU234567234567234567234567AB"
private const val OWN_CHALLENGE = "AAAAAAAAAAAAAAAAAAAAAA"
private const val ADMIN_CHALLENGE = "BBBBBBBBBBBBBBBBBBBBBB"
private const val HUNG = "DUHUNGHUNGHUNGHUNGHUNGHUNGAB"
private const val NOW = 1762345678L

/** One server holding one enrolled user, and that user's account and keys on this phone. */
private class Enrolled(userId: String, host: String) : AutoCloseable {
    val server = FakeFrictServer(userId, "unused")
    val account = testAccount(userId, host)
    val device = p256()
    val approval = p256()
    val approvals = Approvals(account, DeviceApi(server.url), signerOf(device), { NOW })

    init {
        server.enrolled(device.public, approval.public)
    }

    override fun close() = server.close()
}

private fun p256(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

private fun signerOf(kp: KeyPair) = Signer { data ->
    Signature.getInstance("SHA256withECDSA").run {
        initSign(kp.private)
        update(data)
        sign()
    }
}

/** Two accounts on two servers: the operator's own and an admin account. */
class MultiAccountTest {
    private val own = Enrolled(OWN, "own.frict.test")
    private val admin = Enrolled(ADMIN, "admin.frict.test")
    private val accounts = listOf(own.account, admin.account)
    private val approvals = { a: Account -> listOf(own, admin).single { it.account == a }.approvals }

    @After
    fun close() {
        own.close()
        admin.close()
    }

    private fun requests(e: Enrolled) = e.server.requests.map { it.path }

    @Test
    fun aPushedChallengeIsFetchedOnlyFromItsAccountsServer() {
        admin.server.addChallenge(ADMIN_CHALLENGE, username = "admin")
        val owned = pushedChallenge(LoginPush(ADMIN_CHALLENGE, ADMIN), accounts, approvals)!!
        assertEquals(admin.account, owned.account)
        assertEquals("admin", owned.challenge.username)
        val answered = approvals(owned.account).answer(ADMIN_CHALLENGE, Answer.APPROVE, signerOf(admin.approval))
        assertEquals(AnswerResult.Answered(Answer.APPROVE), answered)
        assertEquals(ChallengeState.APPROVED, admin.server.challenges[ADMIN_CHALLENGE])
        assertEquals(emptyList<String>(), requests(own))
        assertEquals(listOf(CHALLENGE_PATH, ANSWER_PATH), requests(admin))
    }

    @Test
    fun aPushForAnUnknownUserMakesNoRequest() {
        admin.server.addChallenge(ADMIN_CHALLENGE)
        assertNull(pushedChallenge(LoginPush(ADMIN_CHALLENGE, "DU7777777777777777777777777A"), accounts, approvals))
        assertEquals(emptyList<String>(), requests(own))
        assertEquals(emptyList<String>(), requests(admin))
    }

    @Test
    fun aChallengeItsAccountsServerLacksIsDroppedWithoutAskingOthers() {
        admin.server.addChallenge(ADMIN_CHALLENGE)
        assertNull(pushedChallenge(LoginPush(ADMIN_CHALLENGE, OWN), accounts, approvals))
        assertEquals(listOf(CHALLENGE_PATH), requests(own))
        assertEquals(emptyList<String>(), requests(admin))
    }

    @Test
    fun aUserIdOnTwoAccountsMakesNoRequest() {
        admin.server.addChallenge(ADMIN_CHALLENGE)
        val twin = admin.account.copy(host = "twin.frict.test")
        assertNull(pushedChallenge(LoginPush(ADMIN_CHALLENGE, ADMIN), accounts + twin) { if (it == twin) admin.approvals else approvals(it) })
        assertEquals(emptyList<String>(), requests(own))
        assertEquals(emptyList<String>(), requests(admin))
    }

    @Test
    fun eachAccountPollsItsOwnServer() {
        own.server.addChallenge(OWN_CHALLENGE, username = "operator")
        admin.server.addChallenge(ADMIN_CHALLENGE, username = "admin")
        admin.server.pollInterval = 3
        val polls = accounts.associateWith { approvals(it).poll(null) }
        assertEquals("operator", ((polls.getValue(own.account).update) as PollUpdate.Show).challenge.username)
        assertEquals("admin", ((polls.getValue(admin.account).update) as PollUpdate.Show).challenge.username)
        assertEquals(3L, polls.getValue(admin.account).nextSeconds)
    }

    @Test
    fun aChallengeShownForOneAccountIsWithdrawnOnlyThere() {
        own.server.addChallenge(OWN_CHALLENGE)
        admin.server.addChallenge(ADMIN_CHALLENGE, state = ChallengeState.APPROVED)
        val shown = mapOf(own.account to OWN_CHALLENGE, admin.account to ADMIN_CHALLENGE)
        val polls = accounts.associateWith { approvals(it).poll(shown[it]) }
        assertEquals(PollUpdate.NoChange, polls.getValue(own.account).update)
        assertEquals(PollUpdate.Withdrawn(ADMIN_CHALLENGE), polls.getValue(admin.account).update)
    }

    @Test
    fun anotherAccountsApprovalKeyCannotAnswer() {
        admin.server.addChallenge(ADMIN_CHALLENGE)
        val wrongKey = admin.approvals.answer(ADMIN_CHALLENGE, Answer.APPROVE, signerOf(own.approval))
        assertEquals(AnswerResult.Rejected(401, "unauthorized"), wrongKey)
        assertEquals(ChallengeState.PENDING, admin.server.challenges[ADMIN_CHALLENGE])
    }

    @Test
    fun theFidGoesToEveryAccountsServer() {
        val lost = Approvals(own.account, DeviceApi(own.server.url), { throw KeyLostException(LostKey.DEVICE_KEY) }, { NOW })
        val results = mutableMapOf<Account, String>()
        sendFidToAll("fid-2", accounts, { if (it == own.account) lost else admin.approvals }, Runnable::run) { a, r -> results[a] = r }
        assertEquals("not sent: the device_key is gone", results[own.account])
        assertEquals("fid-2", admin.server.fid)
        sendFidToAll("fid-3", accounts, approvals, Runnable::run) { _, _ -> }
        assertEquals("fid-3", own.server.fid)
        assertEquals("fid-3", admin.server.fid)
    }

    @Test
    fun aHungServerDelaysOnlyItsOwnAccount() {
        HungServer().use { hung ->
            val hungAccount = testAccount(HUNG, "hung.frict.test")
            val stuck = Approvals(hungAccount, DeviceApi(hung.url), signerOf(p256()), { NOW })
            val all = listOf(hungAccount, admin.account)
            val byAccount = { a: Account -> if (a == admin.account) admin.approvals else stuck }
            admin.server.addChallenge(ADMIN_CHALLENGE)
            val polls = LinkedBlockingQueue<Pair<Account, Poll>>()
            val poller = Poller(networkThreads, { all }, byAccount, { null }) { a, p -> polls.put(a to p) }
            val interval = admin.server.pollInterval.toLong()
            try {
                poller.start()
                val first = polls.poll(interval, TimeUnit.SECONDS)
                assertEquals(admin.account, first?.first)
                assertEquals(ADMIN_CHALLENGE, ((first?.second?.update) as PollUpdate.Show).challenge.id)

                val answers = LinkedBlockingQueue<AnswerResult>()
                requestThreads.execute { answers.put(admin.approvals.answer(ADMIN_CHALLENGE, Answer.APPROVE, signerOf(admin.approval))) }
                assertEquals(AnswerResult.Answered(Answer.APPROVE), answers.poll(interval, TimeUnit.SECONDS))
                assertEquals(ChallengeState.APPROVED, admin.server.challenges[ADMIN_CHALLENGE])

                val fids = LinkedBlockingQueue<Account>()
                sendFidToAll("fid-4", all, byAccount, networkThreads) { a, _ -> fids.put(a) }
                assertEquals(admin.account, fids.poll(interval, TimeUnit.SECONDS))
                assertEquals("fid-4", admin.server.fid)

                assertTrue(hung.connections() >= 1)
                assertTrue(polls.none { it.first == hungAccount })
            } finally {
                poller.stop()
            }
        }
    }
}
