package app.frict.android

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppVersionLineTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = PrefsAccountStore(context)

    @Before
    fun noNotificationPrompt() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        unenrolled()
    }

    @After
    fun unenrolled() = store.load().forEach { store.remove(it) }

    private fun showsTheVersion(screen: String) {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(screen)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Frict ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})").assertIsDisplayed()
        }
    }

    @Test
    fun onTheEnrollmentScreen() = showsTheVersion(context.getString(R.string.not_enrolled))

    @Test
    fun onTheAccountList() {
        store.add(Account("127.0.0.1:9", "DUABCDEFGHIJKLMNOPQRSTUVWXYZ", UnlockMode.FINGERPRINT_OR_SCREEN_LOCK, KeyAliases("device_key.p", "approval_key.p"), "Version reader"))
        showsTheVersion("Version reader")
    }
}
