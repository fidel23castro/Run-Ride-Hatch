package de.runridehatch.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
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

class MainActivity : ComponentActivity() {
    @Volatile private var topInsetDp = 0


    companion object {
        /**
         * Leer = eingebaute Spielversion aus app/src/main/assets/www.
         * Mit Adresse (z. B. "https://example.org/") lädt die App das Spiel aus dem Netz:
         * Updates der Oberfläche dann ohne neue APK. Achtung: Spielstand ist pro Adresse getrennt.
         */
        const val GAME_URL = "https://fidel23castro.github.io/Run-Ride-Hatch/"
        const val ASSET_HOST = "appassets.androidplatform.net"
        const val ASSET_URL = "https://$ASSET_HOST/assets/www/index.html"
    }

    private lateinit var web: WebView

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
        web = WebView(this)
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
            .build()
        val gameHost = if (GAME_URL.isEmpty()) ASSET_HOST else Uri.parse(GAME_URL).host
        val appPrefs = getSharedPreferences("app", MODE_PRIVATE)

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == gameHost || request.url.host == ASSET_HOST) return false
                // Fremde Links im normalen Browser öffnen
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }

            // Online-Version geladen -> merken
            override fun onPageFinished(view: WebView, url: String) {
                if (GAME_URL.isNotEmpty() && url.startsWith(GAME_URL)) appPrefs.edit().putBoolean("remoteOk", true).apply()
            }

            // Online-Version nicht erreichbar (noch nie geladen / kein Netz) -> eingebaute Version zeigen
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && GAME_URL.isNotEmpty() && request.url.host != ASSET_HOST) view.loadUrl(ASSET_URL)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && response.statusCode >= 400 && request.url.host != ASSET_HOST) view.loadUrl(ASSET_URL)
            }
        }

        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl(if (GAME_URL.isEmpty()) ASSET_URL else GAME_URL)

        // Zurück-Taste: App in den Hintergrund statt schließen (Fahrt läuft weiter)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Erst Fenster oder Detailansicht im Spiel schließen
                web.evaluateJavascript("(window.rrhBack&&window.rrhBack())===true") { if (it != "true") moveTaskToBack(true) }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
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
        fun saveGame(json: String) { getSharedPreferences("game", MODE_PRIVATE).edit().putString("save", json).apply() }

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
