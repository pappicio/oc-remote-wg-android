package it.pappicio.ocremote

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * OC Remote: WireGuard built in + the OC WireGuard page of the printer in a WebView.
 * The page is the same served by the daemon on the Creator 5 (port 8792): the role of the
 * user (viewer, operator, full, admin) decides what it shows, the app shows nothing of its own.
 */
class MainActivity : AppCompatActivity() {

    private data class Profile(var name: String, val conf: String)

    private class OcTunnel : Tunnel {
        override fun getName() = "ocremote"
        override fun onStateChange(newState: Tunnel.State) {}
    }

    private val bg = Color.parseColor("#121417")
    private val card = Color.parseColor("#1C1F24")
    private val line = Color.parseColor("#2C3038")
    private val txt = Color.parseColor("#E6E8EB")
    private val mut = Color.parseColor("#8B929C")
    private val acc = Color.parseColor("#3FA7FF")
    private val ok = Color.parseColor("#3ECF8E")

    private val io = Executors.newSingleThreadExecutor()
    private val tunnel = OcTunnel()
    private val backend by lazy { GoBackend(applicationContext) }

    private val profiles = mutableListOf<Profile>()
    private var currentProfile: Profile? = null
    private var connected = false
    /** connection attempt in progress; bumped on every start/cancel so a stale attempt stops itself */
    @Volatile private var attempt = 0
    private var connecting = false

    private lateinit var root: FrameLayout
    private var web: WebView? = null
    private var pending: Profile? = null

    // ------------------------------------------------------------------ launchers

    private val scanQr = registerForActivityResult(ScanContract()) { r ->
        r.contents?.let { addProfile(it) }
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { decodeImage(it) }
    }

