package app.frict.android

import android.Manifest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A saved pending removal is no account: not listed, loaded or counted toward the cap. */
@RunWith(AndroidJUnit4::class)
class PendingRemovalStoreTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = PrefsAccountStore(context)
    private val accounts = (0 until MAX_ACCOUNTS).map {
        Account("127.0.0.1:9", "DU${"A".repeat(25)}${'A' + it}", UnlockMode.FINGERPRINT_OR_SCREEN_LOCK, KeyAliases("device_key.pr$it", "approval_key.pr$it"), "Pending $it")
    }
    private val removed = accounts[3]

    @Before
    fun saved() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        cleared()
        accounts.forEach { store.add(it) }
        assertEquals(true, store.markRemovalPending(removed))
    }

    @After
    fun cleared() {
        store.load().forEach { store.remove(it) }
        store.pendingRemovals().forEach { store.forget(it) }
    }

    @Test
    fun aPendingRemovalIsSavedApartFromTheAccounts() {
        assertEquals(accounts - removed, PrefsAccountStore(context).load())
        assertEquals(listOf(PendingRemoval(removed.host, removed.userId, removed.keys.device)), PrefsAccountStore(context).pendingRemovals())
        val enroller = Enroller({ _, _, _ -> error("no keys in this test") }, {}, store, { error("no server") }, { NO_FID }, { 0 })
        val link = "frict://enroll?code=c&host=new.frict.test&user_id=DU${"B".repeat(26)}"
        assertEquals(EnrollResult.KeysUnavailable("no keys in this test"), enroller.enroll(link, UnlockMode.FINGERPRINT_ONLY))
        assertEquals(true, store.forget(store.pendingRemovals().single()))
        assertEquals(emptyList<PendingRemoval>(), store.pendingRemovals())
        assertEquals(accounts - removed, store.load())
    }

    @Test
    fun aPendingRemovalIsNotListed() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(accounts.last().name)).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithText(removed.name).assertCountEquals(0)
            compose.onAllNodesWithText(accounts[2].name).assertCountEquals(1)
        }
    }
}
