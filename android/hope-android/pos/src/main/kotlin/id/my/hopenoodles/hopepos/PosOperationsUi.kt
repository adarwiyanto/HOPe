package id.my.hopenoodles.hopepos

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate

internal fun SyncSection?.rows(): List<JSONObject> = this?.let { JSONArray(it.json).objects() }.orEmpty()

internal fun localStock(products: List<CatalogProduct>, section: SyncSection?, outbox: List<SaleOutbox>, branch: Long): Map<Long, String> {
    val stock = section.rows().associate { it.getLong("product_id") to it.getString("base_qty").toBigDecimal() }
    val quantities = mutableMapOf<Long, Long>()
    for (entry in outbox.filter { it.state == "PENDING" || it.state == "AUTH_REQUIRED" }) {
        val body = JSONObject(entry.body)
        if (body.optLong("branch_id") != branch) continue
        val lines = body.getJSONArray("items").objects() + body.optJSONArray("rewards")?.objects().orEmpty()
        for (line in lines) {
            val id = line.getLong("product_id")
            quantities[id] = (quantities[id] ?: 0) + line.getLong("qty")
        }
    }
    return products.mapNotNull { product ->
        val fields = product.attributesJson()
        if (fields.optString("track_stock") != "1" || fields.optString("product_type") == "service") return@mapNotNull null
        val factor = fields.getString("sale_to_base_factor").toBigDecimal()
        val estimate = (stock[product.id] ?: BigDecimal.ZERO) - factor * (quantities[product.id] ?: 0L).toBigDecimal()
        product.id to "${estimate.stripTrailingZeros().toPlainString()} ${fields.optString("base_unit").takeUnless { it == "null" }.orEmpty()}"
    }.toMap()
}

internal data class PaymentQuote(val id: String, val lines: List<DraftLine>, val order: DraftOrder?,
                                 val rewards: List<DraftReward>, val method: String) {
    val total = lines.sumOf { it.lineTotal }
}

@Composable
internal fun PaymentDialog(quote: PaymentQuote, working: Boolean, dismiss: () -> Unit, commit: (Long, PaymentProof?) -> Unit) {
    var tenderText by remember(quote.id) {
        mutableStateOf(BigDecimal.valueOf(quote.total, 2).stripTrailingZeros().toPlainString().replace('.', ','))
    }
    var proof by remember(quote.id) { mutableStateOf<PaymentProof?>(null) }
    var reading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            reading = true
            coroutine.launch {
                try {
                    proof = savePaymentProof(context, uri)
                    error = null
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    error = failure.message ?: "Bukti QRIS tidak dapat dibaca."
                } finally {
                    reading = false
                }
            }
        }
    }
    val qris = quote.method == "qris"
    val tender = if (qris) quote.total else tenderText.replace(',', '.').toBigDecimalOrNull()?.let {
        runCatching { it.movePointRight(2).longValueExact() }.getOrNull()
    }
    val valid = tender != null && tender in quote.total..MAX_MINOR && (!qris || proof != null)
    AlertDialog(onDismissRequest = { if (!working) dismiss() }, title = { Text(if (qris) "Pembayaran QRIS" else "Pembayaran Tunai") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Total ${rupiah(quote.total)}", fontWeight = FontWeight.Bold)
                if (qris) {
                    OutlinedButton(enabled = !working && !reading, onClick = { picker.launch(arrayOf("image/jpeg", "image/png")) }) {
                        Text(if (proof == null) "Pilih bukti QRIS" else "Ganti bukti QRIS")
                    }
                    if (proof != null) Text("Bukti tersimpan di perangkat")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                    OutlinedTextField(tenderText, {
                        if (it.length <= 16 && it.all { ch -> ch.isDigit() || ch == ',' || ch == '.' }) tenderText = it
                    }, singleLine = true, label = { Text("Tunai diterima") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    if (valid) Text("Kembalian ${rupiah(checkNotNull(tender) - quote.total)}")
                }
            }
        },
        confirmButton = { TextButton(enabled = !working && !reading && valid, onClick = { tender?.let { commit(it, proof) } }) { Text("Simpan") } },
        dismissButton = { TextButton(enabled = !working, onClick = dismiss) { Text("Batal") } })
}

