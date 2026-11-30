package app.frict.android

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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

private const val WARRANTY = "It is provided as is, without warranty of any kind, and without any promise of support."

@RunWith(AndroidJUnit4::class)
class AboutTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = PrefsAccountStore(context)
    private val recorder = ViewRecorder()

    @Before
    fun noNotificationPrompt() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        unenrolled()
        instrumentation.addMonitor(recorder)
    }

    @After
    fun stopRecording() = instrumentation.removeMonitor(recorder)

    @After
    fun unenrolled() = store.load().forEach { store.remove(it) }

    private fun openAbout(screen: String, then: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(screen)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(context.getString(R.string.about)).performClick()
            compose.waitForIdle()
            then()
        }
    }

    private fun tap(link: Int, url: String) {
        compose.onNodeWithText(context.getString(link)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(url), recorder.started.map { it.dataString })
    }

    private fun inDialog(text: String, substring: Boolean = false) =
        compose.onNode(hasText(text, substring = substring) and hasAnyAncestor(isDialog())).assertIsDisplayed()

    @Test
    fun showsTheLegalNotice() = openAbout(context.getString(R.string.not_enrolled)) {
        inDialog("Frict ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        inDialog("Copyright (C) 2026 Geoffrey Freeman")
        inDialog("licensed under the GNU GPL v3.0", substring = true)
        inDialog(WARRANTY, substring = true)
        inDialog(context.getString(R.string.license_link))
        inDialog(context.getString(R.string.issues_link))
    }

    @Test
    fun licenseLinkOpensTheGplInTheBrowser() = openAbout(context.getString(R.string.not_enrolled)) {
        tap(R.string.license_link, "https://www.gnu.org/licenses/gpl-3.0.html")
    }

    @Test
    fun issuesLinkOpensTheIssuesInTheBrowser() = openAbout(context.getString(R.string.not_enrolled)) {
        tap(R.string.issues_link, "https://github.com/frict-auth/frict-android/issues")
    }

    @Test
    fun fromTheAccountList() {
        store.add(Account("127.0.0.1:9", "DUABCDEFGHIJKLMNOPQRSTUVWXYZ", UnlockMode.FINGERPRINT_OR_SCREEN_LOCK, KeyAliases("device_key.p", "approval_key.p"), "About reader"))
        openAbout("About reader") { tap(R.string.issues_link, "https://github.com/frict-auth/frict-android/issues") }
    }
}
