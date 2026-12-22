package de.runridehatch.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    @Volatile private var topInsetDp = 0


    companion object {
        /**
         * Das Spiel startet immer vom Handy: entweder die eingebaute Version (assets/www) oder eine
         * neuere, die vorher im Hintergrund von GAME_URL geladen und geprüft wurde (files/www).
         * So hängt der Start nie am Netz.
         */
        const val GAME_URL = "https://fidel23castro.github.io/Run-Ride-Hatch/"
        const val ASSET_HOST = "appassets.androidplatform.net"
        const val ASSET_URL = "https://$ASSET_HOST/assets/www/index.html"
        const val OWN_URL = "https://$ASSET_HOST/spiel/index.html"
    }

    private lateinit var web: WebView
    private val ui = Handler(Looper.getMainLooper())
    private val appPrefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private val ownFile by lazy { File(filesDir, "www/index.html") }
    @Volatile private var ready = false          // Spiel hat sich gemeldet
    @Volatile private var onRemote = false       // einmalige Übernahme alter Spielstände von der Webseite
    @Volatile private var updating = false
    private var lastUpdateCheck = 0L

    private val posLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { if (hasAnyLocation()) freshPos() else sendPos(null) }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasLocation()) startRideService()
        else RideService.setErr(this, "Standort nicht erlaubt – bitte in den App-Einstellungen freigeben.")
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true)   // Debug: chrome://inspect
        }

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF9FD6FF.toInt()) }
        web = WebView(this).apply { setBackgroundColor(0xFF9FD6FF.toInt()) }     // nie weiß, auch beim Laden
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        // Platz für Statusleiste und Navigationsleiste lassen (Android 15: randlos)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val s = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // oben randlos: das Kopfbild läuft unter die Statusleiste, die Seite bekommt den Abstand als CSS-Variable
            v.setPadding(s.left, 0, s.right, s.bottom)
            topInsetDp = (s.top / resources.displayMetrics.density).toInt()
            WindowInsetsCompat.CONSUMED
        }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        web.addJavascriptInterface(Bridge(), "Android")

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/spiel/", WebViewAssetLoader.InternalStoragePathHandler(this, File(filesDir, "www").apply { mkdirs() }))
            .build()
        val gameHost = Uri.parse(GAME_URL).host

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == gameHost || request.url.host == ASSET_HOST) return false
                // Fremde Links im normalen Browser öffnen
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }

            // Seite nicht ladbar -> eingebaute Version zeigen
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && request.url.toString() != ASSET_URL) loadBuiltIn()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && response.statusCode >= 400 && request.url.toString() != ASSET_URL) loadBuiltIn()
            }

            // Anzeige-Prozess vom System beendet (wenig Speicher) -> neu aufbauen statt leer bleiben
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                recreate()
                return true
            }
        }
        startGame()

        // Zurück-Taste: App in den Hintergrund statt schließen (Fahrt läuft weiter)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Erst Fenster oder Detailansicht im Spiel schließen
                web.evaluateJavascript("(window.rrhBack&&window.rrhBack())===true") { if (it != "true") moveTaskToBack(true) }
            }
        })
    }

    // ---- Start ----
    private fun startGame() {
        ready = false
        val saved = getSharedPreferences("game", MODE_PRIVATE).getString("save", "") ?: ""
        // Wer vor v1.5 gespielt hat: Der Spielstand liegt noch bei der Webseite. Einmal dort starten, danach nie wieder.
        onRemote = appPrefs.getBoolean("remoteOk", false) && !appPrefs.getBoolean("moved", false) && !saved.contains("\"started\":true")
        when {
            onRemote -> web.loadUrl(GAME_URL)
            ownFile.isFile && newer(appPrefs.getString("webVer", "0") ?: "0", builtInVersion()) -> web.loadUrl(OWN_URL)
            else -> web.loadUrl(ASSET_URL)
        }
        // Meldet sich das Spiel nicht, ist etwas kaputt: auf die eingebaute Version wechseln
        ui.removeCallbacksAndMessages(null)
        ui.postDelayed({ if (!ready && web.url != ASSET_URL) loadBuiltIn() }, if (onRemote) 45_000L else 12_000L)
    }

    private fun loadBuiltIn() {
        if (!onRemote) {                                   // geladene Version taugt nicht: wegwerfen
            ownFile.delete()
            appPrefs.edit().remove("webVer").apply()
        }
        onRemote = false
        web.loadUrl(ASSET_URL)
    }

    private fun builtInVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "0"

    private fun vnum(v: String) = v.split(".").fold(0L) { a, x -> a * 1000 + (x.toLongOrNull() ?: 0L) }
    private fun newer(a: String, b: String): Boolean {
        fun norm(v: String) = vnum((v.split(".") + listOf("0", "0", "0")).take(3).joinToString("."))
        return norm(a) > norm(b)
    }

    /** Neue Spielversion im Hintergrund holen, prüfen, ablegen. Aktiv wird sie beim nächsten Start. */
    private fun checkUpdate() {
        if (updating || System.currentTimeMillis() - lastUpdateCheck < 3_600_000L) return
        updating = true
        lastUpdateCheck = System.currentTimeMillis()
        thread {
            runCatching {
                val v = JSONObject(download(GAME_URL + "version.json?t=" + System.currentTimeMillis(), 10_000)).getString("v")
                if (!Regex("[0-9.]{1,12}").matches(v)) return@runCatching
                val have = if (ownFile.isFile) appPrefs.getString("webVer", "0") ?: "0" else "0"
                if (!newer(v, builtInVersion()) || !newer(v, have)) return@runCatching
                val html = download(GAME_URL + "index.html?v=" + v, 30_000_000)
                if (!html.contains("APP_VER='$v'") || !html.trimEnd().endsWith("</html>")) return@runCatching
                ownFile.parentFile?.mkdirs()
                val tmp = File(ownFile.parentFile, "neu.tmp")
                tmp.writeText(html)
                if (tmp.renameTo(ownFile)) {
                    appPrefs.edit().putString("webVer", v).apply()
                    runOnUiThread { web.evaluateJavascript("window.rrhUpdate&&rrhUpdate()", null) }
                }
            }
            updating = false
        }
    }

    private fun download(url: String, max: Int): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.useCaches = false
        try {
            if (c.responseCode != 200) throw IOException("HTTP " + c.responseCode)
            val out = ByteArrayOutputStream()
            c.inputStream.use { i ->
                val buf = ByteArray(65_536)
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) throw IOException("zu groß")
                }
            }
            return out.toString("UTF-8")
        } finally { c.disconnect() }
    }

    // ---- Ungefährer Ort fürs Wetter ----
    private fun hasAnyLocation() = hasLocation() ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun lastPos(): Location? {
        if (!hasAnyLocation()) return null
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        return lm.allProviders.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private fun freshPos() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val on = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val p = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { it in on && (it != LocationManager.GPS_PROVIDER || hasLocation()) }
        if (p == null) { sendPos(lastPos()); return }
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(p, null, ContextCompat.getMainExecutor(this)) { sendPos(it ?: lastPos()) }
            else @Suppress("DEPRECATION") lm.requestSingleUpdate(p, object : LocationListener {
                override fun onLocationChanged(l: Location) = sendPos(l)
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("alt") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }, Looper.getMainLooper())
        }.onFailure { sendPos(lastPos()) }
    }

    /** Auf 0,01 Grad gerundet (ca. 1 km), genauer verlässt der Ort die App nicht. */
    private fun sendPos(l: Location?) {
        val a = if (l == null) "null,null" else String.format(Locale.US, "%.2f,%.2f", l.latitude, l.longitude)
        runOnUiThread { web.evaluateJavascript("window.rrhPos&&rrhPos($a)", null) }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        if (ready) checkUpdate()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onPause() {
        web.onPause()
        super.onPause()
    }

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestRide() {
        val p = RideService.prefs(this)
        // Fahrt sofort als aktiv markieren, damit die Oberfläche den Zustand sieht
        if (!p.getBoolean("active", false)) {
            p.edit().putBoolean("active", true).putString("km", "0").putFloat("vmax", 0f).putString("splits", "")
                .putLong("mov", 0L).putBoolean("paused", false)
                .putLong("t0", System.currentTimeMillis()).putFloat("acc", -1f)
                .putString("err", "Suche GPS-Signal …").apply()
        }
        val need = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startRideService() else permLauncher.launch(missing.toTypedArray())
    }

    private fun startRideService() {
        ContextCompat.startForegroundService(this, Intent(this, RideService::class.java))
        askBatteryOnce()
    }

    /** Einmalig fragen, ob die App vom Akku-Sparen ausgenommen werden darf (sonst beenden manche Handys den Dienst). */
    private fun askBatteryOnce() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        if (pm.isIgnoringBatteryOptimizations(packageName) || prefs.getBoolean("askedBattery", false)) return
        prefs.edit().putBoolean("askedBattery", true).apply()
        AlertDialog.Builder(this)
            .setTitle("Akku-Optimierung")
            .setMessage("Damit die Tour auch bei ausgeschaltetem Bildschirm sicher weiter aufgezeichnet wird, nimm Run Ride Hatch bitte von der Akku-Optimierung aus: In der folgenden Liste „Alle Apps“ wählen, Run Ride Hatch suchen und „Nicht optimieren“ einstellen.")
            .setPositiveButton("Einstellen") { _, _ ->
                runCatching {
                    // Play-Store-konform: nur die Einstellungsliste öffnen, keine Sonderberechtigung
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
            .setNegativeButton("Später", null)
            .show()
    }

    /** Schnittstelle für die Spiel-Oberfläche: window.Android.* */
    inner class Bridge {
        @JavascriptInterface
        fun isNative(): Boolean = true

        @JavascriptInterface
        fun topInset(): Int = topInsetDp

        @JavascriptInterface
        fun lightBar(light: Boolean) {
            runOnUiThread { WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = light }
        }

        /** Spielstand zusätzlich im App-Speicher: gilt für die Online- und die eingebaute Version. */
        @JavascriptInterface
        fun saveGame(json: String) {
            getSharedPreferences("game", MODE_PRIVATE).edit().putString("save", json).apply()
            if (onRemote && json.contains("\"started\":true")) appPrefs.edit().putBoolean("moved", true).apply()
        }

        /** Spiel ist vollständig geladen. */
        @JavascriptInterface
        fun ready() {
            ready = true
            runOnUiThread { checkUpdate() }
        }

        /** Letzter bekannter Ort (gerundet). ok = Standort erlaubt; ohne lat kommt der Ort später über rrhPos(). */
        @JavascriptInterface
        fun getPos(): String {
            val o = JSONObject().put("ok", hasAnyLocation())
            if (hasAnyLocation()) {
                val l = lastPos()
                if (l != null && System.currentTimeMillis() - l.time < 3_600_000L)
                    o.put("lat", Math.round(l.latitude * 100) / 100.0).put("lon", Math.round(l.longitude * 100) / 100.0)
                else runOnUiThread { freshPos() }
            }
            return o.toString()
        }

        @JavascriptInterface
        fun askPos() {
            runOnUiThread { posLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
        }

        @JavascriptInterface
        fun loadGame(): String = getSharedPreferences("game", MODE_PRIVATE).getString("save", "") ?: ""

        /** Sicherung über den Teilen-Dialog weitergeben. */
        @JavascriptInterface
        fun shareText(text: String) {
            runOnUiThread {
                runCatching {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Run Ride Hatch – Sicherung")
                        .putExtra(Intent.EXTRA_TEXT, text), "Spielstand sichern"))
                }
            }
        }

        @JavascriptInterface
        fun pauseRide(on: Boolean) { RideService.prefs(this@MainActivity).edit().putBoolean("paused", on).apply() }

        @JavascriptInterface
        fun startRide() { runOnUiThread { requestRide() } }

        @JavascriptInterface
        fun stopRide(): Double {
            val p = RideService.prefs(this@MainActivity)
            val km = p.getString("km", "0")?.toDoubleOrNull() ?: 0.0
            p.edit().putBoolean("active", false).putString("km", "0").putString("err", "")
                .putLong("mov", 0L).putBoolean("paused", false)
                .remove("lat").remove("lon").apply()
            runOnUiThread { stopService(Intent(this@MainActivity, RideService::class.java)) }
            return km
        }

        @JavascriptInterface
        fun getRide(): String {
            val p = RideService.prefs(this@MainActivity)
            return JSONObject()
                .put("active", p.getBoolean("active", false))
                .put("km", p.getString("km", "0")?.toDoubleOrNull() ?: 0.0)
                .put("t0", p.getLong("t0", 0L))
                .put("mov", p.getLong("mov", 0L))
                .put("paused", p.getBoolean("paused", false))
                .put("vmax", p.getFloat("vmax", 0f).toDouble())
                .put("splits", p.getString("splits", "") ?: "")
                .put("acc", p.getFloat("acc", -1f).toDouble())
                .put("err", p.getString("err", "") ?: "")
                .put("lat", p.getFloat("lat", -999f).toDouble())
                .put("lon", p.getFloat("lon", -999f).toDouble())
                .toString()
        }
    }
}
