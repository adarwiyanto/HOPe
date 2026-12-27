package id.my.hopenoodles.hopepos.data.model

import org.json.JSONArray
import org.json.JSONObject

data class ReceiptItem(
    val name: String,
    val qty: Double,
    val price: Long,
    val subtotal: Long,
)

data class ReceiptSummaryLine(val label: String, val value: String, val emphasis: Boolean)

data class ReceiptPayload(
    val receiptId: String,
    val tanggalJam: String,
    val cashier: String,
    val storeName: String,
    val storeSubtitle: String,
    val storeAddress: String,
    val storePhone: String,
    val footer: String,
    val logoUrl: String,
    val paymentMethod: String,
    val total: Long,
    val bayar: Long,
    val kembalian: Long,
    val paperWidth: Int,
    val items: List<ReceiptItem>,
    val documentType: String = "receipt",
    val reportTitle: String = "",
    val periodLabel: String = "",
    val summaryLines: List<ReceiptSummaryLine> = emptyList(),
    val minorUnits: Boolean = false,
) {
    companion object {
        fun fromJson(raw: String): ReceiptPayload {
            if (raw.isBlank()) throw IllegalArgumentException("Payload kosong")
            val obj = JSONObject(raw)
            val documentType = obj.optString("document_type", "receipt")
            require(documentType == "receipt" || documentType == "sales_report") { "Tipe dokumen tidak valid" }

            val itemsArray = obj.optJSONArray("items") ?: JSONArray()
            val reportMinor = documentType == "sales_report" && obj.has("total_minor")
            val items = mutableListOf<ReceiptItem>()
            for (i in 0 until itemsArray.length()) {
                val child = itemsArray.optJSONObject(i) ?: continue
                items += ReceiptItem(
                    name = child.optString("name", "").trim(),
                    qty = child.optDouble("qty", 0.0),
                    price = child.optLong("price", 0L),
                    subtotal = child.optLong(if (reportMinor) "subtotal_minor" else "subtotal", 0L),
                )
            }
            if (documentType == "receipt" && items.isEmpty()) throw IllegalArgumentException("Item receipt kosong")
            val summary = obj.optJSONArray("summary_lines") ?: JSONArray()
            val summaryLines = (0 until summary.length()).mapNotNull { index ->
                val line = summary.optJSONObject(index) ?: return@mapNotNull null
                ReceiptSummaryLine(line.optString("label"), line.optString("value"), line.optBoolean("emphasis"))
            }
            if (documentType == "sales_report" && summaryLines.isEmpty()) {
                throw IllegalArgumentException("Ringkasan laporan kosong")
            }

            val receiptId = obj.optString("receipt_id", "").trim()
            if (receiptId.isBlank()) throw IllegalArgumentException("receipt_id wajib diisi")

            return ReceiptPayload(
                receiptId = receiptId,
                tanggalJam = obj.optString("tanggal_jam", "-").trim(),
                cashier = obj.optString("cashier", "-").trim(),
                storeName = obj.optString("store_name", "HOPe POS").trim(),
                storeSubtitle = obj.optString("store_subtitle", "").trim(),
                storeAddress = obj.optString("store_address", "").trim(),
                storePhone = obj.optString("store_phone", "").trim(),
                footer = obj.optString("footer", "").trim(),
                logoUrl = obj.optString("logo_url", "").trim(),
                paymentMethod = obj.optString("payment_method", "").trim(),
                total = obj.optLong(if (reportMinor) "total_minor" else "total", 0L),
                bayar = obj.optLong("bayar", 0L),
                kembalian = obj.optLong("kembalian", 0L),
                paperWidth = obj.optInt("paper_width", 58),
                items = items,
                documentType = documentType,
                reportTitle = obj.optString("report_title", "REKAP PENJUALAN HARIAN"),
                periodLabel = obj.optString("period_label"),
                summaryLines = summaryLines,
                minorUnits = reportMinor,
            )
        }
    }
}
