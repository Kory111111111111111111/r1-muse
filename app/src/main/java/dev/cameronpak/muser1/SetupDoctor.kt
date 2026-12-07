package dev.cameronpak.muser1

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/**
 * Local addition: detects the setup states that break the app on community Android installs
 * (another launcher owning home, leftover rabbitOS packages, a missing side-button key map,
 * no internet). The verdicts are pure and unit-tested; the Android probes live in [SetupDoctor].
 */
object SetupDoctorLogic {
    /** `verdict` is tri-state: true/false, or null while a check has not run yet. */
    data class Finding(val id: String, val verdict: Boolean?, val title: String, val detail: String, val action: String = "")

    const val HOME = "home"; const val RABBIT = "rabbit"; const val KEYMAP = "keymap"; const val NETWORK = "network"
    const val ACTION_FIX_HOME = "fix_home"; const val ACTION_TEST_KEYMAP = "test_keymap"; const val ACTION_KEYMAP_HELP = "keymap_help"
    const val ACTION_OPEN_NETWORK = "open_network"

    fun home(isHolder: Boolean, otherLaunchers: Int) = Finding(HOME, isHolder, "Home screen", when {
        isHolder && otherLaunchers > 0 -> "Muse r1 owns the home screen. $otherLaunchers other launcher(s) are installed; they only matter if you switch away from this app."
        isHolder -> "Muse r1 owns the home screen."
        else -> "Another app owns the home screen. While that lasts, other launchers can take over the screen and interrupt pairing and wake-ups."
    }, if (isHolder) "" else ACTION_FIX_HOME)

    fun rabbit(installed: List<String>) = Finding(RABBIT, installed.isEmpty(), "Old rabbitOS apps", when {
        installed.isEmpty() -> "No stock rabbitOS apps found."
        else -> "Found: ${installed.joinToString(", ")}. They can grab the screen and fight this app for the home slot. From a computer with USB:\n" +
            installed.joinToString(" ") { "adb shell pm disable-user --user 0 $it" }
    })

    fun keymap(tested: Boolean, keySeen: Boolean) = Finding(KEYMAP, if (!tested) null else keySeen, "Side button", when {
        !tested -> "Not tested yet. Press Test, then hold the side button for two seconds."
        keySeen -> "Button presses reach Muse r1, so hold-to-talk can work."
        else -> "No press reached the app. The key map that turns the side button from a power key into a talk key is missing (holding it likely turned the screen off). See docs/setup.md, step 4: it needs Rooted debugging and one reboot."
    }, when {
        !tested -> ACTION_TEST_KEYMAP
        keySeen -> ""
        else -> ACTION_KEYMAP_HELP
    })

    fun network(online: Boolean) = Finding(NETWORK, online, "Internet", when {
        online -> "The device is online."
        else -> "No internet connection. Muse needs it for everything except the local clock and alarms."
    }, if (online) "" else ACTION_OPEN_NETWORK)
}

/** Android probes behind the verdicts. Package visibility for the listed apps is granted in the manifest. */
internal object SetupDoctor {
    /** The stock rabbitOS suite seen on a community install fighting this app for the home slot (Dec 2026). */
    val rabbitPackages = listOf(
        "tech.rabbit.r1launcher.r1", "tech.rabbit.r1systemupdater", "tech.rabbit.customapps",
        "tech.rabbit.arcade", "tech.rabbit.r1browser", "tech.rabbit.dextest", "tech.rabbit.dextest2")

    fun installedRabbit(context: Context): List<String> = rabbitPackages.filter { pkg ->
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    fun isHomeHolder(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
        else context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
        )?.activityInfo?.packageName == context.packageName

    fun otherLaunchers(context: Context): Int = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
    ).mapNotNull { it.activityInfo?.applicationInfo?.packageName }.distinct().count { it != context.packageName }

    fun online(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java)?.let { cm ->
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } == true
}
