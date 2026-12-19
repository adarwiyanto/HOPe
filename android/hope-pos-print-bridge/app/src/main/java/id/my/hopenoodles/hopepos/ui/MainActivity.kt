package id.my.hopenoodles.hopepos.ui

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.ExifInterface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import id.my.hopenoodles.hopepos.bluetooth.BluetoothPrinterManager
import id.my.hopenoodles.hopepos.bluetooth.EscPosFormatter
import id.my.hopenoodles.hopepos.data.PrinterPrefs
import id.my.hopenoodles.hopepos.data.model.ReceiptPayload
import id.my.hopenoodles.hopepos.databinding.ActivityMainBinding
import id.my.hopenoodles.hopepos.network.LogoDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var printerPrefs: PrinterPrefs
    private lateinit var printerManager: BluetoothPrinterManager
    private val logoDownloader = LogoDownloader()
    @Volatile
    private var currentPageUrlSnapshot: String? = null
    private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingFileChooserParams: WebChromeClient.FileChooserParams? = null
    private var pendingCameraImageUri: Uri? = null
    private var bluetoothPermissionRequestInProgress = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        bluetoothPermissionRequestInProgress = false
        val denied = result.filterValues { !it }.keys
        if (denied.isNotEmpty()) {
            showToast("Izinkan Perangkat di sekitar melalui pengaturan aplikasi untuk mencetak.")
        } else {
            showToast("Izin Bluetooth diberikan. Tekan Cetak kembali.")
            autoConnectDefaultPrinter()
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val params = pendingFileChooserParams
        pendingFileChooserParams = null
        if (granted && params != null) {
            launchFileChooser(params)
        } else {
            pendingFilePathCallback?.onReceiveValue(null)
            pendingFilePathCallback = null
            pendingCameraImageUri = null
            if (!granted) showToast("Izin kamera dibutuhkan untuk foto bukti QRIS.")
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = pendingFilePathCallback
        if (callback == null) {
            pendingCameraImageUri = null
            return@registerForActivityResult
        }

        val uris = if (result.resultCode == RESULT_OK) {
            val data = result.data
            when {
                data?.clipData != null -> {
                    val clip = data.clipData!!
                    Array(clip.itemCount) { idx -> clip.getItemAt(idx).uri }
                }
                data?.data != null -> arrayOf(data.data!!)
                pendingCameraImageUri != null -> arrayOf(pendingCameraImageUri!!)
                else -> null
            }
        } else {
            null
        }

        if (uris == null) {
            callback.onReceiveValue(null)
            pendingFilePathCallback = null
            pendingCameraImageUri = null
            return@registerForActivityResult
        }

        lifecycleScope.launch {
            val compressedUris = withContext(Dispatchers.IO) {
                compressImageUrisForUpload(uris)
            }

            if (compressedUris == null) {
                showToast("Foto QRIS gagal dikompresi. Silakan pilih foto lain.")
            }

            callback.onReceiveValue(compressedUris)
            pendingFilePathCallback = null
            pendingCameraImageUri = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        printerPrefs = PrinterPrefs(this)
        printerManager = BluetoothPrinterManager(this)

        ensureBluetoothPermissions()
        configureWebView()
        autoConnectDefaultPrinter()

        if (savedInstanceState == null) {
            updateCurrentUrlSnapshot(LOGIN_URL, "initial_load")
            binding.webView.loadUrl(LOGIN_URL)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun configureWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(binding.webView, true)
        }

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "${userAgentString ?: ""} HOPePOSAndroidWebView/1.0"
        }

        binding.webView.addJavascriptInterface(
            WebAppBridge(
                getCurrentUrlSnapshot = { currentPageUrlSnapshot },
                isTrustedOrigin = { isTrustedCachedOrigin() },
                onPrintReceipt = { handlePrintReceipt(it) },
                onOpenPrinterSettings = { openPrinterSettingsSafely() },
            ),
            "AndroidBridge",
        )

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                binding.webProgress.progress = newProgress
                binding.webProgress.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: WebChromeClient.FileChooserParams,
            ): Boolean {
                pendingFilePathCallback?.onReceiveValue(null)
                pendingFilePathCallback = filePathCallback

                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    pendingFileChooserParams = fileChooserParams
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    return true
                }

                launchFileChooser(fileChooserParams)
                return true
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                updateCurrentUrlSnapshot(url, "shouldOverrideUrlLoading")
                if (isTrustedUrl(url)) return false
                return runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                }.getOrDefault(false)
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                updateCurrentUrlSnapshot(url, "onPageFinished")

                if (shouldRedirectToPos(url)) {
                    view.loadUrl(POS_URL)
                    return
                }

                if (isTrustedUrl(url)) {
                    view.evaluateJavascript(
                        "window.HopeAndroidBridgeInfo={ready:true,name:'AndroidBridge',host:'$TRUSTED_HOST'};",
                        null,
                    )
                }
            }
        }
    }


    private fun launchFileChooser(fileChooserParams: WebChromeClient.FileChooserParams) {
        val cameraIntent = createImageCaptureIntent()
        val acceptTypes = fileChooserParams.acceptTypes?.joinToString(",").orEmpty().lowercase(Locale.ROOT)
        val wantsImage = acceptTypes.isBlank() || acceptTypes.contains("image") || acceptTypes.contains("jpg") || acceptTypes.contains("jpeg") || acceptTypes.contains("png")

        val contentIntent = runCatching { fileChooserParams.createIntent() }
            .getOrElse { Intent(Intent.ACTION_GET_CONTENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "image/*" } }

        val intent = if (fileChooserParams.isCaptureEnabled && wantsImage && cameraIntent != null) {
            cameraIntent
        } else {
            Intent(Intent.ACTION_CHOOSER).apply {
                putExtra(Intent.EXTRA_INTENT, contentIntent)
                if (wantsImage && cameraIntent != null) {
                    putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent))
                }
            }
        }

        runCatching { fileChooserLauncher.launch(intent) }
            .onFailure {
                Log.e(TAG, "Gagal membuka kamera/file chooser QRIS", it)
                pendingFilePathCallback?.onReceiveValue(null)
                pendingFilePathCallback = null
                pendingCameraImageUri = null
                showToast("Kamera atau file chooser tidak bisa dibuka.")
            }
    }


    private fun compressImageUrisForUpload(uris: Array<Uri>): Array<Uri>? {
        if (uris.isEmpty()) return null

        return runCatching {
            uris.map { uri -> compressSingleImageForUpload(uri) }.toTypedArray()
        }.onFailure {
            Log.e(TAG, "Gagal kompres foto QRIS sebelum upload", it)
        }.getOrNull()
    }

    private fun compressSingleImageForUpload(sourceUri: Uri): Uri {
        val originalBytes = contentResolver.openInputStream(sourceUri)?.use { input -> input.readBytes() }
            ?: error("File foto tidak bisa dibaca")

        if (originalBytes.size <= MAX_UPLOAD_IMAGE_BYTES) {
            return sourceUri
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(originalBytes, 0, originalBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return sourceUri
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_UPLOAD_IMAGE_DIMENSION)
        }

        val decodedBitmap = BitmapFactory.decodeByteArray(originalBytes, 0, originalBytes.size, decodeOptions)
            ?: error("Foto tidak bisa diproses")

        val scaledBitmap = scaleBitmapIfNeeded(decodedBitmap, MAX_UPLOAD_IMAGE_DIMENSION)
        if (scaledBitmap !== decodedBitmap) decodedBitmap.recycle()

        val rotatedBitmap = rotateBitmapIfNeeded(scaledBitmap, originalBytes)
        if (rotatedBitmap !== scaledBitmap) scaledBitmap.recycle()

        val compressedFile = File.createTempFile("qris_upload_compressed_", ".jpg", cacheDir)
        writeCompressedJpeg(rotatedBitmap, compressedFile)
        rotatedBitmap.recycle()

        return FileProvider.getUriForFile(this, "${packageName}.fileprovider", compressedFile)
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        var sampleSize = 1
        var sampledWidth = width
        var sampledHeight = height
        while (sampledWidth / 2 >= maxDimension && sampledHeight / 2 >= maxDimension) {
            sampleSize *= 2
            sampledWidth /= 2
            sampledHeight /= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= maxDimension) return bitmap

        val scale = maxDimension.toFloat() / maxSide.toFloat()
        val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    private fun writeCompressedJpeg(bitmap: Bitmap, outputFile: File) {
        var quality = INITIAL_JPEG_QUALITY

        do {
            FileOutputStream(outputFile, false).use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            }
            quality -= JPEG_QUALITY_STEP
        } while (outputFile.length() > TARGET_UPLOAD_IMAGE_BYTES && quality >= MIN_JPEG_QUALITY)
    }

    private fun rotateBitmapIfNeeded(bitmap: Bitmap, originalBytes: ByteArray): Bitmap {
        val orientation = runCatching {
            ExifInterface(originalBytes.inputStream()).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }

        if (degrees == 0f) return bitmap

        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun createImageCaptureIntent(): Intent? {
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        if (intent.resolveActivity(packageManager) == null) return null

        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val imageFile = File.createTempFile("qris_${timeStamp}_", ".jpg", externalCacheDir ?: cacheDir)
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", imageFile)
        pendingCameraImageUri = uri

        return intent.apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    private fun handlePrintReceipt(payloadRaw: String?): WebAppBridge.BridgeResult {
        Log.d(TAG, "Bridge printReceipt entered")
        val cachedUrl = currentPageUrlSnapshot
        val isTrusted = isTrustedUrl(cachedUrl)
        Log.d(TAG, "Bridge trusted origin check source=cached_url cachedUrl=$cachedUrl trusted=$isTrusted")
        if (!isTrusted) {
            return WebAppBridge.BridgeResult(false, "UNTRUSTED_ORIGIN", "Origin tidak diizinkan")
        }

        val hasPermission = printerManager.hasRequiredBluetoothPermissionsForConnect()
        Log.d(TAG, "Bridge printer precheck permission=$hasPermission")

        if (!hasPermission) {
            ensureBluetoothPermissions()
            val missing = printerManager.getMissingBluetoothPermissionErrorForConnect()
            return WebAppBridge.BridgeResult(
                false,
                missing?.first ?: "MISSING_PERMISSION",
                "Izinkan Perangkat di sekitar, lalu tekan Cetak kembali.",
            )
        }

        if (!printerManager.isBluetoothEnabled()) {
            showToast("Bluetooth mati. Aktifkan Bluetooth terlebih dahulu.")
            openBluetoothSettingsSafely()
            return WebAppBridge.BridgeResult(false, "BLUETOOTH_OFF", "Bluetooth belum aktif")
        }

        val printerMac = printerPrefs.getPrinterMac()
        Log.d(TAG, "Bridge selected printer exists=${!printerMac.isNullOrBlank()} mac=$printerMac")
        if (printerMac.isNullOrBlank()) {
            showToast("Printer belum dipilih. Silakan pilih printer.")
            openPrinterSettingsSafely()
            return WebAppBridge.BridgeResult(false, "PRINTER_NOT_SELECTED", "Printer belum dipilih")
        }

        val payload = try {
            val parsed = ReceiptPayload.fromJson(payloadRaw ?: "")
            Log.d(TAG, "Bridge payload parse result=ok items=${parsed.items.size} total=${parsed.total}")
            parsed
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Payload print invalid", e)
            return WebAppBridge.BridgeResult(false, "INVALID_PAYLOAD", e.message ?: "Payload tidak valid")
        } catch (e: JSONException) {
            Log.e(TAG, "JSON print invalid", e)
            return WebAppBridge.BridgeResult(false, "INVALID_JSON", "Format JSON receipt tidak valid")
        }

        Log.d(TAG, "Bridge mulai koneksi printer mac=$printerMac")
        val result = runBlocking {
            withContext(Dispatchers.IO) {
                runCatching {
                    val logo = logoDownloader.download(payload.logoUrl)
                    val receiptBytes = EscPosFormatter.formatReceipt(payload, logo)
                    printerManager.print(printerMac, receiptBytes)
                }
            }
        }

        return if (result.isSuccess) {
            Log.d(TAG, "Bridge write printer sukses")
            showToast("Print receipt berhasil")
            WebAppBridge.BridgeResult(true, "PRINT_OK", "Print receipt berhasil")
        } else {
            val error = result.exceptionOrNull()
            Log.e(TAG, "Bridge write printer gagal", error)
            val code = (error as? BluetoothPrinterManager.PrinterException)?.code ?: "PRINT_FAILED"
            val message = error?.message ?: "Gagal mencetak receipt"
            if (code == "MISSING_PERMISSION" || code == "MISSING_CONNECT_PERMISSION" || code == "MISSING_SCAN_PERMISSION") {
                ensureBluetoothPermissions()
            }
            WebAppBridge.BridgeResult(false, code, message)
        }
    }

    private fun autoConnectDefaultPrinter() {
        val mac = printerPrefs.getPrinterMac() ?: return
        if (!printerManager.hasRequiredBluetoothPermissionsForConnect()) return
        if (!printerManager.isBluetoothEnabled()) return

        lifecycleScope.launch {
            withContext(Dispatchers.IO) { printerManager.autoConnect(mac) }
        }
    }

    private fun openPrinterSettingsSafely() {
        val cachedUrl = currentPageUrlSnapshot
        val trusted = isTrustedUrl(cachedUrl)
        Log.d(TAG, "Bridge open settings requested source=cached_url cachedUrl=$cachedUrl trusted=$trusted")
        if (!trusted) {
            Log.w(TAG, "Membuka settings ditolak: UNTRUSTED_ORIGIN")
            return
        }
        runOnUiThread {
            runCatching {
                Log.d(TAG, "Membuka PrinterSettingsActivity")
                startActivity(Intent(this, PrinterSettingsActivity::class.java))
                Log.d(TAG, "Membuka PrinterSettingsActivity sukses")
            }.onFailure {
                Log.e(TAG, "Gagal membuka PrinterSettingsActivity", it)
            }
        }
    }

    private fun ensureBluetoothPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        // JavaScriptInterface runs off the UI thread; launch Android permission UI on main.
        runOnUiThread {
            val required = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
            val missing = required.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty() && !bluetoothPermissionRequestInProgress) {
                bluetoothPermissionRequestInProgress = true
                runCatching { permissionLauncher.launch(missing.toTypedArray()) }.onFailure {
                    bluetoothPermissionRequestInProgress = false
                    showToast("Buka pengaturan aplikasi untuk memberi izin Bluetooth.")
                }
            }
        }
    }

    private fun openBluetoothSettingsSafely() {
        runOnUiThread {
            runCatching {
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }.onFailure {
                Log.e(TAG, "Gagal membuka bluetooth settings", it)
            }
        }
    }

    private fun shouldRedirectToPos(url: String): Boolean {
        val parsed = Uri.parse(url)
        val host = parsed.host ?: return false
        val path = parsed.path ?: return false
        if (host != TRUSTED_HOST) return false
        return path.startsWith("/admin") || path.startsWith("/dashboard")
    }

    private fun isTrustedUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = Uri.parse(url)
        return uri.scheme == "https" && uri.host == TRUSTED_HOST
    }

    private fun updateCurrentUrlSnapshot(url: String?, source: String) {
        currentPageUrlSnapshot = url
        Log.d(TAG, "Update cached current url source=$source url=$url")
    }

    private fun isTrustedCachedOrigin(): Boolean {
        val cachedUrl = currentPageUrlSnapshot
        val trusted = isTrustedUrl(cachedUrl)
        Log.d(TAG, "Trusted origin check source=cached_url cachedUrl=$cachedUrl trusted=$trusted")
        return trusted
    }

    private fun showToast(message: String) {
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    override fun onDestroy() {
        printerManager.disconnect()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val LOGIN_URL = "https://hopenoodles.my.id/adm.php"
        private const val POS_URL = "https://hopenoodles.my.id/pos/index.php"
        private const val TRUSTED_HOST = "hopenoodles.my.id"
        private const val MAX_UPLOAD_IMAGE_BYTES = 2 * 1024 * 1024
        private const val TARGET_UPLOAD_IMAGE_BYTES = 1536 * 1024
        private const val MAX_UPLOAD_IMAGE_DIMENSION = 1600
        private const val INITIAL_JPEG_QUALITY = 88
        private const val MIN_JPEG_QUALITY = 52
        private const val JPEG_QUALITY_STEP = 8
    }
}
