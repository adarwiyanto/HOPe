package id.my.hopenoodles.hopepos

import android.Manifest
import android.annotation.SuppressLint
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.my.hopenoodles.hopepos.data.model.ReceiptPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private val Red = Color(0xFFC52213)
private val Navy = Color(0xFF102745)
private val Yellow = Color(0xFFFFCF29)
private val Cream = Color(0xFFFFF8EE)
private val Ink = Color(0xFF10162A)

class PosActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val repository = PosRepository(PosDatabase.open(this))
        val printer = PosPrinter(applicationContext, repository.dao)
        val grant = DeviceGrant(applicationContext)
        PosSyncWorker.schedule(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Red, secondary = Navy, tertiary = Yellow,
                surface = Cream, background = Cream, onSurface = Ink,
            )) {
                PosScreen(repository, printer, grant)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        PosSyncWorker.sync(this)
    }

    @Composable
    private fun PosScreen(repository: PosRepository, printer: PosPrinter, grant: DeviceGrant) {
        val dao = repository.dao
        val products by dao.catalog().collectAsStateWithLifecycle(emptyList())
        val operator by dao.scopeFlow().collectAsStateWithLifecycle(null)
        val draft by dao.draftFlow().collectAsStateWithLifecycle(emptyList())
        val history by dao.history().collectAsStateWithLifecycle(emptyList())
        val outbox by dao.outboxFlow().collectAsStateWithLifecycle(emptyList())
        val printJobs by dao.printFlow().collectAsStateWithLifecycle(emptyList())
        var now by remember { mutableStateOf(ZonedDateTime.now(wib)) }
        var online by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val manager = getSystemService(ConnectivityManager::class.java)
            while (true) {
                now = ZonedDateTime.now(wib)
                val connected = manager.getNetworkCapabilities(manager.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                if (connected && !online) PosSyncWorker.sync(this@PosActivity)
                online = connected
                delay(5_000)
            }
        }
        val date = now.toLocalDate()
        val branch = operator?.branchId ?: 0L
        val totals by remember(date, branch) { dao.dailyTotals(date.toString(), branch) }.collectAsStateWithLifecycle(DailyTotals(0, 0))
        val order by dao.orderFlow().collectAsStateWithLifecycle(null)
        val rewards by dao.rewardsFlow().collectAsStateWithLifecycle(emptyList())
        val changes by dao.changesFlow().collectAsStateWithLifecycle(emptyList())
        val orders by dao.sectionFlow("orders").collectAsStateWithLifecycle(null)
        val loyalty by dao.sectionFlow("loyalty").collectAsStateWithLifecycle(null)
        val stockSection by dao.sectionFlow("stock").collectAsStateWithLifecycle(null)
        val lastSync by dao.sectionFlow("last_sync").collectAsStateWithLifecycle(null)
        val stock = remember(products, stockSection, outbox, branch) { localStock(products, stockSection, outbox, branch) }
        val coroutine = rememberCoroutineScope()
        var page by rememberSaveable { mutableStateOf(Page.SALE) }
        var search by rememberSaveable { mutableStateOf("") }
        var category by rememberSaveable { mutableStateOf("") }
        var committing by remember { mutableStateOf(false) }
        var alert by remember { mutableStateOf<String?>(null) }
        var login by remember { mutableStateOf(false) }
        var clear by remember { mutableStateOf(false) }
        var quote by remember { mutableStateOf<PaymentQuote?>(null) }
        var saved by remember { mutableStateOf<LocalSale?>(null) }
        var method by rememberSaveable { mutableStateOf("cash") }
        var showOrders by remember { mutableStateOf(false) }
        var showRewards by remember { mutableStateOf(false) }
        var correction by remember { mutableStateOf<SaleCorrection?>(null) }
        var closing by remember { mutableStateOf(false) }
        var closingReceipt by remember { mutableStateOf<ReceiptPayload?>(null) }
        var confirmLogout by remember { mutableStateOf(false) }

        fun run(action: suspend () -> Unit) {
            coroutine.launch {
                try {
                    action()
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    alert = failure.message ?: "Operasi POS gagal."
                }
            }
        }
        fun change(id: Long, delta: Int) = run { repository.changeQuantity(id, delta) }
        fun pay() = run {
            val id = dao.draftId()?.id ?: error("Keranjang kosong.")
            val lines = dao.draft()
            if (lines.isNotEmpty()) quote = PaymentQuote(id, lines, dao.draftOrder(), dao.draftRewards(), method)
        }
        fun prepareClose() {
            val scope = operator ?: return
            if (closing || committing) return
            closingReceipt = null
            closing = true
            run {
                try {
                    closingReceipt = dailyReceipt(closingReport(repository, grant), scope)
                } finally {
                    closing = false
                }
            }
        }
        fun navigate(destination: Page) {
            if (closing || committing || page == destination) return
            page = destination
            closingReceipt = null
            if (destination == Page.CLOSE) prepareClose()
        }
        fun askLogout() {
            if (!closing && !committing) confirmLogout = true
        }
        LaunchedEffect(printer) { printer.recover() }
        BackHandler(enabled = page != Page.SALE) { navigate(Page.SALE) }

        Surface(Modifier.fillMaxSize(), color = Cream) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val tablet = maxWidth >= 840.dp && maxHeight >= 420.dp
                val total = draft.sumOf { it.lineTotal }
                Row(Modifier.fillMaxSize().background(if (tablet) Color(0xFFB72213) else Navy).safeDrawingPadding()) {
                    if (tablet) Sidebar(page, operator, ::askLogout, ::navigate)
                    Column(Modifier.weight(1f).fillMaxHeight().background(Cream)) {
                        Header(operator, outbox, tablet, now, online, lastSync != null, changes.count { it.state == "PENDING" },
                            ::askLogout) { navigate(Page.CLOSE) }
                        if (operator == null) {
                            Enrollment(grant) { login = true }
                        } else {
                            val scope = checkNotNull(operator)
                            when (page) {
                                Page.SALE, Page.PRODUCTS -> Row(Modifier.weight(1f).fillMaxWidth()) {
                                    val readOnly = page == Page.PRODUCTS
                                    val showCart = tablet && !readOnly
                                    Column(Modifier.weight(if (showCart) 0.55f else 1f).fillMaxHeight()) {
                                        if (!tablet && !readOnly) ReportSummary(date, totals)
                                        Catalog(products, search, { search = it }, category, { category = it },
                                            tablet, readOnly, stock, orders = { showOrders = true }, history = { page = Page.HISTORY }) { change(it, 1) }
                                    }
                                    if (showCart) {
                                        VerticalDivider(color = Color(0xFFE1D8CA))
                                        Cart(draft, Modifier.weight(0.45f).fillMaxHeight(), tablet, { clear = true }, ::change,
                                            order, rewards, { showRewards = true }, method, { method = it }, ::pay)
                                    }
                                }
                                Page.CART -> Cart(draft, Modifier.weight(1f).fillMaxWidth(), tablet, { clear = true }, ::change,
                                    order, rewards, { showRewards = true }, method, { method = it }, ::pay, back = { page = Page.SALE })
                                Page.HISTORY -> History(history.filter { it.branchId == branch || it.demo }, outbox, changes, printJobs,
                                    operator?.canEditSales == true, Modifier.weight(1f),
                                    correct = { sale, action -> run {
                                        val lines = if (action == "revise") repository.revisionLines(sale) else emptyList()
                                        correction = SaleCorrection(sale, action, lines)
                                    } },
                                    print = { sale, original -> run { printer.send(sale, original); alert = "Data dikirim ke printer. Periksa hasil cetak." } })
                                Page.REPORT -> DailyReport(dao, branch, date, Modifier.weight(1f)) {
                                    PosSyncWorker.sync(this@PosActivity, it.toString())
                                }
                                Page.OPNAME -> StockOpname(scope, dao, Modifier.weight(1f), save = { payload ->
                                    run {
                                        repository.queueOpname(scope, payload)
                                        PosSyncWorker.sync(this@PosActivity)
                                    }
                                }, sync = { PosSyncWorker.sync(this@PosActivity) })
                                Page.CLOSE -> ClosingReport(closingReceipt, closing, Modifier.weight(1f), ::prepareClose) {
                                    val receipt = closingReceipt
                                    if (!closing && receipt != null) {
                                        closing = true
                                        run {
                                            try {
                                                repository.requireEmptyCart()
                                                val today = LocalDate.now(wib).format(DateTimeFormatter.BASIC_ISO_DATE)
                                                check(receipt.receiptId == "RPT-${scope.branchId}-$today") {
                                                    "Tanggal sudah berubah. Perbarui rekap sebelum mencetak."
                                                }
                                                printer.sendReport(receipt)
                                                signOut(repository, grant)
                                                closingReceipt = null
                                                page = Page.SALE
                                            } finally {
                                                closing = false
                                            }
                                        }
                                    }
                                }
                                Page.SETTINGS -> PrinterSettings(printer, Modifier.weight(1f),
                                    renew = { login = true }, sync = { PosSyncWorker.sync(this@PosActivity) },
                                    action = ::run)
                            }
                            if (!tablet) {
                                if (page == Page.SALE && draft.isNotEmpty()) {
                                    Button(onClick = { page = Page.CART }, modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        colors = yellowButtons()) {
                                        Text("Keranjang (${draft.sumOf { it.quantity }})  •  ${money(total)}")
                                    }
                                }
                                PosBottomBar(page, ::navigate)
                            }
                        }
                    }
                }
            }
        }

        if (confirmLogout) AlertDialog(onDismissRequest = { confirmLogout = false }, title = { Text("Keluar dari POS?") },
            text = { Text("Transaksi yang masih antre tetap tersimpan dan dapat disinkronkan setelah masuk kembali.") },
            confirmButton = { TextButton(onClick = {
                confirmLogout = false
                run {
                    signOut(repository, grant)
                    closingReceipt = null
                    page = Page.SALE
                }
            }) { Text("Keluar") } },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Batal") } })

        if (login) {
            LoginDialog({ login = false }) { username, password ->
                PosApi(grant).login(username, password, repository)
                PosSyncWorker.sync(this@PosActivity)
                login = false
            }
        }
        if (showOrders) OrderDialog(orders.rows(), { showOrders = false }) { id ->
            run { repository.loadOrder(id); showOrders = false }
        }
        if (showRewards) RewardDialog(loyalty.rows(), rewards, { showRewards = false }) { id, delta ->
            run { repository.changeReward(id, delta) }
        }
        correction?.let { selected ->
            CorrectionDialog(selected, { correction = null }) { reason, lines -> run {
                repository.queueChange(selected.sale, selected.action, reason, lines)
                PosSyncWorker.sync(this@PosActivity)
                correction = null
            } }
        }
        if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("Kosongkan keranjang?") },
            text = { Text("Semua item pada keranjang ini akan dihapus.") },
            confirmButton = { TextButton(onClick = { clear = false; run { repository.clear() } }) { Text("Kosongkan") } },
            dismissButton = { TextButton(onClick = { clear = false }) { Text("Batal") } })
        quote?.let { payment ->
            PaymentDialog(payment, committing, { quote = null }) { tender ->
                if (!committing) {
                    committing = true
                    run {
                        try {
                            val sale = repository.checkout(payment.id, payment.lines, payment.order, payment.rewards, tender, payment.method)
                            quote = null
                            saved = sale
                            page = Page.SALE
                            PosSyncWorker.sync(this@PosActivity)
                            if (printer.address() != null && printer.hasPermissions()) {
                                printer.send(sale, true)
                            }
                        } finally {
                            committing = false
                        }
                    }
                }
            }
        }
        saved?.let { sale ->
            AlertDialog(onDismissRequest = { saved = null }, title = { Text("Transaksi tersimpan lokal") },
                text = {
                    Column {
                        Text(sale.receiptCode)
                        Text(paymentLabel(sale.paymentMethod))
                        if (sale.paymentMethod == "cash") Text("Kembalian ${rupiah(sale.tender - sale.total)}")
                    }
                },
                confirmButton = { TextButton(onClick = { saved = null }) { Text("Selesai") } })
        }
        alert?.let { message ->
            AlertDialog(onDismissRequest = { alert = null }, text = { Text(message) },
                confirmButton = { TextButton(onClick = { alert = null }) { Text("Tutup") } })
        }
    }

    @Composable
    private fun Enrollment(grant: DeviceGrant, login: () -> Unit) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Aktivasi Kasir", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("ID perangkat ${remember { grant.deviceId() }}")
            Button(onClick = login) { Text("Masuk dengan akun HOPe") }
        }
    }
}

