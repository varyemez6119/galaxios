package com.sinyalpusula.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.sinyalpusula.app.TowerMarker
import com.sinyalpusula.app.model.TowerLocation
import android.content.Context
import android.graphics.drawable.GradientDrawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Overlay
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import com.sinyalpusula.app.data.CoverageSample
import com.sinyalpusula.app.data.EstimatedTower
import com.sinyalpusula.app.data.TowerEstimator
import org.osmdroid.views.overlay.Polyline
import com.sinyalpusula.app.data.Operators
import com.sinyalpusula.app.data.BestSpot
import android.graphics.DashPathEffect

/** Haritada çizilen her şey. Pusula yönü burada yok: yön değişince harita yeniden çizilmez. */
private data class MapContent(
    val towers: List<TowerMarker>,
    val myLat: Double?,
    val myLon: Double?,
    val serving: TowerLocation?,
    val taMeters: Int?,
    val coverage: List<CoverageSample>,
    val estimate: EstimatedTower?,
    val bestSpot: BestSpot?,
    val antennaAzimuth: Float?,
)

/** Harita görünümü (merkez + yakınlık). Ekran dönünce harita yeniden oluşsa da yerinde kalsın diye dışarıda tutulur. */
class MapCamera {
    var center: GeoPoint? = null
    var zoom: Double = 15.0
}

/** MapView henüz ölçülmediyse setCenter yanlış yere gider; ilk yerleşimi bekle. */
private fun MapView.moveTo(point: GeoPoint, zoom: Double? = null) {
    val go = {
        zoom?.let { controller.setZoom(it) }
        controller.setCenter(point)
    }
    if (width > 0 && height > 0) go() else addOnFirstLayoutListener { _, _, _, _, _ -> go() }
}

