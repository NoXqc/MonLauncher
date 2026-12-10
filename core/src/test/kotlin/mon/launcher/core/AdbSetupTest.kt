package mon.launcher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdbSetupTest {
    private val service = "mon.launcher/.HomeButtonService"
    private val talkBack = "com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService"

    @Test
    fun `adding the service keeps the TV's other services`() {
        assertEquals(service, AdbSetup.servicesWith(null, service))
        assertEquals(service, AdbSetup.servicesWith("", service))
        assertEquals("$talkBack:$service", AdbSetup.servicesWith(talkBack, service))
    }

    @Test
    fun `adding the service twice doesn't list it twice, in either form`() {
        assertEquals(service, AdbSetup.servicesWith(service, service))
        val full = "mon.launcher/mon.launcher.HomeButtonService"
        assertEquals("$talkBack:$full", AdbSetup.servicesWith("$talkBack:$full", service))
        assertTrue(AdbSetup.hasService("$talkBack:$full", service))
        assertFalse(AdbSetup.hasService(talkBack, service))
    }

    @Test
    fun `removing the service leaves the others`() {
        assertEquals(talkBack, AdbSetup.servicesWithout("$talkBack:mon.launcher/mon.launcher.HomeButtonService", service))
        assertEquals("", AdbSetup.servicesWithout(service, service))
        assertEquals("", AdbSetup.servicesWithout(null, service))
    }

    @Test
    fun `stock homes skip MonLauncher and Android's fallback, Google TV's home before its setup app`() {
        val homes = AdbSetup.stockHomes(
            listOf("com.android.tv.settings", AdbSetup.GOOGLE_TV_SETUP, "mon.launcher", "com.vendor.home", AdbSetup.GOOGLE_TV_HOME),
            ownPackage = "mon.launcher",
        )
        assertEquals(listOf(AdbSetup.GOOGLE_TV_HOME, AdbSetup.GOOGLE_TV_SETUP, "com.vendor.home"), homes)
    }

    @Test
    fun `setup and provisioning apps are never offered for turning off`() {
        // What an Android TV emulator answers the Home intent with when disabled components are included.
        val homes = AdbSetup.stockHomes(
            listOf(
                AdbSetup.ANDROID_TV_HOME, "com.android.devicelockcontroller", "com.android.managedprovisioning",
                "com.android.tv.provision", "com.google.android.setupwizard", "com.vendor.provisioning",
            ),
            ownPackage = "mon.launcher",
        )
        assertEquals(listOf(AdbSetup.ANDROID_TV_HOME), homes)
    }

    @Test
    fun `the restricted settings step only shows from Android 13`() {
        fun titles(sdk: Int) = AdbSetup.steps("mon.launcher", service, "mon.launcher/.MainActivity", null, emptyList(), sdk).map { it.title }
        assertTrue(titles(33).contains("Allow the Home button service"))
        assertFalse(titles(31).contains("Allow the Home button service"))
        assertFalse(titles(33).any { it.startsWith("Optional: turn off") })
    }

    @Test
    fun `the setup turns the service on and lists this TV's stock homes`() {
        val steps = AdbSetup.steps("mon.launcher", service, "mon.launcher/.MainActivity", talkBack, listOf(AdbSetup.GOOGLE_TV_HOME, AdbSetup.GOOGLE_TV_SETUP), 34)
        val commands = steps.flatMap { it.commands }
        assertTrue("adb shell settings put secure enabled_accessibility_services $talkBack:$service" in commands)
        assertTrue("adb shell cmd package set-home-activity mon.launcher/.MainActivity" in commands)
        val disables = commands.filter { it.startsWith("adb shell pm disable-user") }
        assertEquals(
            listOf("adb shell pm disable-user --user 0 ${AdbSetup.GOOGLE_TV_HOME}", "adb shell pm disable-user --user 0 ${AdbSetup.GOOGLE_TV_SETUP}"),
            disables,
        )
    }

    @Test
    fun `undo turns things back on in reverse order and keeps other services`() {
        val stock = listOf(AdbSetup.GOOGLE_TV_HOME, AdbSetup.GOOGLE_TV_SETUP)
        val undo = AdbSetup.undo(service, "$talkBack:$service", stock).commands
        assertEquals(
            listOf(
                "adb shell settings put secure enabled_accessibility_services $talkBack",
                "adb shell pm enable ${AdbSetup.GOOGLE_TV_SETUP}",
                "adb shell pm enable ${AdbSetup.GOOGLE_TV_HOME}",
            ),
            undo,
        )
        val alone = AdbSetup.undo(service, service, emptyList()).commands
        assertEquals(
            listOf("adb shell settings delete secure enabled_accessibility_services", "adb shell settings put secure accessibility_enabled 0"),
            alone,
        )
    }
}
