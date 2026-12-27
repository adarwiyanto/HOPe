package id.my.hopenoodles.hopepos

import android.content.Context
import android.graphics.BitmapFactory
import id.my.hopenoodles.hopepos.bluetooth.BluetoothPrinterManager
import id.my.hopenoodles.hopepos.bluetooth.EscPosFormatter
import id.my.hopenoodles.hopepos.data.model.ReceiptItem
import id.my.hopenoodles.hopepos.data.model.ReceiptPayload
import id.my.hopenoodles.hopepos.data.model.ReceiptSummaryLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import org.json.JSONObject

internal fun dailyReceipt(report: JSONObject, scope: CheckoutScope): ReceiptPayload {
    val summary = report.getJSONObject("summary")
    val payments = summary.getJSONObject("payments_minor")
    val date = LocalDate.parse(report.getString("date"))
    val format = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    val lines = listOf(
        ReceiptSummaryLine("Jumlah transaksi", summary.getString("transactions"), false),
        ReceiptSummaryLine("Transaksi aktif", summary.getString("active"), false),
        ReceiptSummaryLine("Jumlah item", summary.getString("qty"), false),
        ReceiptSummaryLine("Tunai", rupiah(payments.getLong("cash")), false),
        ReceiptSummaryLine("QRIS", rupiah(payments.getLong("qris")), false),
        ReceiptSummaryLine("GoFood", rupiah(payments.getLong("gofood")), false),
        ReceiptSummaryLine("Pembayaran lain", rupiah(payments.getLong("other")), false),
        ReceiptSummaryLine("Penjualan kotor", rupiah(summary.getLong("gross_minor")), false),
        ReceiptSummaryLine("Retur (${summary.getInt("returns")})", rupiah(summary.getLong("refunds_minor")), false),
        ReceiptSummaryLine("PENJUALAN BERSIH", rupiah(summary.getLong("net_minor")), true),
    )
    return ReceiptPayload(
        receiptId = "RPT-${scope.branchId}-${date.format(DateTimeFormatter.BASIC_ISO_DATE)}",
        tanggalJam = ZonedDateTime.now(wib).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")),
        cashier = scope.cashierName, storeName = "HOPe Noodles", storeSubtitle = scope.branchName,
        storeAddress = "", storePhone = "", footer = "", logoUrl = "", paymentMethod = "",
        total = summary.getLong("net_minor"), bayar = 0, kembalian = 0, paperWidth = 58,
        items = summary.getJSONArray("products").objects().map {
            ReceiptItem(it.getString("name"), it.getDouble("qty"), 0, posReportMinor(it.getString("subtotal")))
        },
        documentType = "sales_report", reportTitle = "REKAP PENJUALAN HARIAN",
        periodLabel = "${date.format(format)} (WIB)", summaryLines = lines, minorUnits = true,
    )
}

private fun posReportMinor(amount: String): Long = amount.toBigDecimal().movePointRight(2).longValueExact()

internal class PosPrinter(private val context: Context, private val dao: PosDao) {
    private val prefs = context.getSharedPreferences("hope_pos_printer", Context.MODE_PRIVATE)
    private val device = BluetoothPrinterManager(context)
    fun paired() = device.getBondedDevices()
    fun hasPermissions() = device.hasRequiredBluetoothPermissionsForSettings()
    fun address() = prefs.getString("printer_mac", null)
    fun cut() = prefs.getString("cutter", "NONE") ?: "NONE"

    suspend fun select(address: String) = serial.withLock {
        withContext(Dispatchers.IO) {
            device.reconnect(address).getOrThrow()
            check(prefs.edit().putString("printer_mac", address).commit())
        }
    }

    fun setCut(value: String) {
        require(value in setOf("NONE", "FULL", "PARTIAL"))
        prefs.edit().putString("cutter", value).apply()
    }

    suspend fun recover() = serial.withLock { dao.recoverPrint() }

    suspend fun sendReport(receipt: ReceiptPayload) = serial.withLock {
        val mac = address() ?: error("Pilih printer di Pengaturan.")
        check(device.hasRequiredBluetoothPermissionsForConnect()) { "Izin Bluetooth diperlukan." }
        device.print(mac, format(receipt))
    }

    suspend fun send(sale: LocalSale, original: Boolean) = serial.withLock {
        val mac = address() ?: error("Printer belum dipilih.")
        check(device.hasRequiredBluetoothPermissionsForConnect()) { "Izin Bluetooth diperlukan." }
        val lines = dao.saleLines(sale.id)
        check(lines.isNotEmpty())
        val rewards = dao.saleRewards(sale.id)
        val receipt = ReceiptPayload(
            receiptId = sale.receiptCode, tanggalJam = Instant.ofEpochMilli(sale.occurredAt).atZone(wib)
                .format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")),
            cashier = sale.cashierName, storeName = "HOPe Noodles",
            storeSubtitle = when {
                sale.demo -> "UJI OFFLINE"
                original -> sale.branchName
                else -> "SALINAN"
            },
            storeAddress = "", storePhone = "", footer = "", logoUrl = "",
            paymentMethod = paymentLabel(sale.paymentMethod),
            total = sale.total, bayar = sale.tender, kembalian = sale.tender - sale.total, paperWidth = 58,
            items = lines.map { ReceiptItem(it.name, it.quantity.toDouble(), it.unitMinor, Math.multiplyExact(it.unitMinor, it.quantity.toLong())) }
                + rewards.map { ReceiptItem(it.name, it.quantity.toDouble(), 0L, 0L) },
            minorUnits = true,
        )
        val bytes = format(receipt)
        device.autoConnect(mac).getOrThrow()
        if (original && dao.updatePrint(sale.id, "QUEUED", "SENDING") != 1) return@withLock
        try {
            device.print(mac, bytes)
            if (original) dao.updatePrint(sale.id, "SENDING", "SENT_UNCONFIRMED")
        } catch (failure: Exception) {
            if (original) withContext(NonCancellable) { dao.updatePrint(sale.id, "SENDING", "UNCERTAIN") }
            if (failure is CancellationException) throw failure
            error("Hasil cetak belum pasti. Periksa printer sebelum mencetak salinan.")
        }
    }

    private suspend fun format(receipt: ReceiptPayload) = withContext(Dispatchers.IO) {
            val logo = BitmapFactory.decodeResource(context.resources, R.drawable.hope_logo)
            try {
                EscPosFormatter.formatReceipt(receipt, logo) + when (cut()) {
                    "FULL" -> byteArrayOf(0x1D, 0x56, 0x00)
                    "PARTIAL" -> byteArrayOf(0x1D, 0x56, 0x01)
                    else -> byteArrayOf()
                }
            } finally {
                logo?.recycle()
            }
    }

    private companion object { val serial = Mutex() }
}
