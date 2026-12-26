package app.nexsend.ui.theme

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The icon the app shows on the home screen: the original, or the N folded from paper.
 *
 * Each icon is an entry of its own in the manifest and exactly one of them is switched on. The
 * switch is made when the app leaves the screen, because Android may close an app whose entry
 * changes while it is open.
 */
object AppIcon {
    private const val PREFS_NAME = "nexsend_soft_prefs"
    private const val KEY_FOLDED = "folded_icon"

    /** The entry that has always been there, so icons placed on a home screen earlier stay. */
    private const val ORIGINAL = "app.nexsend.ui.MainActivity"
    private const val FOLDED = "app.nexsend.ui.FoldedIcon"

    var folded: Boolean by mutableStateOf(false)
        private set

    fun load(context: Context) {
        folded = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_FOLDED, false)
    }

    fun setFolded(context: Context, enabled: Boolean) {
        folded = enabled
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_FOLDED, enabled).apply()
    }

    /** Switches the entries to the chosen icon if they show the other one. */
    fun apply(context: Context) {
        runCatching {
            val packages = context.packageManager
            val on = ComponentName(context.packageName, if (folded) FOLDED else ORIGINAL)
            val off = ComponentName(context.packageName, if (folded) ORIGINAL else FOLDED)
            val shownNow = packages.getComponentEnabledSetting(ComponentName(context.packageName, FOLDED)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            if (shownNow == folded) return
            // The new one first, so there is always an icon.
            packages.setComponentEnabledSetting(
                on,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            packages.setComponentEnabledSetting(
                off,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
