package app.frict.android

import org.junit.Assert.assertEquals
import org.junit.Test

class AboutUrlsTest {
    @Test
    fun licenseIsTheGplV3Text() = assertEquals("https://www.gnu.org/licenses/gpl-3.0.html", LICENSE_URL)

    @Test
    fun issuesAreThisRepositorysIssues() = assertEquals("https://github.com/frict-auth/frict-android/issues", ISSUES_URL)
}