@Composable
internal fun OrderDialog(waiting: List<JSONObject>, close: () -> Unit, select: (Long) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("Pesanan Online") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (waiting.isEmpty()) item { Text("Tidak ada pesanan menunggu.") }
            items(waiting, key = { it.getLong("id") }) { order ->
                TextButton(onClick = { select(order.getLong("id")) }) {
                    Text("${order.getString("order_code")} • ${order.getString("name")}")
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Tutup") } })
}

@Composable
internal fun RewardDialog(options: List<JSONObject>, chosen: List<DraftReward>, close: () -> Unit, change: (Long, Int) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("Reward Loyalty") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (options.isEmpty()) item { Text("Tidak ada reward tersedia.") }
            items(options, key = { it.getLong("id") }) { reward ->
                val id = reward.getLong("id")
                val quantity = chosen.find { it.rewardId == id }?.quantity ?: 0
                Row(Modifier.fillMaxWidth()) {
                    Text("${reward.getString("name")} • ${reward.getInt("points_required")} poin • $quantity", Modifier.weight(1f))
                    TextButton(enabled = quantity > 0, onClick = { change(id, -1) }) { Text("−") }
                    TextButton(onClick = { change(id, 1) }) { Text("+") }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Selesai") } })
}

@Composable
internal fun DailyReport(dao: PosDao, branch: Long, today: LocalDate, modifier: Modifier, refresh: (LocalDate) -> Unit) {
    var selected by rememberSaveable { mutableStateOf("") }
    val date = selected.takeIf { it.isNotBlank() }?.let(LocalDate::parse) ?: today
    val local by remember(date, branch) { dao.dailyTotals(date.toString(), branch) }.collectAsStateWithLifecycle(DailyTotals(0, 0))
    val server by remember(date, branch) { dao.sectionFlow("report:$branch:$date") }.collectAsStateWithLifecycle(null)
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Rekap Penjualan • WIB", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { selected = date.minusDays(1).toString() }) { Text("Sebelumnya") }
            TextButton(enabled = date < today, onClick = { selected = date.plusDays(1).toString() }) { Text("Berikutnya") }
            TextButton(onClick = { refresh(date) }) { Text("Perbarui") }
        }
        Text("Tercatat di perangkat")
        ReportSummary(date, local)
        server?.let { cached ->
            val summary = JSONObject(cached.json)
            val payments = summary.getJSONObject("payments_minor")
            Text("Tercatat di website")
            ReportSummary(date, DailyTotals(summary.getInt("active"), summary.getLong("net_minor")))
            Text("Tunai ${rupiah(payments.getLong("cash"))} • QRIS ${rupiah(payments.getLong("qris"))}")
            Text("Retur ${summary.getInt("returns")} • ${rupiah(summary.getLong("refunds_minor"))}")
        }
    }
}


@Composable
internal fun History(history: List<LocalSale>, outbox: List<SaleOutbox>, changes: List<SaleChange>, jobs: List<SalePrint>,
                     canEdit: Boolean, modifier: Modifier, correct: (LocalSale, String) -> Unit, print: (LocalSale, Boolean) -> Unit) {
    val sync = outbox.associateBy { it.saleId }
    val printed = jobs.associateBy { it.saleId }
    val corrections = changes.groupBy { it.saleId }
    Column(modifier.fillMaxWidth().padding(12.dp)) {
        Text("Riwayat Transaksi", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            if (history.isEmpty()) item { Text("Belum ada transaksi.") }
            items(history, key = { it.id }) { sale ->
                val entry = sync[sale.id]
                val syncLabel = when (entry?.state) {
                    "ACKED" -> when {
                        sale.returnedAt != null -> "Diretur"
                        sale.currentCode != null && sale.currentCode != sale.receiptCode -> "Direvisi • ${sale.currentCode}"
                        else -> "Tersinkron"
                    }
                    "CONFLICT" -> "Konflik: ${posConflictLabel(entry.serverCode)}"
                    "AUTH_REQUIRED" -> "Masuk ulang untuk sinkron"
                    else -> if (sale.demo) "Riwayat uji" else "Menunggu sinkron"
                }
                val job = printed[sale.id]?.state
                val printLabel = when (job) {
                    "SENDING" -> "Sedang mengirim ke printer"
                    "SENT_UNCONFIRMED" -> "Terkirim ke printer"
                    "UNCERTAIN" -> "Periksa hasil cetak"
                    else -> "Antrean cetak"
                }
                val saleChanges = corrections[sale.id].orEmpty()
                ElevatedCard {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Text(rupiah(sale.total), fontWeight = FontWeight.Bold)
                        Text(sale.receiptCode, style = MaterialTheme.typography.labelMedium)
                        Text("${sale.businessDate}  •  $syncLabel  •  $printLabel")
                        saleChanges.forEach { change ->
                            val label = if (change.action == "return") "Retur" else "Revisi"
                            Text(when (change.state) {
                                "ACKED" -> "$label diterima • ${change.result}"
                                "CONFLICT" -> "$label ditolak • ${posConflictLabel(change.result)}"
                                "AUTH_REQUIRED" -> "$label menunggu masuk ulang"
                                else -> "$label menunggu sinkron"
                            })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { print(sale, job == "QUEUED") }, enabled = job != "SENDING") {
                                Text(if (job == "QUEUED") "Cetak Struk" else "Cetak Salinan")
                            }
                            if (canEdit && entry?.state == "ACKED" && sale.returnedAt == null &&
                                saleChanges.none { it.state in listOf("PENDING", "AUTH_REQUIRED") }) {
                                TextButton(onClick = { correct(sale, "revise") }) { Text("Revisi") }
                                TextButton(onClick = { correct(sale, "return") }) { Text("Retur") }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun posConflictLabel(code: String?): String = when (code) {
    "PRICE_CONFLICT" -> "Harga di website berubah"
    "PRODUCT_POLICY_CONFLICT" -> "Produk atau aturan stok berubah"
    "STOCK_CONFLICT" -> "Stok website tidak mencukupi"
    "BOM_CONFLICT" -> "BOM di website berubah atau tidak tersedia"
    "ORDER_CONFLICT", "ORDER_ITEMS_CONFLICT" -> "Pesanan online berubah atau sudah diproses"
    "LOYALTY_CONFLICT" -> "Saldo poin atau reward berubah"
    "SALE_VERSION_CONFLICT" -> "Versi penjualan berubah"
    "ORDER_LOYALTY_REVISION_REQUIRED" -> "Revisi loyalty perlu ditangani di website"
    "OFFLINE_GRANT_MISMATCH" -> "Waktu transaksi di luar masa izin offline"
    "QRIS_PROOF_REQUIRED", "QRIS_PROOF_INVALID", "QRIS_PROOF_MISSING_LOCAL" -> "Bukti QRIS perlu diperiksa"
    else -> code ?: "Periksa transaksi"
}

internal data class SaleCorrection(val sale: LocalSale, val action: String, val lines: List<LocalSaleLine>)

@Composable
internal fun CorrectionDialog(correction: SaleCorrection, close: () -> Unit, submit: (String, List<LocalSaleLine>) -> Unit) {
    var reason by remember { mutableStateOf("") }
    val quantities = remember {
        mutableStateMapOf<Long, String>().apply {
            correction.lines.forEach { put(it.productId, it.quantity.toString()) }
        }
    }
    val revise = correction.action == "revise"
    val items = correction.lines.map { it.copy(quantity = quantities[it.productId]?.toIntOrNull() ?: 0) }.filter { it.quantity > 0 }
    AlertDialog(onDismissRequest = close, title = { Text(if (revise) "Revisi jumlah item" else "Retur transaksi") },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(correction.sale.currentCode ?: correction.sale.receiptCode)
                if (revise) correction.lines.forEach { line ->
                    OutlinedTextField(quantities[line.productId].orEmpty(), { value ->
                        if (value.length <= 3 && value.all(Char::isDigit)) quantities[line.productId] = value
                    }, label = { Text(line.name) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                OutlinedTextField(reason, { if (it.length <= 255) reason = it }, label = { Text("Alasan (minimal 8 karakter)") })
            }
        },
        confirmButton = {
            TextButton(enabled = reason.trim().length >= 8 && (!revise || items.isNotEmpty()), onClick = { submit(reason, items) }) { Text("Antrekan") }
        }, dismissButton = { TextButton(onClick = close) { Text("Batal") } })
}