@Composable
fun TowerMap(
    towers: List<TowerMarker>,
    myLat: Double?,
    myLon: Double?,
    servingTower: TowerLocation?,
    taMeters: Int? = null,
    coverage: List<CoverageSample> = emptyList(),
    estimate: EstimatedTower? = null,
    bestSpot: BestSpot? = null,
    antennaAzimuth: Float? = null,
    camera: MapCamera = remember { MapCamera() },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    val mapView = remember {
        MapView(context).apply {
            // OpenStreetMap 19. seviyeye kadar iner; renkleri Kiriko'nun koyu temasına çevrilir
            setTileSource(TileSourceFactory.MAPNIK)
            overlayManager.tilesOverlay.setColorFilter(darkMapFilter())
            setBackgroundColor(K.bg.toArgb())
            overlayManager.tilesOverlay.loadingBackgroundColor = K.card.toArgb()
            overlayManager.tilesOverlay.loadingLineColor = K.border.toArgb()
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            // Parçaları ekran yoğunluğunun tamamı (3,5×) kadar büyütmek bulanıklaştırır;
            // ~%70'i yazıları okunur tutarken bir üst seviyenin keskin parçalarını yükler.
            isTilesScaledToDpi = false
            tilesScaleFactor = (context.resources.displayMetrics.density * 0.7f).coerceAtLeast(1f)
            maxZoomLevel = 19.0
            minZoomLevel = 4.0
            controller.setZoom(camera.zoom)
            camera.center?.let { moveTo(it, camera.zoom) }
        }
    }

    // Son çizilen içerik ve haritanın ilk kez ortalanıp ortalanmadığı
    val drawn = remember { arrayOfNulls<MapContent>(1) }
    val centered = remember { booleanArrayOf(camera.center != null) }

    DisposableEffect(Unit) {
        mapView.onResume()
        onDispose {
            camera.center = mapView.mapCenter as GeoPoint
            camera.zoom = mapView.zoomLevelDouble
            mapView.onPause()
            mapView.onDetach()
        }
    }

    val content = MapContent(towers, myLat, myLon, servingTower, taMeters, coverage, estimate?.takeIf { it.radiusM <= TowerEstimator.MAX_USEFUL_RADIUS_M }, bestSpot, antennaAzimuth)

    Box(modifier.clip(RoundedCornerShape(12.dp))) {
    AndroidView(
        // MapView kendi sınırlarının dışına da çizer; kırpılmazsa kaydırırken
        // üstteki kartın ve alttaki listenin üzerine taşar.
        modifier = Modifier.fillMaxSize().clipToBounds(),
        factory = { mapView },
        update = { map ->
            // Konum ya da kuleler değişmediyse (ör. sadece pusula döndü) dokunma
            if (drawn[0] == content) return@AndroidView
            drawn[0] = content

            map.overlays.forEach { (it as? Marker)?.closeInfoWindow() }
            map.overlays.clear()

            // Kapsama noktaları en altta
            if (content.coverage.isNotEmpty()) map.overlays.add(CoverageOverlay(content.coverage, context))

            val lat = content.myLat
            val lon = content.myLon
            val serving = content.serving
            val est = content.estimate
            if (est != null) {
                // Tahmini kule: turuncu kesikli güven çemberi + içi boş işaret
                val area = Polygon(map)
                area.points = Polygon.pointsAsCircle(GeoPoint(est.lat, est.lon), est.radiusM)
                area.outlinePaint.color = K.orange.toArgb()
                area.outlinePaint.strokeWidth = 3f
                area.outlinePaint.pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
                area.fillPaint.color = K.orange.copy(alpha = .07f).toArgb()
                area.setOnClickListener { _, _, _ -> false }
                map.overlays.add(area)
                val m = Marker(map)
                m.position = GeoPoint(est.lat, est.lon)
                m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                m.icon = ring(context, K.orange, 22)
                m.title = if (est.ambiguous) "OLASI KULE 1 • en uygun yer (${est.samples} ölçüm)"
                    else "TAHMİNİ KULE • ±${est.radiusM.toInt()} m (${est.samples} ölçüm)"
                m.setOnMarkerClickListener { mk, _ -> toggleInfo(mk) }
                map.overlays.add(m)
                // Ölçümler öbür yana da uyuyorsa ikinci olası yer soluk gösterilir
                if (est.altLat != null && est.altLon != null) {
                    val alt = Marker(map)
                    alt.position = GeoPoint(est.altLat, est.altLon)
                    alt.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    alt.icon = ring(context, K.orange.copy(alpha = .45f), 18)
                    alt.title = "OLASI KULE 2 • netleştirmek için farklı yönlerde ölçüm al"
                    alt.setOnMarkerClickListener { mk, _ -> toggleInfo(mk) }
                    map.overlays.add(alt)
                }
            }
            val ta = content.taMeters
            if (lat != null && lon != null && ta != null && ta > 0) {
                // Timing advance halkası: kule bu çemberin üzerinde bir yerde
                val ring = Polygon(map)
                ring.points = Polygon.pointsAsCircle(GeoPoint(lat, lon), ta.toDouble())
                ring.outlinePaint.color = K.blue.toArgb()
                ring.outlinePaint.strokeWidth = 4f
                ring.outlinePaint.pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
                ring.fillPaint.color = K.blue.copy(alpha = .06f).toArgb()
                ring.title = "Kule bu çemberin üzerinde (TA ≈ $ta m)"
                ring.setOnClickListener { p, _, _ -> if (p.isInfoWindowOpen) p.closeInfoWindow() else p.showInfoWindow(); true }
                map.overlays.add(ring)
            }
            if (lat != null && lon != null && serving != null) {
                val line = Polyline(map)
                line.setPoints(listOf(GeoPoint(lat, lon), GeoPoint(serving.lat, serving.lon)))
                line.outlinePaint.strokeWidth = 6f
                line.outlinePaint.color = K.orange.toArgb()
                map.overlays.add(line)
            }

            val az = content.antennaAzimuth
            if (serving != null && az != null) {
                // Bağlı antenin baktığı yön: kuleden 300 m'lik kesikli çizgi
                val end = GeoPoint(serving.lat, serving.lon).destinationPoint(300.0, az.toDouble())
                val beam = Polyline(map)
                beam.setPoints(listOf(GeoPoint(serving.lat, serving.lon), end))
                beam.outlinePaint.strokeWidth = 5f
                beam.outlinePaint.color = K.orange.copy(alpha = .7f).toArgb()
                beam.outlinePaint.pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
                map.overlays.add(beam)
            }
            content.bestSpot?.let { b ->
                val m = Marker(map)
                m.position = GeoPoint(b.lat, b.lon)
                m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                m.icon = ring(context, K.green, 20)
                m.title = "EN İYİ SİNYAL • ${b.dbm} dBm (${b.samples} ölçüm ortalaması)"
                m.setOnMarkerClickListener { mk, _ -> toggleInfo(mk) }
                map.overlays.add(m)
            }

            content.towers.forEach { t ->
                val m = Marker(map)
                m.position = GeoPoint(t.lat, t.lon)
                m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                val op = Operators.name(286, t.mnc)
                m.icon = when {
                    t.savedRadiusM != null -> ring(context, K.orange.copy(alpha = .8f), 16)
                    t.isServing -> dot(context, K.orange, 18)
                    !t.own -> dot(context, Color(Operators.color(t.mnc)), 11)
                    else -> dot(context, K.blue, 12)
                }
                m.title = when {
                    t.savedRadiusM != null -> "BULUNAN KULE • senin ölçümlerinden, ±${t.savedRadiusM} m"
                    t.dbm != 0 -> (if (t.isServing) "BAĞLI • " else "Komşu • ") + "${t.tech}  ${t.dbm} dBm"
                    t.isServing -> "BAĞLI KULE • ${t.tech} (aynı kulenin kayıtlı anteni)"
                    !t.own -> "${op ?: "Başka operatör"} kulesi • ${t.tech}"
                    else -> "Kayıtlı kule • ${t.tech}" + (op?.let { " · $it" } ?: "")
                }
                m.setOnMarkerClickListener { mk, _ -> toggleInfo(mk) }
                map.overlays.add(m)
            }

            if (lat != null && lon != null) {
                val me = Marker(map)
                me.position = GeoPoint(lat, lon)
                me.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                me.icon = dot(context, K.green, 14)
                me.title = "Benim konumum"
                me.setOnMarkerClickListener { mk, _ -> toggleInfo(mk) }
                map.overlays.add(me)
            }

            if (!centered[0]) {
                val focus = when {
                    lat != null && lon != null -> GeoPoint(lat, lon)
                    serving != null -> GeoPoint(serving.lat, serving.lon)
                    else -> null
                }
                if (focus != null) {
                    map.moveTo(focus)
                    centered[0] = true
                }
            }
            map.invalidate()
        }
    )
        Text(
            "© OpenStreetMap",
            color = K.muted,
            fontSize = 9.sp,
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
        )
        // Konumuma dön
        val me = if (myLat != null && myLon != null) GeoPoint(myLat, myLon) else null
        if (me != null) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .size(44.dp)
                    .background(K.card.copy(alpha = .92f), CircleShape)
                    .border(1.dp, K.border, CircleShape)
                    .clickable { mapView.controller.animateTo(me) },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.MyLocation, contentDescription = "Konumuma dön", tint = K.blue)
            }
        }
    }
}

