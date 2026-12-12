// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Anki opens the collection exclusively, so there must be one backend per process however the app is entered:
 * launcher, widget, reminder or a .apkg opened from Files.
 */
@RunWith(RobolectricTestRunner::class)
class AppEntryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun theStoreBelongsToTheProcess() {
        assertTrue(context is KarteiApp)
        val app = context as KarteiApp
        assertSame(app.store, app.store)
    }

    @Test fun thereIsOnlyEverOneMainActivity() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
    }

    @Test fun widgetAndReminderBringBackTheRunningApp() {
        val i = AppIntents.openApp(context)
        assertEquals(Intent.ACTION_MAIN, i.action)
        assertTrue(i.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(MainActivity::class.java.name, i.component?.className)
    }

    @Test fun apkgFilesCanBeOpenedWithBergmoench() {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://com.android.externalstorage.documents/document/x"), "application/apkg")
        val found = context.packageManager.queryIntentActivities(view, 0)
        assertTrue(found.any { it.activityInfo.name == MainActivity::class.java.name })
    }

    @Test fun onlyAViewIntentCarriesAPackage() {
        val uri = Uri.parse("content://downloads/1")
        assertEquals(uri, AppIntents.packageToImport(Intent(Intent.ACTION_VIEW, uri)))
        assertNull(AppIntents.packageToImport(Intent(Intent.ACTION_MAIN)))
        assertNull(AppIntents.packageToImport(null))
    }
}
