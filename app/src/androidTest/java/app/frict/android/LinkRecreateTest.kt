package app.frict.android

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An opened link fills the enrollment form once: recreating the activity keeps the form, and never reopens it. */
@RunWith(AndroidJUnit4::class)
class LinkRecreateTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = PrefsAccountStore(context)
    private val account = Account(
        "127.0.0.1:9", "DU${"A".repeat(25)}R", UnlockMode.FINGERPRINT_OR_SCREEN_LOCK, KeyAliases("device_key.recreate", "approval_key.recreate"), "Account R",
    )
    private val link = "frict://enroll?host=127.0.0.1:9&code=recreate"

    @Before
    fun enrolled() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        unenrolled()
        KeystoreKeyMaker(hasStrongBox = false).create(account.keys, ByteArray(16), account.unlockMode)
        store.add(account)
    }

    @After
    fun unenrolled() {
        store.load().forEach { store.remove(it) }
        deleteKeys(account.keys)
    }

    private val form = context.getString(R.string.activation_link)
    private val list = context.getString(R.string.accounts)

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    /** Waits for the saved account to load: the list, or the form titled for adding one. */
    private fun loaded() = compose.waitUntil(15_000) { shows(list) || shows(context.getString(R.string.add_account)) && shows(form) }

    @Test
    fun recreatingNeitherDropsNorReopensTheLink() {
        val opened = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(context, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(opened).use { scenario ->
            loaded()
            compose.onNodeWithText(form).assertExists()
            compose.onNodeWithText(link).assertExists()

            scenario.recreate()
            loaded()
            compose.onNodeWithText(form).assertExists()
            compose.onNodeWithText(link).assertExists()

            compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
            compose.onNodeWithText(list).assertExists()

            scenario.recreate()
            loaded()
            compose.onNodeWithText(form).assertDoesNotExist()
            compose.onNodeWithText(list).assertExists()
        }
    }
}
