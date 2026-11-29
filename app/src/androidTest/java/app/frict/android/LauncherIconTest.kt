package app.frict.android

import android.content.ComponentName
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherIconTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theLauncherShowsTheFrictAdaptiveIcon() {
        val launcherActivity = ComponentName(context, MainActivity::class.java)
        val iconRes = context.packageManager.getActivityInfo(launcherActivity, 0).iconResource
        assertEquals(context.resources.getResourceName(R.mipmap.ic_launcher), context.resources.getResourceName(iconRes))

        val icon = context.getDrawable(iconRes)
        assertTrue("not an adaptive icon: $icon", icon is AdaptiveIconDrawable)
        icon as AdaptiveIconDrawable
        assertEquals(0xFFF2A541.toInt(), (icon.background as ColorDrawable).color)
        assertNotNull("no monochrome layer for themed icons", icon.monochrome)
    }
}
