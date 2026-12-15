package com.kiriko.aidetect

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.webkit.WebView
import androidx.core.content.ContextCompat
import java.io.File

/** Uygulama acikken son konumu tutar (yalnizca "plaka konum kaydi" acikken calisir). */
class GeoTracker(private val ctx: Context) : LocationListener {
    private val lm = ctx.getSystemService(LocationManager::class.java)
    @Volatile var last: Location? = null; private set
    private var running = false

    fun hasPermission() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        if (running || !hasPermission()) return
        running = true
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (!lm.isProviderEnabled(p)) continue
            lm.getLastKnownLocation(p)?.let { if (last == null || it.time > last!!.time) last = it }
            lm.requestLocationUpdates(p, 2000L, 0f, this, Looper.getMainLooper())
        }
    }

    fun stop() {
        if (!running) return
        running = false
        lm.removeUpdates(this)
    }

    /** 2 dakikadan eski konumu kullanma. */
    fun fresh(): Location? = last?.takeIf { System.currentTimeMillis() - it.time < 120_000 }

    override fun onLocationChanged(l: Location) {
        val cur = last
        // GPS varken daha kotu ag konumuyla ezme
        if (cur == null || l.provider == LocationManager.GPS_PROVIDER || l.accuracy <= cur.accuracy || l.time - cur.time > 10_000) last = l
    }

    @Deprecated("") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}

/** Plaka gecmisini haritada gosterir (OpenStreetMap, internet gerekir). */
class MapActivity : Activity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(this)
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(0xFF070D1C.toInt()); addView(web) }
        setContentView(root)
        // kenardan kenara ekranda durum/gezinme cubugunun altina girmesin
        root.setOnApplyWindowInsetsListener { v, ins ->
            val b = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(ins)
                .getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom); ins
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.setBackgroundColor(0xFF070D1C.toInt())
        val tr = L.tr
        val points = StringBuilder("[")
        val f = File(filesDir, "plaka_gecmisi.csv")
        if (f.exists()) for (line in f.readLines()) {
            val p = line.split(';')
            if (p.size < 6) continue
            val lat = p[4].toDoubleOrNull() ?: continue
            val lon = p[5].toDoubleOrNull() ?: continue
            val idx = Classes.indexOf(p[2])
            val veh = if (idx >= 0) L.cap(L.name(idx)) else p[2]
            if (points.length > 1) points.append(',')
            points.append("[$lat,$lon,\"${esc(p[1])}\",\"${esc(p[0])}\",\"${esc(veh)}\"]")
        }
        // gelistirici testi: adb ... --ez maptest true (Trabzon'da ornek nokta)
        if (intent.getBooleanExtra("demo", false) && points.length == 1) points.append("[41.0027,39.7168,\"61 TEST 61\",\"demo\",\"Test\"]")
        points.append("]")
        val noNet = org.json.JSONObject.quote(if (tr) "Harita yüklenemedi. İnternet bağlantısını kontrol edin." else "Map could not load. Check the internet connection.")
        val empty = org.json.JSONObject.quote(if (tr) "Konumlu plaka kaydı yok. Ayarlardan 'Plaka konum kaydı'nı açın." else "No plates with location yet. Turn on 'Plate location log' in settings.")
        val html = """
<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
<style>html,body,#m{height:100%;margin:0;background:#070D1C;font-family:sans-serif}
#e{position:absolute;top:40%;width:100%;text-align:center;color:#ECF1FA;padding:0 20px;box-sizing:border-box}
.pl{font:bold 15px monospace;background:#fff;color:#000;border:1px solid #000;border-left:9px solid #1446A0;padding:2px 6px;border-radius:3px}</style>
</head><body><div id="m"></div><script>
var pts=$points;
function msg(t){var d=document.createElement('div');d.id='e';d.textContent=t;document.body.innerHTML='';document.body.appendChild(d);}
if(!pts.length){msg($empty);}
else if(typeof L==='undefined'){msg($noNet);}
else{var m=L.map('m');L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'© OpenStreetMap'}).addTo(m);
var b=[];pts.forEach(function(p){b.push([p[0],p[1]]);L.marker([p[0],p[1]]).addTo(m).bindPopup('<span class="pl">'+p[2]+'</span><br>'+p[4]+'<br><small>'+p[3]+'</small>');});
m.fitBounds(b,{padding:[40,40],maxZoom:17});}
</script></body></html>"""
        web.loadDataWithBaseURL("https://kiriko.local/", html, "text/html", "utf-8", null)
    }

    private fun esc(s: String) = s.replace("\\", "").replace("\"", "").replace("<", "").replace("'", "")
}
