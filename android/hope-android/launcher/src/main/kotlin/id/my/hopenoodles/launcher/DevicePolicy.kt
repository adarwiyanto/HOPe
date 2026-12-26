package id.my.hopenoodles.launcher

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.UserManager
import android.provider.Settings
import org.json.JSONArray

internal const val POS_PACKAGE = "id.my.hopenoodles.hopepos"

class HopeAdminReceiver : DeviceAdminReceiver()

class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val policy = DevicePolicy(context)
        if (policy.isOwner) {
            policy.apply()
            if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
                context.startActivity(
                    Intent(context, HomeActivity::class.java)
                        .setAction(HomeActivity.BOOT_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}

internal class DevicePolicy(private val context: Context) {
    private val prefs = context.getSharedPreferences("device_policy", Context.MODE_PRIVATE)
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val tasks = context.getSystemService(ActivityManager::class.java)
    private val admin = ComponentName(context, HopeAdminReceiver::class.java)
    private val home = ComponentName(context, HomeActivity::class.java)
    private val pm = context.packageManager
    private val restrictions = listOf(
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY
    )

    val isOwner: Boolean get() = dpm.isDeviceOwnerApp(context.packageName)
    val kiosk: Boolean get() = prefs.getBoolean("kiosk", true)
    val autoStart: Boolean get() = prefs.getBoolean("auto_start", false)
    val shortcuts: List<String>
        get() {
            val stored = JSONArray(prefs.getString("shortcuts", "[]"))
            return List(stored.length(), stored::getString)
        }

    fun installedApps(): List<ResolveInfo> {
        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launchers = pm.queryIntentActivities(homeIntent, 0).map { it.activityInfo.packageName }
        val settings = settingsIntent()?.component?.packageName
        return pm.queryIntentActivities(launchIntent, 0)
            .filter { app ->
                val pkg = app.activityInfo.packageName
                pkg != context.packageName && pkg != POS_PACKAGE &&
                    pkg != settings && pkg != "com.android.settings" && pkg !in launchers
            }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
    }

    fun setKiosk(enabled: Boolean) {
        check(isOwner)
        val previous = kiosk
        check(prefs.edit().putBoolean("kiosk", enabled).commit())
        try {
            apply()
        } catch (error: RuntimeException) {
            prefs.edit().putBoolean("kiosk", previous).commit()
            apply()
            throw error
        }
    }

    fun setAutoStart(enabled: Boolean) {
        check(prefs.edit().putBoolean("auto_start", enabled).commit())
    }

    fun setShortcuts(packages: List<String>) {
        val previous = shortcuts
        val available = installedApps().map { it.activityInfo.packageName }.toSet()
        check(packages.distinct().all { it in available || it in previous })
        check(prefs.edit().putString("shortcuts", JSONArray(packages.distinct()).toString()).commit())
        try {
            apply()
        } catch (error: RuntimeException) {
            prefs.edit().putString("shortcuts", JSONArray(previous).toString()).commit()
            apply()
            throw error
        }
    }

    fun apply() {
        check(isOwner)
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        dpm.addPersistentPreferredActivity(admin, filter, home)
        val allowed = if (kiosk) {
            val installed = installedApps().map { it.activityInfo.packageName }.toSet()
            (listOf(context.packageName, POS_PACKAGE) + shortcuts.filter { it in installed }).toSet()
        } else {
            emptySet()
        }
        if (dpm.getLockTaskPackages(admin).toSet() != allowed) {
            dpm.setLockTaskPackages(admin, allowed.toTypedArray())
        }
        val features = DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
            DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
            DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK
        if (kiosk && dpm.getLockTaskFeatures(admin) != features) {
            dpm.setLockTaskFeatures(admin, features)
        }
        for (restriction in restrictions) {
            if (kiosk) dpm.addUserRestriction(admin, restriction)
            else dpm.clearUserRestriction(admin, restriction)
        }
        dpm.setStatusBarDisabled(admin, kiosk)
    }

    fun enter(activity: Activity) {
        if (isOwner && kiosk && dpm.isLockTaskPermitted(context.packageName) &&
            tasks.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE
        ) {
            activity.startLockTask()
        }
    }

    fun launch(activity: Activity, pkg: String, adminAuthorized: Boolean = false) {
        check(isOwner)
        check(pkg == POS_PACKAGE || pkg in shortcuts || (adminAuthorized && !kiosk))
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: error("Aplikasi belum terpasang atau tidak dapat dibuka.")
        if (kiosk) {
            check(dpm.isLockTaskPermitted(pkg)) { "Aplikasi belum diizinkan oleh kebijakan kiosk." }
            activity.startActivity(intent, ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle())
        } else {
            activity.startActivity(intent)
        }
    }

    /** Returns true when the caller needs to revoke a temporary Settings allowlist entry. */
    fun openAndroidSettings(activity: Activity): Boolean {
        check(isOwner)
        val intent = checkNotNull(settingsIntent()) { "Pengaturan Android tidak tersedia di perangkat ini." }
        if (!kiosk) {
            activity.startActivity(intent)
            return false
        }

        val settingsPackage = checkNotNull(intent.component).packageName
        val normalPackages = dpm.getLockTaskPackages(admin)
        try {
            dpm.setLockTaskPackages(admin, (normalPackages.toSet() + settingsPackage).toTypedArray())
            val options = ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle()
            activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
        } catch (error: RuntimeException) {
            dpm.setLockTaskPackages(admin, normalPackages)
            throw error
        }
        return true
    }

    private fun settingsIntent(): Intent? {
        val intent = Intent(Settings.ACTION_SETTINGS)
        val component = pm.resolveActivity(intent, PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo
            ?.takeUnless { it.packageName == "android" } ?: return null
        return intent.setClassName(component.packageName, component.name)
    }
}