@Composable
private fun yellowButtons() = ButtonDefaults.buttonColors(containerColor = Yellow, contentColor = Ink)

@SuppressLint("MissingPermission")
@Composable
private fun PrinterSettings(printer: PosPrinter, modifier: Modifier, renew: () -> Unit, sync: () -> Unit,
                            action: (suspend () -> Unit) -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    val allowed = remember(refresh) { printer.hasPermissions() }
    val paired = remember(refresh) { if (allowed) printer.paired() else emptyList() }
    val address = remember(refresh) { printer.address() }
    val selectedCut = remember(refresh) { printer.cut() }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Printer Bluetooth", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (!allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Button(onClick = { request.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)) }) {
                Text("Berikan Izin Bluetooth")
            }
        }
        if (allowed && paired.isEmpty()) Text("Pasangkan printer di pengaturan Android melalui administrator.")
        paired.forEach { device ->
            OutlinedButton(onClick = { action { printer.select(device.address); refresh++ } }) {
                Text("${device.name ?: device.address}${if (address == device.address) " ✓" else ""}")
            }
        }
        if (address != null) {
            Text("Pemotong kertas")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("NONE" to "Nonaktif", "FULL" to "Penuh", "PARTIAL" to "Sebagian").forEach { (cut, label) ->
                    FilterChip(selectedCut == cut, { printer.setCut(cut); refresh++ }, label = { Text(label) })
                }
            }
        }
        TextButton(onClick = renew) { Text("Sambungkan Ulang Akun HOPe") }
        TextButton(onClick = sync) { Text("Sinkronkan Sekarang") }
    }
}

@Composable
private fun LoginDialog(dismiss: () -> Unit, signIn: suspend (String, String) -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text("Masuk Kasir HOPe") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(username, { if (it.length <= 150) username = it }, label = { Text("Nama pengguna") }, singleLine = true)
                OutlinedTextField(password, { if (it.length <= 256) password = it }, label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                error?.let { Text(it, color = Red) }
            }
        },
        confirmButton = { TextButton(enabled = !busy && username.isNotBlank() && password.isNotBlank(), onClick = {
            busy = true
            scope.launch {
                try {
                    signIn(username.trim(), password)
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    error = failure.message ?: "Gagal terhubung ke server."
                } finally {
                    password = ""
                    busy = false
                }
            }
        }) { Text(if (busy) "Menghubungkan…" else "Masuk") } },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("Batal") } })
}
