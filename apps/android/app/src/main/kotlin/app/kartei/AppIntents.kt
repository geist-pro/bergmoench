// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import android.content.Context
import android.content.Intent
import android.net.Uri

/** How the app is entered from outside: the widget, the reminder, and a .apkg opened from Files. */
object AppIntents {
    /**
     * The widget and the reminder bring back the running app the way the launcher does, instead of stacking a
     * second MainActivity on top (MainActivity is singleTask as well). A second activity used to open a second
     * backend on the same collection, which Anki refuses: "The collection could not be opened".
     */
    fun openApp(context: Context): Intent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .setClass(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    /** The deck package a VIEW intent asks to open, or null for any other way in. */
    fun packageToImport(intent: Intent?): Uri? = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data
}
