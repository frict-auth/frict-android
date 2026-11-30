package app.frict.android

import android.Manifest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Three accounts: the list explains unlock modes once, and Remove is behind each row's menu. */
@RunWith(AndroidJUnit4::class)
class AccountListTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = PrefsAccountStore(context)
    private val accounts = (2..4).map {
        Account("127.0.0.1:9", "DU${"A".repeat(25)}$it", UnlockMode.FINGERPRINT_OR_SCREEN_LOCK, KeyAliases("device_key.list$it", "approval_key.list$it"), "Account $it")
    }

    @Before
    fun enrolled() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        unenrolled()
        accounts.forEach {
            KeystoreKeyMaker(hasStrongBox = false).create(it.keys, ByteArray(16), it.unlockMode)
            store.add(it)
        }
    }

    @After
    fun unenrolled() {
        store.load().forEach { store.remove(it) }
        accounts.forEach { deleteKeys(it.keys) }
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test
    fun explanationOnceAndRemoveOnlyInEachRowsMenu() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(accounts.last().name)).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithText(text(R.string.accounts_explanation)).assertCountEquals(1)
            compose.onAllNodesWithText(text(R.string.no_requests)).assertCountEquals(1)
            compose.onAllNodesWithText(text(R.string.remove_account)).assertCountEquals(0)
            compose.onAllNodesWithText(text(R.string.remove_ellipsis)).assertCountEquals(0)
            for (account in accounts) {
                compose.onNodeWithContentDescription(text(R.string.more_for, account.name)).performClick()
                compose.onNodeWithText(text(R.string.remove_ellipsis)).performClick()
                compose.onNodeWithText(text(R.string.remove_account_title, account.name)).assertExists()
                compose.onNodeWithText(text(R.string.cancel)).performClick()
                compose.onNodeWithText(text(R.string.remove_account_title, account.name)).assertDoesNotExist()
            }
        }
        assertEquals(accounts, store.load())
    }
}
