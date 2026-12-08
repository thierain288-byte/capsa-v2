package com.capsa.autoreader

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private lateinit var etRoomCode: EditText
    private lateinit var etServerUrl: EditText
    private lateinit var rgRole: RadioGroup
    private lateinit var rbP1: RadioButton
    private lateinit var rbP2: RadioButton
    private lateinit var rbP3: RadioButton
    private lateinit var rbInduk: RadioButton
    private lateinit var rgPlatform: RadioGroup
    private lateinit var rbAuto: RadioButton
    private lateinit var rbPkv: RadioButton
    private lateinit var rbIdn: RadioButton
    private lateinit var rgEngine: RadioGroup
    private lateinit var rbLocal: RadioButton
    private lateinit var rbServerAi: RadioButton
    private lateinit var tvAuthBadge: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button

    @Volatile
    private var activeEngineMode: String = "local"
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val msg = intent?.getStringExtra(ScreenScanService.EXTRA_STATUS_MSG) ?: return
            tvStatus.text = msg
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        requestScreenCapture()
    }

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        openIndukDialog()
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        pendingFileCallback?.onReceiveValue(uris)
        pendingFileCallback = null
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val room = currentRoomCode()
            val serverUrl = currentServerUrl()
            val slot = selectedRole()
            val platform = selectedPlatform()
            val engine = selectedEngine()

            savePrefs(room, slot, platform, serverUrl, engine)

            val svcIntent = Intent(this, ScreenScanService::class.java).apply {
                action = ScreenScanService.ACTION_START
                putExtra(ScreenScanService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenScanService.EXTRA_RESULT_DATA, result.data)
                putExtra(ScreenScanService.EXTRA_ROOM_CODE, room)
                putExtra(ScreenScanService.EXTRA_SLOT, slot)
                putExtra(ScreenScanService.EXTRA_PLATFORM, platform)
                putExtra(ScreenScanService.EXTRA_SERVER_URL, serverUrl)
                putExtra(ScreenScanService.EXTRA_SCAN_ENGINE, engine)
            }
            ContextCompat.startForegroundService(this, svcIntent)
            val engineLabel = if (engine == "local") "Lokal HP Tanpa Limit" else "AI Server"
            tvStatus.text = "Aktif di Kamar $room ($slot · $engineLabel). Silakan buka PKV / IDNPoker!"
        } else {
            Toast.makeText(this, "Izin tangkap layar dibatalkan", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun currentRoomCode(): String =
        etRoomCode.text.toString().trim().uppercase()
            .replace(Regex("[^A-Z0-9]"), "").ifEmpty { "5396" }

    private fun currentServerUrl(): String =
        etServerUrl.text.toString().trim()
            .trimEnd('/').ifEmpty { ScreenScanService.DEFAULT_BASE_URL }

    private fun selectedRole(): String = when (rgRole.checkedRadioButtonId) {
        rbP2.id -> "p2"
        rbP3.id -> "p3"
        rbInduk.id -> "induk"
        else -> "p1"
    }

    private fun selectedPlatform(): String = when (rgPlatform.checkedRadioButtonId) {
        rbPkv.id -> "pkv"
        rbIdn.id -> "idn"
        else -> "auto"
    }

    private fun selectedEngine(): String =
        if (rgEngine.checkedRadioButtonId == rbServerAi.id) "server" else "local"

    private fun savePrefs(room: String, role: String, platform: String, serverUrl: String, engine: String) {
        getSharedPreferences("capsa_prefs", MODE_PRIVATE).edit()
            .putString("room", room)
            .putString("slot", role)
            .putString("platform", platform)
            .putString("serverUrl", serverUrl)
            .putString("engine", engine)
            .apply()
    }

    private fun refreshRoleButtons() {
        val isInduk = rgRole.checkedRadioButtonId == rbInduk.id
        if (isInduk) {
            btnStart.text = "2. BUKA DISPLAY INDUK (APK TANPA LIMIT)"
            btnStop.visibility = View.GONE
        } else {
            btnStart.text = "2. MULAI BACA LAYAR OTOMATIS"
            btnStop.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1310"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }
        scroll.addView(root)

        fun label(text: String, topMarginDp: Int = 14): TextView = TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(topMarginDp)
            layoutParams = lp
        }

        root.addView(TextView(this).apply {
            text = "Capsa Susun 4 HP (APK)"
            setTextColor(Color.WHITE)
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Baca kartu PKV / IDN langsung di HP — Tanpa Limit & Tanpa Antrean"
            setTextColor(Color.parseColor("#34D399"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })

        root.addView(label("Kode Kamar (sama di semua 4 HP):", 16))
        etRoomCode = EditText(this).apply {
            setText("5396")
            hint = "Contoh: 5396"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#131F1B"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(InputFilter.LengthFilter(8))
        }
        root.addView(etRoomCode)

        root.addView(label("Pilih Peran HP ini:"))
        rbP1 = RadioButton(this).apply { id = View.generateViewId(); text = "P1"; setTextColor(Color.WHITE) }
        rbP2 = RadioButton(this).apply { id = View.generateViewId(); text = "P2"; setTextColor(Color.WHITE) }
        rbP3 = RadioButton(this).apply { id = View.generateViewId(); text = "P3"; setTextColor(Color.WHITE) }
        rbInduk = RadioButton(this).apply { id = View.generateViewId(); text = "INDUK"; setTextColor(Color.parseColor("#34D399")); setTypeface(null, Typeface.BOLD) }
        rgRole = RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(rbP1, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(rbP2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(rbP3, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(rbInduk, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
        }
        root.addView(rgRole)

        root.addView(label("Platform Game:"))
        rbAuto = RadioButton(this).apply { id = View.generateViewId(); text = "PKV+IDN"; setTextColor(Color.WHITE) }
        rbPkv = RadioButton(this).apply { id = View.generateViewId(); text = "PKV"; setTextColor(Color.WHITE) }
        rbIdn = RadioButton(this).apply { id = View.generateViewId(); text = "IDN"; setTextColor(Color.WHITE) }
        rgPlatform = RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(rbAuto, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(rbPkv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(rbIdn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(rgPlatform)

        root.addView(label("Mesin Pembaca Kartu:"))
        rbLocal = RadioButton(this).apply { id = View.generateViewId(); text = "Lokal HP (Tanpa Limit · Gratis)"; setTextColor(Color.parseColor("#34D399")); setTypeface(null, Typeface.BOLD) }
        rbServerAi = RadioButton(this).apply { id = View.generateViewId(); text = "AI Server (Cadangan)"; setTextColor(Color.WHITE) }
        rgEngine = RadioGroup(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(rbLocal)
            addView(rbServerAi)
        }
        root.addView(rgEngine)

        root.addView(label("URL Server Sinkron:"))
        etServerUrl = EditText(this).apply {
            setText(ScreenScanService.DEFAULT_BASE_URL)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setBackgroundColor(Color.parseColor("#131F1B"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        root.addView(etServerUrl)

        tvAuthBadge = TextView(this).apply {
            text = "Sesi Server: Cek..."
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(10)
            layoutParams = lp
        }
        root.addView(tvAuthBadge)

        val btnLogin = Button(this).apply {
            text = "1. LOGIN SERVER (WAJIB SEKALI)"
            setBackgroundColor(Color.parseColor("#F59E0B"))
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(null, Typeface.BOLD)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
            lp.topMargin = dp(10)
            layoutParams = lp
        }
        root.addView(btnLogin)

        btnStart = Button(this).apply {
            text = "2. MULAI BACA LAYAR OTOMATIS"
            setBackgroundColor(Color.parseColor("#10B981"))
            setTextColor(Color.parseColor("#052E16"))
            setTypeface(null, Typeface.BOLD)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
            lp.topMargin = dp(10)
            layoutParams = lp
        }
        root.addView(btnStart)

        btnStop = Button(this).apply {
            text = "BERHENTI"
            setBackgroundColor(Color.parseColor("#EF4444"))
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
            lp.topMargin = dp(10)
            layoutParams = lp
        }
        root.addView(btnStop)

        tvStatus = TextView(this).apply {
            text = "Status: Siap pakai (Lokal Tanpa Limit). Pilih P1/P2/P3 atau INDUK lalu tekan tombol hijau."
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setBackgroundColor(Color.parseColor("#131F1B"))
            setPadding(dp(14), dp(14), dp(14), dp(14))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(16)
            layoutParams = lp
        }
        root.addView(tvStatus)

        setContentView(scroll)

        val prefs = getSharedPreferences("capsa_prefs", MODE_PRIVATE)
        prefs.getString("room", null)?.let { etRoomCode.setText(it) }
        prefs.getString("serverUrl", null)?.let { etServerUrl.setText(it) }
        when (prefs.getString("slot", "p1")) {
            "p2" -> rgRole.check(rbP2.id)
            "p3" -> rgRole.check(rbP3.id)
            "induk" -> rgRole.check(rbInduk.id)
            else -> rgRole.check(rbP1.id)
        }
        when (prefs.getString("platform", "auto")) {
            "pkv" -> rgPlatform.check(rbPkv.id)
            "idn" -> rgPlatform.check(rbIdn.id)
            else -> rgPlatform.check(rbAuto.id)
        }
        when (prefs.getString("engine", "local")) {
            "server" -> rgEngine.check(rbServerAi.id)
            else -> rgEngine.check(rbLocal.id)
        }
        activeEngineMode = selectedEngine()

        rgEngine.setOnCheckedChangeListener { _, _ ->
            activeEngineMode = selectedEngine()
        }
        rgRole.setOnCheckedChangeListener { _, _ -> refreshRoleButtons() }
        refreshRoleButtons()

        btnLogin.setOnClickListener {
            openLoginDialog()
        }

        btnStart.setOnClickListener {
            val room = currentRoomCode()
            val role = selectedRole()
            val platform = selectedPlatform()
            val serverUrl = currentServerUrl()
            val engine = selectedEngine()
            savePrefs(room, role, platform, serverUrl, engine)

            if (role == "induk") {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    cameraPermLauncher.launch(Manifest.permission.CAMERA)
                } else {
                    openIndukDialog()
                }
                return@setOnClickListener
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                requestScreenCapture()
            }
        }

        btnStop.setOnClickListener {
            val stopIntent = Intent(this, ScreenScanService::class.java).apply {
                action = ScreenScanService.ACTION_STOP
            }
            startService(stopIntent)
            tvStatus.text = "Status: Dihentikan."
        }

        updateLoginBadge()
    }

    private fun updateLoginBadge() {
        val serverUrl = currentServerUrl()
        val cookie = CookieManager.getInstance().getCookie(serverUrl).orEmpty()
        val loggedIn = getSharedPreferences("capsa_prefs", MODE_PRIVATE)
            .getBoolean("serverLoggedIn", false)
        if (cookie.isNotBlank() && loggedIn) {
            tvAuthBadge.text = "Sesi Server: Tersimpan (Siap dipakai)"
            tvAuthBadge.setTextColor(Color.parseColor("#34D399"))
        } else {
            tvAuthBadge.text = "Sesi Server: Belum login — tekan tombol 1 dulu"
            tvAuthBadge.setTextColor(Color.parseColor("#FBBF24"))
        }
    }

    private fun openLoginDialog() {
        val serverUrl = currentServerUrl()
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1310"))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#131F1B"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val tvTitle = TextView(this).apply {
            text = "Login Google lalu tunggu halaman Capsa muncul..."
            setTextColor(Color.WHITE)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClose = Button(this).apply {
            text = "Tutup"
            setBackgroundColor(Color.parseColor("#10B981"))
            setTextColor(Color.parseColor("#052E16"))
            setTypeface(null, Typeface.BOLD)
            setOnClickListener {
                CookieManager.getInstance().flush()
                updateLoginBadge()
                dialog.dismiss()
            }
        }
        topBar.addView(tvTitle)
        topBar.addView(btnClose)
        box.addView(topBar)

        val webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = false

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null &&
                    url.startsWith(serverUrl) &&
                    !url.contains("__cookie_check") &&
                    !url.contains("applet-auth")
                ) {
                    cm.flush()
                    getSharedPreferences("capsa_prefs", MODE_PRIVATE)
                        .edit()
                        .putBoolean("serverLoggedIn", true)
                        .apply()
                    tvTitle.text = "Login berhasil! Tekan Tutup lalu tekan 2. MULAI."
                    updateLoginBadge()
                }
            }
        }

        box.addView(webView)
        dialog.setContentView(box)
        dialog.setOnDismissListener {
            webView.destroy()
            updateLoginBadge()
        }
        dialog.show()
        webView.loadUrl(serverUrl)
    }

    inner class AndroidScannerBridge {
        @JavascriptInterface
        fun isAvailable(): Boolean = true

        @JavascriptInterface
        fun getEngineMode(): String = activeEngineMode

        @JavascriptInterface
        fun scanBase64(base64: String, platform: String, maxCards: Int): String {
            return try {
                val clean = base64.substringAfter(",")
                val bytes = Base64.decode(clean, Base64.DEFAULT)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: return JSONObject().put("error", "Gagal membaca gambar").toString()
                val cards = try {
                    LocalCardReader.recognizeCards(
                        bmp,
                        platform,
                        maxCards.coerceIn(1, 39),
                        allowRotated = true
                    )
                } finally {
                    bmp.recycle()
                }
                val arr = JSONArray()
                cards.forEach { arr.put(it) }
                JSONObject().put("cards", arr).toString()
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "Gagal scan lokal").toString()
            }
        }
    }

    private fun openIndukDialog() {
        val serverUrl = currentServerUrl()
        val room = currentRoomCode()
        val engine = selectedEngine()
        val indukUrl = "$serverUrl/induk?room=$room&apk=1&engine=$engine"

        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1310"))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#131F1B"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val tvTitle = TextView(this).apply {
            text = "HP Induk · Kamar $room · Tanpa Limit"
            setTextColor(Color.parseColor("#34D399"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnMenu = Button(this).apply {
            text = "Pengaturan"
            setBackgroundColor(Color.parseColor("#1E293B"))
            setTextColor(Color.WHITE)
            textSize = 12f
            setOnClickListener {
                dialog.dismiss()
            }
        }
        topBar.addView(tvTitle)
        topBar.addView(btnMenu)
        box.addView(topBar)

        val webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(AndroidScannerBridge(), "AndroidScanner")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                runOnUiThread {
                    request?.grant(request.resources)
                }
            }

            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent()
                        ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    pendingFileCallback = null
                    false
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = false

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null &&
                    url.startsWith(serverUrl) &&
                    !url.contains("__cookie_check") &&
                    !url.contains("applet-auth")
                ) {
                    cm.flush()
                    getSharedPreferences("capsa_prefs", MODE_PRIVATE)
                        .edit()
                        .putBoolean("serverLoggedIn", true)
                        .apply()
                    updateLoginBadge()
                }
            }
        }

        box.addView(webView)
        dialog.setContentView(box)
        dialog.setOnDismissListener {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            webView.destroy()
            updateLoginBadge()
        }
        dialog.show()
        webView.loadUrl(indukUrl)
        tvStatus.text = "Mode Induk APK aktif (Kamar $room · Tanpa Limit)."
    }

    override fun onStart() {
        super.onStart()
        updateLoginBadge()
        val filter = IntentFilter(ScreenScanService.ACTION_STATUS_BROADCAST)
        ContextCompat.registerReceiver(
            this,
            statusReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Exception) {
        }
    }

    private fun requestScreenCapture() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
    }
}

object LocalCardReader {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private data class Candidate(
        val code: String,
        val score: Float,
        val cx: Int,
        val cy: Int
    )

    fun hasWhiteCardArea(bmp: Bitmap): Boolean {
        val stepX = max(8, bmp.width / 36)
        val stepY = max(8, bmp.height / 24)
        val yStart = (bmp.height * 0.14f).toInt()
        val yEnd = (bmp.height * 0.96f).toInt()
        var whiteSamples = 0
        var y = yStart
        while (y < yEnd) {
            var x = 0
            while (x < bmp.width) {
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                if (r > 165 && g > 165 && b > 165 && (maxC - minC) < 58) {
                    whiteSamples += 1
                    if (whiteSamples >= 10) return true
                }
                x += stepX
            }
            y += stepY
        }
        return false
    }

    fun recognizeCards(
        src: Bitmap,
        platform: String,
        maxCards: Int,
        allowRotated: Boolean = false
    ): List<String> {
        val best = scanSingleOrientation(src, platform, maxCards)
        if (best.size >= 5 || !allowRotated) {
            return best
        }
        var topList = best
        for (deg in intArrayOf(90, 270, 180)) {
            val rotated = rotateBitmap(src, deg)
            val res = try {
                scanSingleOrientation(rotated, platform, maxCards)
            } finally {
                if (rotated !== src) rotated.recycle()
            }
            if (res.size > topList.size) {
                topList = res
            }
            if (topList.size >= maxCards) break
        }
        return topList
    }

    private fun rotateBitmap(src: Bitmap, deg: Int): Bitmap {
        if (deg == 0) return src
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun runOcrSync(bmp: Bitmap): Text? {
        val latch = CountDownLatch(1)
        var textResult: Text? = null
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener {
                textResult = it
                latch.countDown()
            }
            .addOnFailureListener {
                latch.countDown()
            }
        latch.await(4, TimeUnit.SECONDS)
        return textResult
    }

    private fun normalizeRankToken(raw: String): String? {
        val clean = raw.trim().uppercase().replace(".", "").replace(",", "")
        if (clean.isEmpty() || clean.startsWith("+") || clean.startsWith("-")) return null
        return when (clean) {
            "10", "IO", "I0", "L0", "1O" -> "10"
            "A" -> "A"
            "K" -> "K"
            "Q", "O", "0" -> "Q"
            "J" -> "J"
            "9", "8", "7", "6", "5", "4", "3", "2" -> clean
            else -> null
        }
    }

    private fun isWhiteCardPixel(p: Int): Boolean {
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        return r > 150 && g > 150 && b > 150 && (maxC - minC) < 68
    }

    private fun classifyInkPixel(p: Int): Int {
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        if (r > 112 && r - g > 28 && r - b > 28) return 1 // Red (H/D)
        val lum = (r * 30 + g * 59 + b * 11) / 100
        if (lum < 142) return 2 // Black/Dark (S/C)
        if (g > r + 18 && g > b + 10 && lum < 175) return 2 // Green club (IDNPoker)
        return 0
    }

    private fun scanSingleOrientation(bmp: Bitmap, platform: String, maxCards: Int): List<String> {
        val text = runOcrSync(bmp) ?: return emptyList()
        val rawTokens = mutableListOf<Pair<String, Rect>>()

        for (block in text.textBlocks) {
            for (line in block.lines) {
                val elems = line.elements
                var idx = 0
                while (idx < elems.size) {
                    val cur = elems[idx]
                    val curBox = cur.boundingBox
                    val curTxt = cur.text.trim().uppercase()
                    if (curBox != null && (curTxt == "1" || curTxt == "I" || curTxt == "L") && idx + 1 < elems.size) {
                        val next = elems[idx + 1]
                        val nextBox = next.boundingBox
                        val nextTxt = next.text.trim().uppercase()
                        if (nextBox != null && (nextTxt == "0" || nextTxt == "O") &&
                            nextBox.left - curBox.right in -4..(curBox.height() * 0.6f).toInt()
                        ) {
                            val merged = Rect(
                                min(curBox.left, nextBox.left),
                                min(curBox.top, nextBox.top),
                                max(curBox.right, nextBox.right),
                                max(curBox.bottom, nextBox.bottom)
                            )
                            rawTokens.add("10" to merged)
                            idx += 2
                            continue
                        }
                    }
                    if (curBox != null) {
                        val rank = normalizeRankToken(curTxt)
                        if (rank != null) {
                            rawTokens.add(rank to curBox)
                        }
                    }
                    idx += 1
                }
            }
        }

        val candidates = mutableListOf<Candidate>()
        for ((rank, box) in rawTokens) {
            val bh = box.height()
            val bw = box.width()
            if (bh < 9 || bh > (bmp.height * 0.24f).toInt() || bw <= 2) continue

            // Check white card corner background & colored rank ink
            val padX0 = (box.left - 4).coerceAtLeast(0)
            val padX1 = (box.right + 4).coerceAtMost(bmp.width - 1)
            val padY0 = (box.top - 4).coerceAtLeast(0)
            val padY1 = (box.bottom + 4).coerceAtMost(bmp.height - 1)
            var whiteCnt = 0
            var totalBg = 0
            var rankRed = 0
            var rankDark = 0

            for (y in padY0..padY1) {
                for (x in padX0..padX1) {
                    val p = bmp.getPixel(x, y)
                    totalBg += 1
                    if (isWhiteCardPixel(p)) whiteCnt += 1
                    if (x in box.left..box.right && y in box.top..box.bottom) {
                        when (classifyInkPixel(p)) {
                            1 -> rankRed += 1
                            2 -> rankDark += 1
                        }
                    }
                }
            }

            if (totalBg == 0 || whiteCnt.toFloat() / totalBg < 0.28f) continue
            if (rankRed + rankDark < max(3, (bw * bh) / 28)) continue
            val rankIsRed = rankRed > rankDark

            val detected = detectSuitBelowBox(bmp, box, rankIsRed) ?: continue
            val (suit, conf) = detected
            candidates.add(Candidate(rank + suit, conf, box.centerX(), box.centerY()))
        }

        // Deduplicate spatial clusters & deck codes, preserving top-to-bottom left-to-right order
        val ordered = candidates.sortedWith(compareBy<Candidate>({ it.cy / 40 }, { it.cx }))
        val byCode = linkedMapOf<String, Candidate>()
        for (c in ordered) {
            val existing = byCode[c.code]
            if (existing == null || c.score > existing.score) {
                byCode[c.code] = c
            }
        }
        return byCode.keys.take(maxCards)
    }

    private fun detectSuitBelowBox(bmp: Bitmap, box: Rect, rankIsRed: Boolean): Pair<String, Float>? {
        val rh = max(box.height(), 12)
        val rw = max(box.width(), 10)
        val cx = box.centerX()
        val halfW = max((rh * 0.65f).toInt(), (rw * 0.60f).toInt())

        val sx0 = (cx - halfW).coerceAtLeast(0)
        val sx1 = (cx + halfW).coerceAtMost(bmp.width - 1)
        val sy0 = (box.bottom + 1).coerceAtMost(bmp.height - 1)
        val sy1 = (box.bottom + (rh * 1.45f).toInt()).coerceAtMost(bmp.height - 1)
        if (sx1 - sx0 < 5 || sy1 - sy0 < 5) return null

        // Isolate first contiguous ink band directly below rank (avoids giant center pip)
        var inkStartY = -1
        var inkEndY = -1
        var emptyStreak = 0
        var activeRows = 0

        for (y in sy0..sy1) {
            var rowInk = 0
            for (x in sx0..sx1) {
                val cls = classifyInkPixel(bmp.getPixel(x, y))
                if (cls != 0) rowInk += 1
            }
            if (rowInk >= 2) {
                if (inkStartY == -1) inkStartY = y
                inkEndY = y
                activeRows += 1
                emptyStreak = 0
            } else if (inkStartY != -1) {
                emptyStreak += 1
                if (activeRows >= 4 && emptyStreak >= 2) break
            }
        }

        if (inkStartY == -1 || inkEndY - inkStartY < 4) return null

        // Trim horizontal noise columns
        val bandW = sx1 - sx0 + 1
        val bandH = inkEndY - inkStartY + 1
        val colCounts = IntArray(bandW)
        var redCnt = 0
        var darkCnt = 0

        for (y in inkStartY..inkEndY) {
            for (x in sx0..sx1) {
                val cls = classifyInkPixel(bmp.getPixel(x, y))
                if (cls != 0) {
                    colCounts[x - sx0] += 1
                    if (cls == 1) redCnt += 1 else darkCnt += 1
                }
            }
        }

        if (redCnt + darkCnt < 8) return null
        val suitIsRed = redCnt >= darkCnt
        if (suitIsRed != rankIsRed && abs(redCnt - darkCnt) > 3) return null

        // Find tightest horizontal core around center peak column
        var peakCol = bandW / 2
        var peakVal = -1
        for (c in colCounts.indices) {
            if (colCounts[c] > peakVal) {
                peakVal = colCounts[c]
                peakCol = c
            }
        }
        var cLeft = peakCol
        var emptyCol = 0
        while (cLeft > 0) {
            cLeft -= 1
            if (colCounts[cLeft] == 0) {
                emptyCol += 1
                if (emptyCol >= 2) {
                    cLeft += 2
                    break
                }
            } else {
                emptyCol = 0
            }
        }
        var cRight = peakCol
        emptyCol = 0
        while (cRight < bandW - 1) {
            cRight += 1
            if (colCounts[cRight] == 0) {
                emptyCol += 1
                if (emptyCol >= 2) {
                    cRight -= 2
                    break
                }
            } else {
                emptyCol = 0
            }
        }
        while (cLeft < cRight && colCounts[cLeft] == 0) cLeft += 1
        while (cRight > cLeft && colCounts[cRight] == 0) cRight -= 1

        val suitW = cRight - cLeft + 1
        val suitH = bandH
        if (suitW < 5 || suitH < 5 || suitW > (rh * 1.8f).toInt()) return null

        val grid = Array(suitH) { BooleanArray(suitW) }
        val spans = FloatArray(suitH)
        val runsPerRow = IntArray(suitH)
        var totalInk = 0

        for (r in 0 until suitH) {
            val y = inkStartY + r
            var leftMost = -1
            var rightMost = -1
            var inRun = false
            var runs = 0
            for (c in 0 until suitW) {
                val x = sx0 + cLeft + c
                val on = classifyInkPixel(bmp.getPixel(x, y)) != 0
                grid[r][c] = on
                if (on) {
                    totalInk += 1
                    if (leftMost == -1) leftMost = c
                    rightMost = c
                    if (!inRun) {
                        runs += 1
                        inRun = true
                    }
                } else {
                    inRun = false
                }
            }
            runsPerRow[r] = runs
            spans[r] = if (leftMost != -1) (rightMost - leftMost + 1).toFloat() / suitW else 0f
        }

        if (totalInk < 10) return null

        fun avgSpan(fromFrac: Float, toFrac: Float): Float {
            val r0 = (fromFrac * suitH).toInt().coerceIn(0, suitH - 1)
            val r1 = (toFrac * suitH).toInt().coerceIn(r0, suitH - 1)
            var sum = 0f
            var cnt = 0
            for (r in r0..r1) {
                sum += spans[r]
                cnt += 1
            }
            return if (cnt > 0) sum / cnt else 0f
        }

        fun maxSpan(fromFrac: Float, toFrac: Float): Float {
            val r0 = (fromFrac * suitH).toInt().coerceIn(0, suitH - 1)
            val r1 = (toFrac * suitH).toInt().coerceIn(r0, suitH - 1)
            var m = 0f
            for (r in r0..r1) if (spans[r] > m) m = spans[r]
            return m
        }

        fun minSpan(fromFrac: Float, toFrac: Float): Float {
            val r0 = (fromFrac * suitH).toInt().coerceIn(0, suitH - 1)
            val r1 = (toFrac * suitH).toInt().coerceIn(r0, suitH - 1)
            var m = 2f
            for (r in r0..r1) if (spans[r] < m) m = spans[r]
            return if (m > 1.5f) 0f else m
        }

        if (suitIsRed) {
            var hasTopNotch = false
            val notchStart = (0.04f * suitH).toInt().coerceIn(0, suitH - 1)
            val notchEnd = (0.28f * suitH).toInt().coerceIn(notchStart, suitH - 1)
            for (r in notchStart..notchEnd) {
                if (runsPerRow[r] >= 2) {
                    hasTopNotch = true
                    break
                }
            }
            val topSpan = avgSpan(0.10f, 0.32f)
            val midSpan = avgSpan(0.42f, 0.58f)
            val botSpan = avgSpan(0.68f, 0.88f)

            return if (hasTopNotch || topSpan > botSpan * 1.24f || topSpan >= midSpan * 0.96f) {
                "H" to 0.95f
            } else if (midSpan > topSpan * 1.12f && midSpan > botSpan * 1.12f) {
                "D" to 0.95f
            } else if (topSpan >= botSpan) {
                "H" to 0.72f
            } else {
                "D" to 0.72f
            }
        } else {
            val topTip = avgSpan(0.05f, 0.18f)
            val upperPeak = maxSpan(0.12f, 0.28f)
            val neckMin = minSpan(0.28f, 0.44f)
            val lowerMid = maxSpan(0.45f, 0.66f)
            val pinch = upperPeak - neckMin

            var lowerMultiRun = false
            val lr0 = (0.64f * suitH).toInt().coerceIn(0, suitH - 1)
            val lr1 = (0.80f * suitH).toInt().coerceIn(lr0, suitH - 1)
            for (r in lr0..lr1) {
                if (runsPerRow[r] >= 2) {
                    lowerMultiRun = true
                    break
                }
            }

            var clubScore = 0f
            if (pinch > 0.08f) clubScore += 2.0f
            if (topTip > 0.36f) clubScore += 1.0f
            if (neckMin < lowerMid * 0.68f && upperPeak > 0.34f) clubScore += 1.5f
            if (lowerMultiRun) clubScore += 1.2f

            return if (clubScore >= 2.0f) {
                "C" to 0.9f
            } else {
                "S" to 0.9f
            }
        }
    }
}

class ScreenScanService : Service() {

    companion object {
        const val DEFAULT_BASE_URL = "https://ais-pre-cpobxuy43ggs4nnfuq3hdb-221067954590.asia-northeast1.run.app"
        const val ACTION_START = "START_SCAN"
        const val ACTION_STOP = "STOP_SCAN"
        const val ACTION_SCAN_NOW = "SCAN_NOW"
        const val ACTION_STATUS_BROADCAST = "com.capsa.autoreader.STATUS"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_ROOM_CODE = "room_code"
        const val EXTRA_SLOT = "slot"
        const val EXTRA_PLATFORM = "platform"
        const val EXTRA_SERVER_URL = "server_url"
        const val EXTRA_SCAN_ENGINE = "scan_engine"
        const val EXTRA_STATUS_MSG = "status_msg"

        private const val CHANNEL_ID = "capsa_screen_scan"
        private const val NOTIF_ID = 101
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val captureLock = Any()

    private var baseUrl = DEFAULT_BASE_URL
    private var roomCode = "5396"
    private var slot = "p1"
    private var platform = "auto"
    private var scanEngine = "local"

    private var capWidth = 720
    private var capHeight = 1280
    private var lastDisplayW = 0
    private var lastDisplayH = 0
    private var prevThumb: IntArray? = null
    private var lastScanAt = 0L
    private var lastSentSignature = ""
    private val isScanning = AtomicBoolean(false)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pollRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cleanup()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SCAN_NOW -> {
                if (!isScanning.get()) {
                    captureAndSendFrame(force = true)
                }
                return START_STICKY
            }
            ACTION_START -> {
                roomCode = intent.getStringExtra(EXTRA_ROOM_CODE) ?: "5396"
                slot = intent.getStringExtra(EXTRA_SLOT) ?: "p1"
                platform = intent.getStringExtra(EXTRA_PLATFORM) ?: "auto"
                scanEngine = intent.getStringExtra(EXTRA_SCAN_ENGINE) ?: "local"
                baseUrl = (intent.getStringExtra(EXTRA_SERVER_URL) ?: DEFAULT_BASE_URL).trimEnd('/')

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                try {
                    val modeLabel = if (scanEngine == "local") "Lokal Tanpa Limit" else "AI Server"
                    startForegroundWithNotif("Aktif ($modeLabel): Kamar $roomCode ($slot)")
                    initMediaProjection(resultCode, resultData)
                } catch (e: Exception) {
                    updateStatus("Error izin layar: ${e.message ?: "Gagal memulai"}")
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncDisplayRotationSize()
    }

    private fun startForegroundWithNotif(contentText: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Capsa Auto Screen Reader",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }

        val notif = buildNotification(contentText)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgType)
    }

    private fun buildNotification(text: String): Notification {
        val scanNowIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ScreenScanService::class.java).apply { action = ACTION_SCAN_NOW },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, ScreenScanService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Capsa 4HP · $slot ($roomCode)")
            .setContentText(text)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_search, "Scan Sekarang", scanNowIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    private fun updateStatus(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
        sendBroadcast(Intent(ACTION_STATUS_BROADCAST).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATUS_MSG, text)
        })
    }

    private fun computeScaledSize(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        lastDisplayW = metrics.widthPixels
        lastDisplayH = metrics.heightPixels
        val scale = minOf(1f, 1280f / maxOf(metrics.widthPixels, metrics.heightPixels).toFloat())
        val w = (metrics.widthPixels * scale).toInt().coerceAtLeast(360)
        val h = (metrics.heightPixels * scale).toInt().coerceAtLeast(360)
        return w to h
    }

    private fun syncDisplayRotationSize() {
        val metrics = resources.displayMetrics
        if (metrics.widthPixels == lastDisplayW && metrics.heightPixels == lastDisplayH) return
        val vd = virtualDisplay ?: return
        synchronized(captureLock) {
            val (w, h) = computeScaledSize()
            capWidth = w
            capHeight = h
            val oldReader = imageReader
            val newReader = ImageReader.newInstance(capWidth, capHeight, PixelFormat.RGBA_8888, 2)
            imageReader = newReader
            vd.setSurface(newReader.surface)
            vd.resize(capWidth, capHeight, metrics.densityDpi)
            oldReader?.close()
            prevThumb = null
        }
        mainHandler.postDelayed({
            if (!isScanning.get()) captureAndSendFrame(force = false)
        }, 1400L)
    }

    private fun initMediaProjection(resultCode: Int, data: Intent) {
        cleanup()
        val (w, h) = computeScaledSize()
        capWidth = w
        capHeight = h

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp: MediaProjection? = mpm.getMediaProjection(resultCode, data)
        if (mp == null) {
            stopSelf()
            return
        }
        mediaProjection = mp

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                cleanup()
                stopSelf()
            }
        }, mainHandler)

        val reader = ImageReader.newInstance(capWidth, capHeight, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        virtualDisplay = mp.createVirtualDisplay(
            "CapsaAutoCapture",
            capWidth,
            capHeight,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )

        startPolling()
        mainHandler.postDelayed({
            if (!isScanning.get()) captureAndSendFrame(force = false)
        }, 2000L)
    }

    private fun startPolling() {
        val r = object : Runnable {
            override fun run() {
                if (imageReader == null) return
                syncDisplayRotationSize()
                val minGap = if (scanEngine == "local") 1800L else 4200L
                if (!isScanning.get() && System.currentTimeMillis() - lastScanAt >= minGap) {
                    checkFrameChange()
                }
                mainHandler.postDelayed(this, 1200L)
            }
        }
        pollRunnable = r
        mainHandler.postDelayed(r, 1200L)
    }

    private fun acquireLatestBitmap(): Bitmap? {
        synchronized(captureLock) {
            val image = imageReader?.acquireLatestImage() ?: return null
            return try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * capWidth
                val fullBitmap = Bitmap.createBitmap(
                    capWidth + rowPadding / pixelStride,
                    capHeight,
                    Bitmap.Config.ARGB_8888
                )
                fullBitmap.copyPixelsFromBuffer(buffer)
                if (rowPadding == 0) {
                    fullBitmap
                } else {
                    val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, capWidth, capHeight)
                    fullBitmap.recycle()
                    cropped
                }
            } catch (_: Exception) {
                null
            } finally {
                image.close()
            }
        }
    }

    private fun checkFrameChange() {
        val bmp = acquireLatestBitmap() ?: return
        val hasCards = LocalCardReader.hasWhiteCardArea(bmp)
        val thumb = Bitmap.createScaledBitmap(bmp, 32, 18, false)
        bmp.recycle()

        val pixels = IntArray(32 * 18)
        thumb.getPixels(pixels, 0, 32, 0, 0, 32, 18)
        thumb.recycle()

        val prev = prevThumb
        prevThumb = pixels
        if (prev == null || !hasCards) return

        // Ignore top 3 rows (marquee scrolling banner on PKV Games)
        var diffSum = 0L
        val startIdx = 32 * 3
        for (i in startIdx until pixels.size) {
            val c1 = pixels[i]
            val c2 = prev[i]
            diffSum += abs(((c1 shr 16) and 0xFF) - ((c2 shr 16) and 0xFF))
            diffSum += abs(((c1 shr 8) and 0xFF) - ((c2 shr 8) and 0xFF))
            diffSum += abs((c1 and 0xFF) - (c2 and 0xFF))
        }
        val avgDiff = diffSum.toDouble() / ((pixels.size - startIdx) * 3)

        if (avgDiff > 4.0) {
            mainHandler.postDelayed({
                if (!isScanning.get()) captureAndSendFrame(force = false)
            }, 350L)
        }
    }

    private fun captureAndSendFrame(force: Boolean) {
        val bmp = acquireLatestBitmap() ?: return
        if (!isScanning.compareAndSet(false, true)) {
            bmp.recycle()
            return
        }
        lastScanAt = System.currentTimeMillis()
        updateStatus(if (scanEngine == "local") "Membaca lokal ($slot)..." else "Membaca AI ($slot)...")

        worker.execute {
            try {
                val cards = if (scanEngine == "local") {
                    try {
                        LocalCardReader.recognizeCards(bmp, platform, 13, allowRotated = true)
                    } finally {
                        bmp.recycle()
                    }
                } else {
                    val base64 = try {
                        val out = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    } finally {
                        bmp.recycle()
                    }
                    callScanCardsApi(base64)
                }

                if (cards.isNotEmpty()) {
                    val sig = cards.joinToString(",")
                    if (force || sig != lastSentSignature) {
                        lastSentSignature = sig
                        pushCardsToRoom(cards)
                    }
                    mainHandler.post {
                        val tag = if (scanEngine == "local") "Lokal · Tanpa Limit" else "AI Server"
                        updateStatus("Terkirim ${cards.size}/13 ke Induk ($roomCode · $tag): ${cards.joinToString(" ")}")
                    }
                } else {
                    mainHandler.post {
                        updateStatus("Menunggu kartu di layar ($slot · Tanpa Limit)")
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    updateStatus("Error: ${e.message ?: "Gagal koneksi"}")
                }
            } finally {
                isScanning.set(false)
            }
        }
    }

    private fun callScanCardsApi(base64: String): List<String> {
        val conn = (URL("$baseUrl/api/scan-cards").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            val cookie = CookieManager.getInstance().getCookie(baseUrl)
            if (!cookie.isNullOrBlank()) {
                setRequestProperty("Cookie", cookie)
            }
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 30000
            doOutput = true
        }

        val body = JSONObject().apply {
            put("imageBase64", base64)
            put("mimeType", "image/jpeg")
            put("mode", "cepat")
            put("targetCount", 13)
            put("gamePlatform", platform)
        }

        OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }

        val code = conn.responseCode
        if (code in 300..399) {
            conn.disconnect()
            throw RuntimeException("Server butuh login! Buka APK lalu tekan '1. LOGIN SERVER' dulu.")
        }
        val stream = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?: throw RuntimeException("HTTP $code")
        var latestCards = emptyList<String>()
        BufferedReader(InputStreamReader(stream)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line?.trim().orEmpty()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith("<")) {
                    throw RuntimeException("Belum login server! Tekan '1. LOGIN SERVER' di APK.")
                }
                val obj = JSONObject(trimmed)
                if (obj.has("error")) {
                    throw RuntimeException(obj.getString("error"))
                }
                val arr = obj.optJSONArray("cards")
                if (arr != null) {
                    val list = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        list.add(arr.getString(i))
                    }
                    if (list.isNotEmpty()) latestCards = list
                }
            }
        }
        conn.disconnect()
        return latestCards.take(13)
    }

    private fun pushCardsToRoom(cards: List<String>) {
        val conn = (URL("$baseUrl/api/room/$roomCode/action").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            val cookie = CookieManager.getInstance().getCookie(baseUrl)
            if (!cookie.isNullOrBlank()) {
                setRequestProperty("Cookie", cookie)
            }
            instanceFollowRedirects = false
            connectTimeout = 10000
            readTimeout = 10000
            doOutput = true
        }

        val body = JSONObject().apply {
            put("type", "slot:set")
            put("slot", slot)
            put("cards", JSONArray(cards))
        }

        OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
        val code = conn.responseCode
        conn.disconnect()
        if (code in 300..399) {
            throw RuntimeException("Kirim kamar ditolak! Tekan '1. LOGIN SERVER' di APK.")
        }
        if (code !in 200..299) {
            throw RuntimeException("Gagal kirim ke kamar (HTTP $code).")
        }
    }

    private fun cleanup() {
        pollRunnable?.let { mainHandler.removeCallbacks(it) }
        pollRunnable = null
        synchronized(captureLock) {
            virtualDisplay?.release()
            virtualDisplay = null
            imageReader?.close()
            imageReader = null
        }
        mediaProjection?.stop()
        mediaProjection = null
    }

    override fun onDestroy() {
        cleanup()
        worker.shutdownNow()
        super.onDestroy()
    }
}