/**
 * OSM'nin açık renkli haritasını koyulaştırır: renkleri ters çevirir, tonu 180° döndürür
 * (su mavi, park yeşil kalsın), doygunluğu ve parlaklığı düşürür.
 */
private fun darkMapFilter(): ColorMatrixColorFilter {
    val m = ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    ))
    m.postConcat(ColorMatrix(floatArrayOf(
        -0.574f, 1.430f, 0.144f, 0f, 0f,
        0.426f, 0.430f, 0.144f, 0f, 0f,
        0.426f, 1.430f, -0.856f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )))
    m.postConcat(ColorMatrix().apply { setSaturation(0.35f) })
    m.postConcat(ColorMatrix().apply { setScale(0.9f, 0.9f, 0.95f, 1f) })
    return ColorMatrixColorFilter(m)
}

/** Beyaz kenarlı renkli nokta işareti. */
private fun dot(context: Context, color: Color, sizeDp: Int): GradientDrawable {
    val px = (sizeDp * context.resources.displayMetrics.density).toInt()
    return GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color.toArgb())
        setStroke((2 * context.resources.displayMetrics.density).toInt(), android.graphics.Color.WHITE)
        setSize(px, px)
    }
}

/** İçi boş halka işaret (tahmini kule). */
private fun ring(context: Context, color: Color, sizeDp: Int): GradientDrawable {
    val d = context.resources.displayMetrics.density
    return GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(K.bg.copy(alpha = .6f).toArgb())
        setStroke((4 * d).toInt(), color.toArgb())
        setSize((sizeDp * d).toInt(), (sizeDp * d).toInt())
    }
}

/**
 * Kapsama kaydı: her ölçüm sinyal gücüne göre renkli bir nokta. Binlerce nokta olabildiği için
 * tek tek Marker yerine tek bir katmanda çizilir.
 */
private class CoverageOverlay(private val samples: List<CoverageSample>, context: Context) : Overlay() {
    private val radius = 4.5f * context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val point = Point()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = mapView.projection
        val box = proj.boundingBox
        samples.forEach { s ->
            if (s.lat < box.latSouth || s.lat > box.latNorth || s.lon < box.lonWest || s.lon > box.lonEast) return@forEach
            proj.toPixels(GeoPoint(s.lat, s.lon), point)
            paint.color = barsColor(barsOf(s.dbm)).copy(alpha = .8f).toArgb()
            canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), radius, paint)
        }
    }
}

private fun barsOf(dbm: Int) = when {
    dbm >= -85 -> 4
    dbm >= -95 -> 3
    dbm >= -105 -> 2
    dbm >= -115 -> 1
    else -> 0
}

/** Dokununca sadece bilgi balonunu aç/kapat; haritayı o noktaya kaydırma. */
private fun toggleInfo(marker: Marker): Boolean {
    if (marker.isInfoWindowShown) marker.closeInfoWindow() else marker.showInfoWindow()
    return true
}
