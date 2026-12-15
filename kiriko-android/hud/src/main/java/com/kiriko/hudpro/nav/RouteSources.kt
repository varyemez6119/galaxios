package com.kiriko.hudpro.nav

import android.content.Context
import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

/** Mini harita rotası kaynakları: GPX/KML dosyası veya sürüş kaydı. İnternet gerekmez. */
object RouteSources {

    /** GPX veya KML dosyasındaki iz/rota noktaları. */
    fun fromFile(context: Context, uri: Uri, name: String): Route {
        val pts = ArrayList<LatLon>()
        context.contentResolver.openInputStream(uri)?.use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, null)
            var inCoordinates = false
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.substringAfter(':')
                        if (tag == "trkpt" || tag == "rtept") {
                            val lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                            val lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                            if (lat != null && lon != null) pts += LatLon(lat, lon)
                        }
                        inCoordinates = tag == "coordinates"
                    }
                    XmlPullParser.TEXT -> if (inCoordinates) {
                        // KML: "lon,lat[,alt] lon,lat ..."
                        parser.text.trim().split(Regex("\\s+")).forEach { t ->
                            val c = t.split(',')
                            if (c.size >= 2) {
                                val lon = c[0].toDoubleOrNull()
                                val lat = c[1].toDoubleOrNull()
                                if (lat != null && lon != null) pts += LatLon(lat, lon)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> inCoordinates = false
                }
            }
        } ?: error("Dosya açılamadı")
        require(pts.size >= 2) { "Dosyada rota noktası yok" }
        return Route(name, pts, "Dosya")
    }
}
