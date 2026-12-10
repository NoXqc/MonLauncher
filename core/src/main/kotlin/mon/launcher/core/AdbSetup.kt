package mon.launcher.core

/** One step of the ADB setup: what it's for, and the commands to run on a computer connected to the TV. */
data class AdbStep(val title: String, val note: String, val commands: List<String>)

/**
 * Ready-made ADB commands for setting MonLauncher up as the home screen, filled in for one TV: its other
 * accessibility services are kept, and its own stock home apps are the ones turned off.
 */
object AdbSetup {
    const val GOOGLE_TV_HOME = "com.google.android.apps.tv.launcherx"
    /** Turns the Google TV home screen back on by itself if it's left enabled. */
    const val GOOGLE_TV_SETUP = "com.google.android.tungsten.setupwraith"
    const val ANDROID_TV_HOME = "com.google.android.tvlauncher"

    /** Stock home apps that are always worth listing when installed, even if Android doesn't report them. */
    val KNOWN_STOCK_HOMES = listOf(GOOGLE_TV_HOME, GOOGLE_TV_SETUP, ANDROID_TV_HOME)

    /**
     * Answer the Home intent but are never offered for turning off: Android's fallback home screens
     * (Settings shows one while nothing else can) and the setup and provisioning apps, which keep a Home
     * screen for first-time setup. Turning those off can break setup, a factory reset, or work profiles.
     */
    private val SYSTEM_HOMES = setOf(
        "android", "com.android.settings", "com.android.tv.settings", "com.google.android.tv.settings",
        "com.android.provision", "com.android.tv.provision", "com.android.managedprovisioning",
        "com.android.devicelockcontroller", "com.google.android.setupwizard", "com.google.android.tvsetup",
    )

    private fun isSystemHome(pkg: String) =
        pkg in SYSTEM_HOMES || pkg.contains("provision") || pkg.contains("setupwizard")

    /** Android 13 blocks accessibility for sideloaded apps until this app op is allowed. */
    const val RESTRICTED_SETTINGS_SDK = 33

    /**
     * The stock home apps to turn off, in an order that works: the Google TV home before its setup app,
     * which would otherwise turn it back on. [handlers] are the packages that answer the Home intent.
     */
    fun stockHomes(handlers: Collection<String>, ownPackage: String): List<String> {
        val candidates = handlers.filter { it != ownPackage && !isSystemHome(it) }.distinct()
        val known = KNOWN_STOCK_HOMES.filter { it in candidates }
        return known + (candidates - known.toSet()).sorted()
    }

    /**
     * [current] (Settings.Secure enabled_accessibility_services) with [service] added. Other services
     * stay, so turning this on doesn't turn off a screen reader or a button remapper.
     */
    fun servicesWith(current: String?, service: String): String {
        val list = parse(current)
        return (if (list.any { same(it, service) }) list else list + service).joinToString(":")
    }

    /** [current] without [service]. Empty if it was the only one. */
    fun servicesWithout(current: String?, service: String): String =
        parse(current).filterNot { same(it, service) }.joinToString(":")

    /** True if [current] lists [service], in either the short (`pkg/.Class`) or full form. */
    fun hasService(current: String?, service: String): Boolean = parse(current).any { same(it, service) }

    /**
     * The setup, in the order to run it.
     * [service] and [homeActivity] are flattened component names (`pkg/.Class`).
     */
    fun steps(
        packageName: String,
        service: String,
        homeActivity: String,
        currentServices: String?,
        stockHomes: List<String>,
        sdk: Int,
    ): List<AdbStep> = buildList {
        add(
            AdbStep(
                "Open accessibility settings on the TV",
                "Optional. On some TVs you can turn on \"MonLauncher Home button\" here yourself, with no more commands. " +
                    "If it's greyed out or Android says it's restricted, run the next steps instead.",
                listOf("adb shell am start -a android.settings.ACCESSIBILITY_SETTINGS"),
            ),
        )
        if (sdk >= RESTRICTED_SETTINGS_SDK) {
            add(
                AdbStep(
                    "Allow the Home button service",
                    "Android 13 and newer block accessibility services of apps that weren't installed from a store. " +
                        "This lifts that for MonLauncher only.",
                    listOf("adb shell appops set $packageName ACCESS_RESTRICTED_SETTINGS allow"),
                ),
            )
        }
        add(
            AdbStep(
                "Turn on the Home button service",
                "The remote's Home button then opens MonLauncher, even while the TV's own home screen is still on. " +
                    "Accessibility services you already use stay on.",
                listOf(
                    "adb shell settings put secure enabled_accessibility_services ${servicesWith(currentServices, service)}",
                    "adb shell settings put secure accessibility_enabled 1",
                ),
            ),
        )
        add(
            AdbStep(
                "Set MonLauncher as the default home app",
                "Android's own choice of home app, used after a restart and by apps that go back to Home. " +
                    "On Google TV the stock home screen still takes the Home button while it's on, which the service above takes care of.",
                listOf("adb shell cmd package set-home-activity $homeActivity"),
            ),
        )
        if (stockHomes.isNotEmpty()) {
            add(
                AdbStep(
                    "Optional: turn off the stock home screen",
                    "Not needed with the Home button service. Use it if you'd rather not have the service. " +
                        "This doesn't uninstall anything, and Undo turns it back on.",
                    stockHomes.map { "adb shell pm disable-user --user 0 $it" },
                ),
            )
        }
    }

    /** Puts everything [steps] changed back. Run this before uninstalling MonLauncher. */
    fun undo(service: String, currentServices: String?, stockHomes: List<String>): AdbStep {
        val remaining = servicesWithout(currentServices, service)
        val services = if (remaining.isEmpty()) {
            listOf(
                "adb shell settings delete secure enabled_accessibility_services",
                "adb shell settings put secure accessibility_enabled 0",
            )
        } else {
            listOf("adb shell settings put secure enabled_accessibility_services $remaining")
        }
        // Reverse order: the setup app comes back before the home screen it watches.
        return AdbStep(
            "Undo",
            "Turns the Home button service off and the stock home screen back on. Run it before uninstalling MonLauncher, " +
                "so the TV isn't left without a home screen.",
            services + stockHomes.reversed().map { "adb shell pm enable $it" },
        )
    }

    private fun parse(value: String?): List<String> =
        value.orEmpty().split(':').map { it.trim() }.filter { it.contains('/') }

    /** `pkg/.Class` and `pkg/pkg.Class` name the same component. */
    private fun same(a: String, b: String) = expand(a).equals(expand(b), ignoreCase = true)

    private fun expand(component: String): String {
        val pkg = component.substringBefore('/')
        val cls = component.substringAfter('/')
        return "$pkg/" + if (cls.startsWith('.')) pkg + cls else cls
    }
}
