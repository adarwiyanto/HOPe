package id.my.hopenoodles.launcher

import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.ZonedDateTime

private val Red = Color(0xFFDB090C)
private val Cream = Color(0xFFFFF9F4)
private val Ink = Color(0xFF201819)
private const val ADMIN_SESSION_MS = 120_000L

class HomeActivity : ComponentActivity() {
    private lateinit var policy: DevicePolicy
    private lateinit var credential: AdminCredential
    private var adminUntil by mutableLongStateOf(0L)
    private var page by mutableStateOf(Page.HOME)
    private var protectedRequest by mutableStateOf<AdminDestination?>(null)
    private var alert by mutableStateOf<String?>(null)
    private var refresh by mutableIntStateOf(0)
    private var autoStartRequested = false
    private val handler = Handler(Looper.getMainLooper())
    private var androidSettingsAllowed = false
    private val revokeAndroidSettings = Runnable { closeAndroidSettingsAccess() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        policy = DevicePolicy(this)
        credential = AdminCredential(this)
        autoStartRequested = intent.action == BOOT_HOME
        if (policy.isOwner) attempt { policy.apply() }
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Red, surface = Cream, onSurface = Ink)) {
                Launcher()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        autoStartRequested = intent.action == BOOT_HOME
        window.decorView.post(::activateKiosk)
    }

    override fun onPostResume() {
        super.onPostResume()
        closeAndroidSettingsAccess()
        refresh++
        window.decorView.post(::activateKiosk)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::policy.isInitialized) activateKiosk()
    }

    private fun activateKiosk() {
        if (!hasWindowFocus() || isFinishing) return
        attempt {
            policy.enter(this)
            val openPos = autoStartRequested
            autoStartRequested = false
            if (openPos && policy.isOwner && credential.configured && policy.autoStart && policy.kiosk) {
                policy.launch(this, POS_PACKAGE)
            }
        }
    }

    override fun onPause() {
        lockAdmin()
        protectedRequest = null
        super.onPause()
    }

    override fun onDestroy() {
        closeAndroidSettingsAccess()
        super.onDestroy()
    }

    private fun closeAndroidSettingsAccess() {
        handler.removeCallbacks(revokeAndroidSettings)
        if (androidSettingsAllowed) {
            attempt {
                policy.apply()
                androidSettingsAllowed = false
            }
        }
    }

    private fun lockAdmin() {
        adminUntil = 0
        page = Page.HOME
    }

    private fun authorize(destination: AdminDestination) {
        if (!policy.isOwner) {
            alert = "Provisioning Device Owner diperlukan sebelum konfigurasi administrator."
        } else if (adminUntil > SystemClock.elapsedRealtime()) {
            openAuthorized(destination)
        } else {
            protectedRequest = destination
        }
    }

    private fun openAuthorized(destination: AdminDestination) = adminAction {
        when (destination) {
            AdminDestination.LauncherSettings -> page = Page.SETTINGS
            AdminDestination.AndroidSettings -> {
                androidSettingsAllowed = policy.openAndroidSettings(this)
                if (androidSettingsAllowed) handler.postDelayed(revokeAndroidSettings, ADMIN_SESSION_MS)
                lockAdmin()
            }
            is AdminDestination.OtherApp -> policy.launch(this, destination.packageName, adminAuthorized = true)
        }
    }

    private fun adminAction(action: () -> Unit) {
        if (adminUntil <= SystemClock.elapsedRealtime()) {
            lockAdmin()
            return
        }
        attempt(action)
    }

    private fun attempt(action: () -> Unit) {
        try {
            action()
        } catch (error: RuntimeException) {
            alert = error.message ?: "Operasi gagal."
        }
    }

    @Composable
    private fun Launcher() {
        LaunchedEffect(adminUntil) {
            if (adminUntil > 0) {
                delay((adminUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                lockAdmin()
            }
        }
        var now by remember { mutableStateOf(nowWib()) }
        LaunchedEffect(Unit) {
            while (true) {
                now = nowWib()
                delay(15_000)
            }
        }
        BackHandler { lockAdmin() }
        val installed = remember(refresh) { policy.installedApps() }
        val enabled = remember(refresh) { policy.shortcuts }
        val operational = enabled.mapNotNull { pkg -> installed.firstOrNull { it.activityInfo.packageName == pkg } }
        Surface(modifier = Modifier.fillMaxSize(), color = Cream) {
            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                if (page == Page.HOME) {
                    val notice = when {
                        !policy.isOwner -> "Tablet belum diprovision sebagai Device Owner."
                        !policy.kiosk -> "Kiosk Mode nonaktif"
                        !credential.configured -> "PIN admin belum diatur"
                        else -> null
                    }
                    LauncherDashboard(
                        now = now,
                        apps = operational,
                        notice = notice,
                        openPos = { attempt { policy.launch(this@HomeActivity, POS_PACKAGE) } },
                        openApp = { app -> attempt { policy.launch(this@HomeActivity, app.activityInfo.packageName) } },
                        otherApps = { page = Page.APPS },
                        settings = { authorize(AdminDestination.LauncherSettings) },
                    )
                } else {
                    LauncherBanner(now, 108.dp)
                    if (page == Page.APPS) AppDrawer(installed, enabled)
                    else AdminSettings(installed, enabled)
                }
            }
        }
        protectedRequest?.let { destination ->
            val mode = when {
                !credential.configured -> PinDialogMode.ENROLL
                credential.needsPinMigration -> PinDialogMode.MIGRATE
                else -> PinDialogMode.UNLOCK
            }
            AdminPinDialog(mode, close = { protectedRequest = null }) { current, next ->
                withContext(Dispatchers.Default) {
                    when (mode) {
                        PinDialogMode.ENROLL -> credential.enrollPin(next)
                        PinDialogMode.MIGRATE -> credential.replaceWithPin(current, next)
                        PinDialogMode.UNLOCK -> check(credential.verify(current)) { "PIN administrator salah." }
                        PinDialogMode.CHANGE -> error("Gunakan menu Ubah PIN.")
                    }
                }
                if (protectedRequest == destination) {
                    adminUntil = SystemClock.elapsedRealtime() + ADMIN_SESSION_MS
                    protectedRequest = null
                    openAuthorized(destination)
                }
            }
        }
        alert?.let { message ->
            AlertDialog(onDismissRequest = { alert = null }, text = { Text(message) },
                confirmButton = { TextButton(onClick = { alert = null }) { Text("Tutup") } })
        }
    }

    @Composable
    private fun AppTile(app: ResolveInfo, open: () -> Unit) {
        val icon = remember(app) { app.loadIcon(packageManager).toBitmap(80, 80, Bitmap.Config.ARGB_8888).asImageBitmap() }
        DrawerTile(app.loadLabel(packageManager).toString(), open) {
            Image(icon, null, Modifier.size(54.dp))
        }
    }

    @Composable
    private fun DrawerTile(label: String, open: () -> Unit, icon: @Composable () -> Unit) {
        ElevatedCard(onClick = open, colors = CardDefaults.elevatedCardColors(containerColor = Color.White)) {
            Column(Modifier.fillMaxWidth().heightIn(min = 108.dp).padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                icon()
                Text(label, fontWeight = FontWeight.SemiBold, maxLines = 2)
            }
        }
    }

    @Composable
    private fun AppDrawer(apps: List<ResolveInfo>, enabled: List<String>) {
        val accessibleApps = if (policy.kiosk) apps.filter { it.activityInfo.packageName in enabled } else apps
        Column(Modifier.fillMaxSize().padding(18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Daftar Aplikasi", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = ::lockAdmin) { Text("Kembali") }
            }
            LazyVerticalGrid(GridCells.Adaptive(142.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                item(key = "android-settings") {
                    DrawerTile("Pengaturan Android", { authorize(AdminDestination.AndroidSettings) }) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(54.dp))
                    }
                }
                item(key = "launcher-settings") {
                    DrawerTile("Pengaturan Launcher", { authorize(AdminDestination.LauncherSettings) }) {
                        Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(54.dp))
                    }
                }
                items(accessibleApps, key = { it.activityInfo.packageName }) { app ->
                    val pkg = app.activityInfo.packageName
                    AppTile(app) {
                        if (pkg in enabled) attempt { policy.launch(this@HomeActivity, pkg) }
                        else authorize(AdminDestination.OtherApp(pkg))
                    }
                }
            }
        }
    }

    @Composable
    private fun AdminSettings(apps: List<ResolveInfo>, enabled: List<String>) {
        var changePin by remember { mutableStateOf(false) }
        var confirmExit by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AdminHeader("Pengaturan Launcher")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Buka HOPe POS setelah restart")
                Switch(policy.autoStart, { value -> adminAction { policy.setAutoStart(value); refresh++ } })
                Spacer(Modifier.width(12.dp))
                Text("Kiosk Mode")
                Switch(policy.kiosk, { value ->
                    if (value) adminAction { policy.setKiosk(true); policy.enter(this@HomeActivity); refresh++ }
                    else confirmExit = true
                })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { adminAction { changePin = true } }) { Text("Ubah PIN") }
                OutlinedButton(onClick = { authorize(AdminDestination.AndroidSettings) }) { Text("Pengaturan Android") }
                if (policy.kiosk) OutlinedButton(onClick = { confirmExit = true }) { Text("Keluar dari Mode Terbatas") }
            }
            Text("Urutan shortcut", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            enabled.forEachIndexed { index, pkg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = apps.firstOrNull { it.activityInfo.packageName == pkg }?.loadLabel(packageManager)
                    Text(label?.toString() ?: "$pkg (tidak tersedia)", Modifier.weight(1f))
                    TextButton(enabled = index > 0, onClick = { move(enabled, index, index - 1) }) { Text("Naik") }
                    TextButton(enabled = index < enabled.lastIndex, onClick = { move(enabled, index, index + 1) }) { Text("Turun") }
                    TextButton(onClick = { updateShortcuts(enabled - pkg) }) { Text("Hapus") }
                }
            }
            Text("Tambah shortcut", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            apps.filter { it.activityInfo.packageName !in enabled }.forEach { app ->
                TextButton(onClick = { updateShortcuts(enabled + app.activityInfo.packageName) }) {
                    Text("Tambah ${app.loadLabel(packageManager)}")
                }
            }
        }
        if (changePin) {
            AdminPinDialog(PinDialogMode.CHANGE, close = { changePin = false }) { current, replacement ->
                check(adminUntil > SystemClock.elapsedRealtime()) { "Sesi admin berakhir." }
                withContext(Dispatchers.Default) { credential.replaceWithPin(current, replacement) }
                changePin = false
                lockAdmin()
            }
        }
        if (confirmExit) {
            AlertDialog(
                onDismissRequest = { confirmExit = false },
                title = { Text("Keluar dari Mode Terbatas") },
                text = { Text("Kiosk Mode akan tetap nonaktif sampai diaktifkan kembali oleh administrator.") },
                confirmButton = { TextButton(onClick = {
                    confirmExit = false
                    adminAction { policy.setKiosk(false); refresh++ }
                }) { Text("Keluar") } },
                dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Batal") } }
            )
        }
    }

    @Composable
    private fun AdminHeader(title: String) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = ::lockAdmin) { Text("Kunci Sesi Admin") }
        }
    }

    private fun move(apps: List<String>, from: Int, to: Int) {
        updateShortcuts(apps.toMutableList().apply { add(to, removeAt(from)) })
    }

    private fun updateShortcuts(packages: List<String>) = adminAction { policy.setShortcuts(packages); refresh++ }

    @Composable
    private fun AdminPinDialog(mode: PinDialogMode, close: () -> Unit,
                               submit: suspend (CharArray, CharArray) -> Unit) {
        var current by remember { mutableStateOf("") }
        var next by remember { mutableStateOf("") }
        var repeat by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val needsCurrent = mode != PinDialogMode.ENROLL
        val needsNewPin = mode != PinDialogMode.UNLOCK
        val currentValid = !needsCurrent || if (mode == PinDialogMode.MIGRATE) current.isNotEmpty() else isAdminPin(current)
        val title = when (mode) {
            PinDialogMode.ENROLL -> "Buat PIN Administrator"
            PinDialogMode.MIGRATE -> "Ganti Password Lama dengan PIN"
            PinDialogMode.UNLOCK -> "PIN Administrator"
            PinDialogMode.CHANGE -> "Ubah PIN Administrator"
        }
        AlertDialog(
            onDismissRequest = { if (!busy) close() },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (needsCurrent) {
                        val legacy = mode == PinDialogMode.MIGRATE
                        SecretField(current, { current = it }, if (legacy) "Password admin lama" else "PIN saat ini", pin = !legacy)
                    }
                    if (needsNewPin) {
                        SecretField(next, { next = it }, "PIN baru (6 angka)")
                        SecretField(repeat, { repeat = it }, "Ulangi PIN baru")
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && currentValid, onClick = {
                    if (needsNewPin && (next != repeat || !isAdminPin(next))) {
                        error = "Masukkan PIN 6 angka yang sama pada kedua kolom."
                    } else {
                        val input = current.toCharArray()
                        val replacement = next.toCharArray()
                        busy = true
                        scope.launch {
                            try {
                                submit(input, replacement)
                            } catch (failure: Exception) {
                                if (failure is kotlinx.coroutines.CancellationException) throw failure
                                error = failure.message ?: "Autentikasi gagal."
                            } finally {
                                input.fill('\u0000')
                                replacement.fill('\u0000')
                                current = ""
                                next = ""
                                repeat = ""
                                busy = false
                            }
                        }
                    }
                }) { Text(if (busy) "Memeriksa…" else "Lanjutkan") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Batal") } }
        )
    }

    @Composable
    private fun SecretField(value: String, onChange: (String) -> Unit, label: String, pin: Boolean = true) {
        OutlinedTextField(value, {
            val accepted = if (pin) it.length <= ADMIN_PIN_LENGTH && it.all { digit -> digit in '0'..'9' } else it.length <= 128
            if (accepted) onChange(it)
        }, label = { Text(label) },
            visualTransformation = PasswordVisualTransformation(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password))
    }

    private enum class Page { HOME, APPS, SETTINGS }
    private enum class PinDialogMode { ENROLL, MIGRATE, UNLOCK, CHANGE }
    private sealed interface AdminDestination {
        data object LauncherSettings : AdminDestination
        data object AndroidSettings : AdminDestination
        data class OtherApp(val packageName: String) : AdminDestination
    }

    companion object {
        internal const val BOOT_HOME = "id.my.hopenoodles.launcher.BOOT_HOME"
        private fun nowWib() = ZonedDateTime.now(ZoneId.of("Asia/Jakarta"))
    }
}