    private val pickConf = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            val text = runCatching { contentResolver.openInputStream(it)?.bufferedReader()?.readText() }.getOrNull()
            if (text != null) addProfile(text) else toast(getString(R.string.not_wg))
        }
    }

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val p = pending
        pending = null
        if (r.resultCode == RESULT_OK && p != null) startTunnel(p) else toast(getString(R.string.vpn_denied))
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(bg) }
        setContentView(root)
        loadProfiles()
        showList()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val w = web
                when {
                    connecting -> cancelConnect()
                    w != null && w.canGoBack() -> w.goBack()
                    w != null -> showList()
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
    }

    override fun onDestroy() {
        // closing the app closes the VPN: nothing stays open behind the user's back
        if (isFinishing && connected) {
            runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ profiles

    private fun prefs() = getSharedPreferences("oc", Context.MODE_PRIVATE)

    private fun loadProfiles() {
        profiles.clear()
        val arr = runCatching { JSONArray(prefs().getString("profiles", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            profiles += Profile(o.getString("name"), o.getString("conf"))
        }
    }

    private fun saveProfiles() {
        val arr = JSONArray()
        profiles.forEach { arr.put(JSONObject().put("name", it.name).put("conf", it.conf)) }
        prefs().edit().putString("profiles", arr.toString()).apply()
    }

    private fun addProfile(text: String) {
        val conf = text.trim()
        val cfg = runCatching { Config.parse(conf.byteInputStream()) }.getOrNull()
        if (!conf.contains("[Interface]") || cfg == null) {
            toast(getString(R.string.not_wg))
            return
        }
        askName(getString(R.string.default_name)) { name ->
            profiles += Profile(name, conf)
            saveProfiles()
            showList()
        }
    }

    private fun askName(def: String, done: (String) -> Unit) {
        val e = EditText(this).apply { setText(def); setSelectAllOnFocus(true); setSingleLine() }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(e) }
        AlertDialog.Builder(this)
            .setTitle(R.string.name_title)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ -> done(e.text.toString().trim().ifEmpty { def }) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun decodeImage(uri: Uri) {
        io.execute {
            val text = runCatching {
                var bmp = contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) }!!
                val max = maxOf(bmp.width, bmp.height)
                if (max > 1600) {
                    val f = 1600f / max
                    bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt(), (bmp.height * f).toInt(), true)
                }
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                val src = RGBLuminanceSource(bmp.width, bmp.height, px)
                val hints = mapOf(
                    DecodeHintType.TRY_HARDER to true,
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
                )
                MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(src)), hints).text
            }.getOrNull()
            runOnUiThread { if (text != null) addProfile(text) else toast(getString(R.string.no_qr)) }
        }
    }

    // ------------------------------------------------------------------ VPN

    private fun connect(p: Profile) {
        val intent = VpnService.prepare(this)
        if (intent != null) {
            pending = p
            vpnPermission.launch(intent)
        } else startTunnel(p)
    }

    private fun startTunnel(p: Profile) {
        val my = ++attempt
        connecting = true
        showConnecting(p)
        io.execute {
            if (attempt != my) return@execute
            val err = runCatching {
                val cfg = Config.parse(p.conf.byteInputStream())
                backend.setState(tunnel, Tunnel.State.UP, cfg)
            }.exceptionOrNull()
            if (err != null) {
                runOnUiThread {
                    if (attempt != my) return@runOnUiThread
                    connecting = false
                    toast(getString(R.string.vpn_error, err.message ?: err.javaClass.simpleName))
                    showList()
                }
                return@execute
            }
            // the tunnel is "up" at once, but the first packets pass only after the handshake:
            // wait until the printer page answers (max ~20 s), then open it
            waitForPage(homeUrl(p)) { attempt != my }
            runOnUiThread {
                if (attempt != my) return@runOnUiThread   // cancelled meanwhile
                connecting = false
                connected = true
                currentProfile = p
                showWeb(p)
            }
        }
    }

    private fun waitForPage(base: String, cancelled: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end && !cancelled()) {
            val ok = runCatching {
                val c = URL(base + "api/me").openConnection() as HttpURLConnection
                c.connectTimeout = 1500
                c.readTimeout = 1500
                c.useCaches = false
                val code = c.responseCode
                c.disconnect()
                code in 200..499
            }.getOrDefault(false)
            if (ok) return
            Thread.sleep(500)
        }
    }

    private fun showConnecting(p: Profile) {
        web?.let { it.stopLoading(); it.destroy() }
        web = null
        root.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        col.addView(ProgressBar(this))
        col.addView(TextView(this).apply {
            text = getString(R.string.connecting, p.name)
            setTextColor(txt); textSize = 16f; gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(20))
        })
        col.addView(button(getString(R.string.cancel)) { cancelConnect() }.apply { setPadding(dp(32), 0, dp(32), 0) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** stop a connection attempt (printer off, wrong network...): VPN down, back to the list */
    private fun cancelConnect() {
        attempt++
        connecting = false
        connected = false
        currentProfile = null
        showList()
        io.execute { runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) } }
    }

    private fun disconnect() {
        io.execute {
            runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }
            runOnUiThread {
                connected = false
                currentProfile = null
                showList()
            }
        }
    }

    /** page of the printer: x.y.z.1:8792 of the VPN network written in the config (10.8.0.1 by default) */
    private fun homeUrl(p: Profile): String {
        val m = Regex("""AllowedIPs\s*=\s*(\d+)\.(\d+)\.(\d+)\.0/24""").find(p.conf)
        val net = if (m != null) "${m.groupValues[1]}.${m.groupValues[2]}.${m.groupValues[3]}" else "10.8.0"
        return "http://$net.1:8792/"
    }

    // ------------------------------------------------------------------ screens

    private fun showList() {
        web?.let { it.stopLoading(); it.destroy() }
        web = null
        root.removeAllViews()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(24))
        }
        col.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(txt); textSize = 24f; setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = getString(R.string.profiles).uppercase()
            setTextColor(mut); textSize = 12f; setPadding(0, dp(20), 0, dp(8))
        })

        if (profiles.isEmpty()) {
            col.addView(TextView(this).apply { text = getString(R.string.no_profiles); setTextColor(mut); textSize = 15f })
        } else {
            profiles.forEach { p -> col.addView(profileRow(p)) }
            col.addView(TextView(this).apply {
                text = getString(R.string.tap_hint); setTextColor(mut); textSize = 12f; setPadding(0, dp(6), 0, 0)
            })
        }

        col.addView(View(this), LinearLayout.LayoutParams(1, dp(24)))
        col.addView(button(getString(R.string.scan_qr), true) {
            scanQr.launch(ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setBeepEnabled(false)
                setOrientationLocked(false)
                setPrompt("")
            })
        })
        col.addView(button(getString(R.string.qr_image)) { pickImage.launch("image/*") })
        col.addView(button(getString(R.string.import_conf)) { pickConf.launch("*/*") })
        col.addView(button(getString(R.string.paste_conf)) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (t.isNullOrBlank()) toast(getString(R.string.not_wg)) else addProfile(t)
        })

        root.addView(ScrollView(this).apply { addView(col) })
    }

    private fun profileRow(p: Profile): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(card, line)
            isClickable = true
            setOnClickListener { connect(p) }
            setOnLongClickListener { profileMenu(p); true }
        }
        row.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (currentProfile == p) ok else mut) } },
            LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(12) })
        row.addView(TextView(this).apply {
            text = p.name; setTextColor(txt); textSize = 17f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply { text = "›"; setTextColor(acc); textSize = 22f })
        return FrameLayout(this).apply {
            setPadding(0, 0, 0, dp(10))
            addView(row)
        }
    }

    private fun profileMenu(p: Profile) {
        AlertDialog.Builder(this)
            .setTitle(p.name)
            .setItems(arrayOf<CharSequence>(getString(R.string.rename), getString(R.string.delete))) { _, which ->
                if (which == 0) askName(p.name) { p.name = it; saveProfiles(); showList() }
                else AlertDialog.Builder(this)
                    .setMessage(getString(R.string.delete_q, p.name))
                    .setPositiveButton(R.string.delete) { _, _ -> profiles.remove(p); saveProfiles(); showList() }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            .show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showWeb(p: Profile) {
        root.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
            setBackgroundColor(card)
        }
        bar.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ok) } },
            LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })
        bar.addView(TextView(this).apply { text = p.name; setTextColor(txt); textSize = 15f; setSingleLine() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val w = WebView(this)
        bar.addView(small(getString(R.string.home)) { w.loadUrl(homeUrl(p)) })
        bar.addView(small(getString(R.string.disconnect)) { disconnect() })
        col.addView(bar)

        CookieManager.getInstance().setAcceptCookie(true)
        w.setBackgroundColor(bg)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.setSupportMultipleWindows(false) // target=_blank links (Mainsail) open here, Back returns
        w.webChromeClient = WebChromeClient()        // JavaScript confirm() dialogs (cancel print, reprint)
        var retries = 0
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (url != null && url.startsWith("http")) retries = 0
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, error: WebResourceError) {
                if (req.isForMainFrame && retries < 5) {
                    // network hiccup (handshake, 4G switch): try again quietly a few times
                    retries++
                    val url = req.url.toString()
                    view.postDelayed({ if (web === view) view.loadUrl(url) }, 1500)
                    return
                }
                if (req.isForMainFrame) {
                    val html = "<html><body style='background:#121417;color:#e6e8eb;font-family:sans-serif;padding:24px'>" +
                        "<p>${getString(R.string.page_error)}</p>" +
                        "<p><a style='color:#3fa7ff' href='${homeUrl(p)}'>${getString(R.string.retry)}</a></p></body></html>"
                    view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                }
            }
        }
        col.addView(w, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(col)
        web = w
        w.loadUrl(homeUrl(p))
    }

    // ------------------------------------------------------------------ helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(10).toFloat(); setStroke(dp(1), stroke)
    }

    private fun button(label: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 16f
        setTextColor(if (primary) Color.parseColor("#04121F") else txt)
        background = rounded(if (primary) acc else Color.parseColor("#262A31"), if (primary) acc else line)
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(10) }
    }

    private fun small(label: String, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        setTextColor(txt)
        minHeight = 0; minimumHeight = 0
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = rounded(Color.parseColor("#262A31"), line)
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginStart = dp(6) }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
