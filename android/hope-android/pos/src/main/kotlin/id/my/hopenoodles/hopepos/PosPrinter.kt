package id.my.hopenoodles.hopepos

import android.content.Context
import android.graphics.BitmapFactory
import id.my.hopenoodles.hopepos.bluetooth.BluetoothPrinterManager
import id.my.hopenoodles.hopepos.bluetooth.EscPosFormatter
import id.my.hopenoodles.hopepos.data.model.ReceiptItem
import id.my.hopenoodles.hopepos.data.model.ReceiptPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter

internal class PosPrinter(private val context: Context, private val dao: PosDao) {
    private val prefs = context.getSharedPreferences("hope_pos_printer", Context.MODE_PRIVATE)
    private val device = BluetoothPrinterManager(context)
    fun paired() = device.getBondedDevices()
    fun hasPermissions() = device.hasRequiredBluetoothPermissionsForSettings()
    fun bluetoothEnabled() = device.isBluetoothEnabled()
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

    suspend fun testPrint() = serial.withLock {
        val mac = address() ?: error("Pilih printer terlebih dahulu.")
        device.reconnect(mac).getOrThrow()
        device.print(mac, byteArrayOf(0x1B, 0x40) + "HOPe POS\nTes printer Bluetooth\n\n\n".toByteArray(Charsets.US_ASCII))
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
            paymentMethod = if (sale.paymentMethod == "qris") "QRIS" else "Tunai",
            total = sale.total, bayar = sale.tender, kembalian = sale.tender - sale.total, paperWidth = 58,
            items = lines.map { ReceiptItem(it.name, it.quantity.toDouble(), it.unitMinor, Math.multiplyExact(it.unitMinor, it.quantity.toLong())) }
                + rewards.map { ReceiptItem(it.name, it.quantity.toDouble(), 0L, 0L) },
            minorUnits = true,
        )
        val bytes = withContext(Dispatchers.IO) {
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

    private companion object { val serial = Mutex() }
}
