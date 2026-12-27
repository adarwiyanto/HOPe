package id.my.hopenoodles.hopepos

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.my.hopenoodles.hopepos.data.model.ReceiptPayload
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

internal fun SyncSection?.rows(): List<JSONObject> = this?.let { JSONArray(it.json).objects() }.orEmpty()

@Composable
internal fun ClosingReport(receipt: ReceiptPayload?, busy: Boolean, modifier: Modifier,
                           refresh: () -> Unit, print: () -> Unit) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Tutup Kasir", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (receipt == null) {
            Text(if (busy) "Menyinkronkan transaksi dan mengambil rekap website…" else "Sinkronkan transaksi untuk memuat rekap hari ini.")
            if (!busy) Button(onClick = refresh) { Text("Sinkronkan & Tampilkan Rekap") }
        } else {
            Text("${receipt.storeSubtitle} • ${receipt.periodLabel}")
            for (line in receipt.summaryLines) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(line.label, fontWeight = if (line.emphasis) FontWeight.Bold else FontWeight.Normal)
                    Text(line.value, fontWeight = if (line.emphasis) FontWeight.Bold else FontWeight.Normal)
                }
            }
            if (receipt.items.isNotEmpty()) {
                HorizontalDivider()
                Text("Produk terjual", fontWeight = FontWeight.Bold)
                for (item in receipt.items) Text("${item.name} · ${item.qty.toBigDecimal().stripTrailingZeros().toPlainString()} · ${rupiah(item.subtotal)}")
            }
            Button(onClick = print, enabled = !busy) { Text("Cetak & Keluar") }
            TextButton(onClick = refresh, enabled = !busy) { Text("Perbarui Rekap") }
        }
    }
}

@Composable
internal fun StockOpname(scope: CheckoutScope, dao: PosDao, modifier: Modifier,
                         save: (JSONObject) -> Unit, sync: () -> Unit) {
    val key = scope.opnameKey()
    val saved by remember(dao, key) { dao.sectionFlow(key) }.collectAsStateWithLifecycle(null)
    val savedRecord = remember(saved) { saved?.let { JSONObject(it.json) } }
    val status = savedRecord?.optString("status")
    val lastPayload = remember(savedRecord) { savedRecord?.optString("payload")?.let { JSONObject(it) } }
    val counts = remember(key) { mutableStateMapOf<Long, String>() }
    var note by rememberSaveable(key) { mutableStateOf("") }
    var search by rememberSaveable(key) { mutableStateOf("") }
    val catalog by remember(dao) { dao.sectionFlow("opname_products") }.collectAsStateWithLifecycle(null)
    val eligible = remember(catalog) { catalog.rows() }
    val validQty = remember { Regex("""\d{1,8}(?:\.\d{1,3})?""") }
    val pending = status == "PENDING"
    val visible = eligible.filter { it.getString("name").contains(search, ignoreCase = true) }
    val canSave = counts.isNotEmpty() && counts.size <= 500 && counts.values.all { validQty.matches(it) } &&
        eligible.count { it.getLong("id") in counts } == counts.size && note.toByteArray(Charsets.UTF_8).size <= 500
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Stok Opname", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Isi jumlah fisik barang saat diperlukan. Gunakan 0 jika barang habis.")
        if (lastPayload != null) {
            val label = when (status) {
                "PENDING" -> "Belum tersinkron ke web"
                "SYNCED" -> "Tersinkron ke web"
                else -> "Laporan ditolak. Perbarui katalog dan isi ulang jumlah fisik."
            }
            Text("$label · ${lastPayload.getString("counted_at")} WIB")
        }
        if (pending) {
            TextButton(onClick = sync) { Text("Sinkronkan Sekarang") }
        } else {
            OutlinedTextField(search, { search = it }, label = { Text("Cari barang") }, singleLine = true)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (catalog == null) item { Text("Sinkronkan POS untuk memuat daftar barang.") }
                else if (visible.isEmpty()) item { Text("Tidak ada barang yang cocok.") }
                items(visible, key = { it.getLong("id") }) { product ->
                    val id = product.getLong("id")
                    val name = product.getString("name")
                    val unit = product.optString("base_unit")
                    OutlinedTextField(counts[id].orEmpty(), { raw ->
                        val qty = raw.replace(',', '.')
                        if (qty.isBlank()) counts.remove(id) else counts[id] = qty
                    }, label = { Text(if (unit.isBlank()) name else "$name ($unit)") },
                        isError = counts[id]?.let { !validQty.matches(it) } == true, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth())
                }
            }
            OutlinedTextField(note, { note = it }, label = { Text("Catatan (opsional)") }, maxLines = 2,
                isError = note.toByteArray(Charsets.UTF_8).size > 500, modifier = Modifier.fillMaxWidth())
            Button(enabled = canSave, onClick = {
                val items = JSONArray()
                eligible.forEach { product ->
                    val id = product.getLong("id")
                    counts[id]?.let { items.put(JSONObject().put("product_id", id).put("qty", it)) }
                }
                save(JSONObject().put("report_id", UUID.randomUUID().toString())
                    .put("counted_at", ZonedDateTime.now(wib).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                    .put("items", items).put("note", note.trim()))
            }) { Text("Simpan Laporan (${counts.size} barang)") }
        }
    }
    LaunchedEffect(lastPayload?.optString("report_id")) {
        if (status == "PENDING" || status == "SYNCED") {
            counts.clear()
            note = ""
        }
    }
}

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
internal fun PaymentDialog(quote: PaymentQuote, working: Boolean, dismiss: () -> Unit, commit: (Long) -> Unit) {
    var tenderText by remember(quote.id) {
        mutableStateOf(BigDecimal.valueOf(quote.total, 2).stripTrailingZeros().toPlainString().replace('.', ','))
    }
    val cash = quote.method == "cash"
    val tender = if (!cash) quote.total else tenderText.replace(',', '.').toBigDecimalOrNull()?.let {
        runCatching { it.movePointRight(2).longValueExact() }.getOrNull()
    }
    val valid = tender != null && tender in quote.total..MAX_MINOR
    AlertDialog(onDismissRequest = { if (!working) dismiss() }, title = { Text("Pembayaran ${paymentLabel(quote.method)}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Total ${rupiah(quote.total)}", fontWeight = FontWeight.Bold)
                if (cash) {
                    OutlinedTextField(tenderText, {
                        if (it.length <= 16 && it.all { ch -> ch.isDigit() || ch == ',' || ch == '.' }) tenderText = it
                    }, singleLine = true, label = { Text("Tunai diterima") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    if (valid) Text("Kembalian ${rupiah(checkNotNull(tender) - quote.total)}")
                }
            }
        },
        confirmButton = { TextButton(enabled = !working && valid, onClick = { tender?.let(commit) }) { Text("Simpan") } },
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
            Text("GoFood ${rupiah(payments.optLong("gofood"))}")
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
                    "CONFLICT" -> when (entry.serverCode) {
                        "QRIS_PROOF_REQUIRED", "QRIS_PROOF_INVALID", "QRIS_PROOF_MISSING_LOCAL" -> "Menunggu sinkron QRIS"
                        else -> "Konflik: ${posConflictLabel(entry.serverCode)}"
                    }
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
                        Text("${sale.receiptCode} • ${paymentLabel(sale.paymentMethod)}", style = MaterialTheme.typography.labelMedium)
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
