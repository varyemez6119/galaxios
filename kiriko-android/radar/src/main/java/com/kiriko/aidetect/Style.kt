package com.kiriko.aidetect

import android.graphics.Color

object Style {
    val TEXT = Color.parseColor("#ECF1FA")
    val MUTED = Color.parseColor("#8E9BB5")
    val GREEN = Color.parseColor("#33E05A")
    val AMBER = Color.parseColor("#FFC23D")
    val RED = Color.parseColor("#FF3B3B")
    val ACCENT = Color.parseColor("#38B6FF")
    val DIVIDER = Color.parseColor("#22355A")

    private val VEHICLE = Color.parseColor("#3CFF5A")
    private val HEAVY = Color.parseColor("#FF9A1F")
    private val EMERGENCY = Color.parseColor("#2FD5FF")
    private val LIGHT = Color.parseColor("#E040FB")

    private val groups = mapOf(
        "person" to RED,
        "license plate" to Color.parseColor("#FFE14D"),
        "car" to VEHICLE, "bus" to VEHICLE, "truck" to VEHICLE, "van" to VEHICLE, "pickup truck" to VEHICLE,
        "minibus" to VEHICLE, "taxi" to Color.parseColor("#FFD000"), "motorcycle" to VEHICLE, "camper van" to VEHICLE,
        "tow truck" to VEHICLE, "tanker truck" to VEHICLE, "trailer" to VEHICLE,
        "tractor" to HEAVY, "excavator" to HEAVY, "bulldozer" to HEAVY, "wheel loader" to HEAVY,
        "crane truck" to HEAVY, "forklift" to HEAVY, "dump truck" to HEAVY, "concrete mixer truck" to HEAVY,
        "road roller" to HEAVY,
        "ambulance" to EMERGENCY, "police car" to EMERGENCY, "fire truck" to EMERGENCY,
        "bicycle" to LIGHT, "scooter" to LIGHT, "atv quad bike" to LIGHT, "horse cart" to LIGHT,
    )

    fun colorFor(name: String): Int = groups[name] ?: run {
        val h = ((name.hashCode() and 0x7fffffff) % 360).toFloat()
        Color.HSVToColor(floatArrayOf(h, 0.65f, 1f))
    }

    /** Etiket yazisi koyu mu olmali (acik renkli kutularda). */
    fun darkText(name: String): Boolean {
        val c = colorFor(name)
        val lum = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
        return lum > 160
    }

    private val icons = mapOf(
        "person" to "🧍", "car" to "🚗", "bus" to "🚌", "truck" to "🚚", "motorcycle" to "🏍",
        "bicycle" to "🚲", "van" to "🚐", "pickup truck" to "🛻", "minibus" to "🚐", "taxi" to "🚕",
        "ambulance" to "🚑", "police car" to "🚓", "fire truck" to "🚒", "tractor" to "🚜",
        "excavator" to "🏗", "bulldozer" to "🏗", "wheel loader" to "🏗", "crane truck" to "🏗",
        "forklift" to "🏗", "dump truck" to "🚛", "concrete mixer truck" to "🚛", "road roller" to "🏗",
        "atv quad bike" to "🏁", "scooter" to "🛴", "tow truck" to "🚛", "tanker truck" to "🚛",
        "trailer" to "🚛", "camper van" to "🚐", "horse cart" to "🐎", "boat" to "⛵", "train" to "🚆",
        "airplane" to "✈", "helicopter" to "🚁", "license plate" to "🔢", "traffic light" to "🚦",
        "stop sign" to "🛑", "traffic cone" to "🚧", "dog" to "🐕", "cat" to "🐈", "bird" to "🐦",
        "horse" to "🐎", "cow" to "🐄", "sheep" to "🐑", "backpack" to "🎒", "handbag" to "👜",
        "suitcase" to "🧳", "umbrella" to "☂", "bottle" to "🍾", "cup" to "☕", "cell phone" to "📱",
        "laptop" to "💻", "keyboard" to "⌨", "tv" to "📺", "chair" to "🪑", "couch" to "🛋",
        "bench" to "🪑", "potted plant" to "🪴", "book" to "📖", "clock" to "🕒",
    )

    fun iconFor(name: String) = icons[name] ?: "▪"

    fun plural(name: String): String {
        val t = name.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        return when {
            name == "person" -> "People"
            name == "ATV" -> "ATVs"
            t.endsWith("s") || t.endsWith("sh") -> t
            t.endsWith("y") && !t.endsWith("ey") -> t.dropLast(1) + "ies"
            else -> t + "s"
        }
    }
}
