package de.runridehatch.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Vordergrund-Dienst für die GPS-Fahrt.
 * Läuft weiter, wenn der Bildschirm aus ist oder die App im Hintergrund liegt.
 * Der Stand (km, Startzeit, Genauigkeit, Fehler) liegt in SharedPreferences "ride",
 * damit die Spiel-Oberfläche ihn jederzeit lesen kann – auch nach einem Neustart des Dienstes.
 */
class RideService : Service(), LocationListener {

    companion object {
        const val CHANNEL = "ride"
        const val NOTIF_ID = 1
        private const val MAX_ACC_M = 35f        // ungenauere Punkte ignorieren
        private const val MIN_STEP_KM = 0.008    // < 8 m = GPS-Rauschen
        private const val MAX_KMH = 60.0         // schneller = Sprung, nicht werten

        fun prefs(c: Context) = c.getSharedPreferences("ride", Context.MODE_PRIVATE)
        fun setErr(c: Context, msg: String) = prefs(c).edit().putString("err", msg).apply()
    }

    private lateinit var lm: LocationManager
    private var last: Location? = null
    private var km = 0.0
    private var vmax = 0.0
    private var t0 = 0L
    private var mov = 0L          // Zeit in Bewegung (ms), ohne Pausen
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateNotification()
            // jede Minute den km-Stand merken (für den Tempo-Verlauf)
            val p = prefs(this@RideService)
            val sp = p.getString("splits", "") ?: ""
            val n = if (sp.isEmpty()) 0 else sp.count { it == ',' } + 1
            if (System.currentTimeMillis() - t0 >= (n + 1) * 60_000L && n < 600) {
                p.edit().putString("splits", (if (sp.isEmpty()) "" else "$sp,") + String.format(Locale.US, "%.3f", km)).apply()
            }
            handler.postDelayed(this, 5000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = prefs(this)
        if (!p.getBoolean("active", false)) {           // Fahrt wurde schon beendet
            stopSelf()
            return START_NOT_STICKY
        }
        km = p.getString("km", "0")?.toDoubleOrNull() ?: 0.0
        t0 = p.getLong("t0", System.currentTimeMillis())
        vmax = p.getFloat("vmax", 0f).toDouble()
        mov = p.getLong("mov", 0L)

        createChannel()
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        )

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            setErr(this, "Standort nicht erlaubt – bitte in den App-Einstellungen freigeben.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "runridehatch:tour")
                .apply { acquire(8 * 60 * 60 * 1000L) }   // höchstens 8 h
        }

        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            lm.removeUpdates(this)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            setErr(this, if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) "" else "GPS ist ausgeschaltet – bitte Standort einschalten.")
        } catch (e: SecurityException) {
            setErr(this, "Standort nicht erlaubt.")
        } catch (e: IllegalArgumentException) {
            setErr(this, "Dieses Gerät hat kein GPS.")
        }

        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onLocationChanged(l: Location) {
        val p = prefs(this)
        if (!p.getBoolean("active", false)) return
        val acc = if (l.hasAccuracy()) l.accuracy else 999f
        p.edit().putFloat("acc", acc).putString("err", "").apply()
        if (p.getBoolean("paused", false)) { last = null; return }
        if (acc > MAX_ACC_M) return

        val prev = last
        if (prev != null) {
            val d = prev.distanceTo(l) / 1000.0
            if (d < MIN_STEP_KM) return
            val dtH = (l.time - prev.time) / 3_600_000.0
            if (dtH > 0 && d / dtH < MAX_KMH) {
                km += d
                val ms = l.time - prev.time
                mov += if (d / dtH < 1.5) minOf(ms, 10_000L) else ms     // Stehzeit zählt nicht
                val v = if (l.hasSpeed()) l.speed * 3.6 else d / dtH
                if (v < MAX_KMH && v > vmax) vmax = v
            }
        }
        last = l
        p.edit().putString("km", km.toString()).putFloat("vmax", vmax.toFloat()).putLong("mov", mov)
            .putFloat("lat", l.latitude.toFloat()).putFloat("lon", l.longitude.toFloat()).apply()
    }

    override fun onProviderDisabled(provider: String) {
        setErr(this, "GPS ist ausgeschaltet – bitte Standort einschalten.")
    }

    override fun onProviderEnabled(provider: String) {
        setErr(this, "")
    }

    @Deprecated("Nur für alte Android-Versionen nötig")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        if (::lm.isInitialized) lm.removeUpdates(this)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Tour-Aufzeichnung", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Zeigt die laufende Tour an"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val s = ((System.currentTimeMillis() - t0) / 1000).coerceAtLeast(0)
        val paused = prefs(this).getBoolean("paused", false)
        val time = String.format(Locale.GERMANY, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_bike)
            .setContentTitle(String.format(Locale.GERMANY, if (paused) "Pause · %.2f km" else "Tour läuft · %.2f km", km))
            .setContentText("Zeit $time · Tippen zum Öffnen")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }
}
