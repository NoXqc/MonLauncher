package mon.launcher

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import mon.launcher.core.AdbSetup

/**
 * Opens MonLauncher when the remote's Home button is pressed.
 *
 * Google TV's stock home screen takes the Home button while it's enabled, even when another launcher is
 * the default. An accessibility service sees keys before that happens. This one only asks for key events,
 * and only acts on Home: it reads no screen content and every other button goes on as usual.
 *
 * Turned on in the TV's accessibility settings, or with the ADB commands from Settings > Home button.
 */
class HomeButtonService : AccessibilityService() {
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        // Both the press and the release are kept from the system, so the stock home screen never sees
        // either. Opens on release, like Android's own Home.
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) openLauncher()
        return true
    }

    private fun openLauncher() {
        // The same intent Android sends for Home, so MainActivity treats it as a Home press.
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .setClass(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }.onFailure { logProblem("Home button: couldn't open MonLauncher", it) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    companion object {
        /** `mon.launcher/.HomeButtonService`, as the ADB commands and Settings.Secure write it. */
        fun flattened(context: Context): String =
            ComponentName(context, HomeButtonService::class.java).flattenToShortString()

        fun isEnabled(context: Context): Boolean = AdbSetup.hasService(
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            flattened(context),
        )

        /**
         * Home apps besides MonLauncher: the ones that answer Home now, and ones the user turned off with
         * `pm disable-user` (so Undo turns them back on), plus the known stock homes if installed.
         * Not components that are off for other reasons, like a setup wizard's Home screen after setup.
         */
        fun otherHomes(context: Context): List<String> {
            val pm = context.packageManager
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            fun query(flags: Int) = runCatching { pm.queryIntentActivities(home, flags).map { it.activityInfo.packageName } }
                .getOrDefault(emptyList())
            val turnedOffByUser = query(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_ALL).filter { pkg ->
                runCatching { pm.getApplicationEnabledSetting(pkg) }.getOrNull() ==
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
            }
            val handlers = query(PackageManager.MATCH_ALL) + turnedOffByUser
            val known = AdbSetup.KNOWN_STOCK_HOMES.filter { pkg ->
                runCatching { pm.getPackageInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS) }.isSuccess
            }
            return AdbSetup.stockHomes(handlers + known, context.packageName)
        }
    }
}
