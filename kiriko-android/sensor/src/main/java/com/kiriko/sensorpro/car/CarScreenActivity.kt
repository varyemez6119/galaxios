package com.kiriko.sensorpro.car

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

/**
 * Phone-side editor for the Android Auto pages: per page a name, a box layout and what
 * each box shows. Every change is saved at once and the car screen follows it live.
 */
class CarScreenActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var items: List<CarItem>
    private var pages = mutableListOf<CarPage>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = DashPaint.BACKGROUND
        items = AppCarCatalog.items(applicationContext)
        pages = CarScreenStore.load(applicationContext).toMutableList()
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(32))
            addView(label("Araç ekranı", 24f, DashPaint.TEXT, bold = true))
            addView(label("Android Auto'daki sayfalar. Her sayfa için bir düzen seç, kutulara ne gösterileceğini belirle. " +
                "Değişiklik hemen araç ekranına geçer; araçta ekrana dokunmak sonraki sayfaya geçirir.", 14f, DashPaint.MUTED)
                .apply { setPadding(0, dp(4), 0, dp(12)) })
            addView(list)
            addView(button("+ Sayfa ekle") {
                if (pages.size >= CarScreenStore.MAX_PAGES) return@button
                val first = items.map { it.id }
                pages.add(CarPage("Sayfa ${pages.size + 1}", "big4", first.take(5)))
                commit(rebuild = true)
            }.apply { tag = "add" })
            addView(button("Varsayılana dön") {
                AlertDialog.Builder(this@CarScreenActivity)
                    .setMessage("Araç ekranı sayfaları uygulamanın varsayılan haline dönsün mü?")
                    .setPositiveButton("Evet") { _, _ ->
                        CarScreenStore.reset(applicationContext)
                        pages = CarScreenStore.load(applicationContext).toMutableList()
                        build()
                    }
                    .setNegativeButton("Vazgeç", null)
                    .show()
            })
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(DashPaint.BACKGROUND)
            isFillViewport = true
            fitsSystemWindows = true   // keep clear of the status and navigation bars (edge-to-edge)
            addView(root)
        })
        build()
    }

    private fun commit(rebuild: Boolean) {
        CarScreenStore.save(applicationContext, pages.toList())
        if (rebuild) build()
    }

    private fun build() {
        list.removeAllViews()
        pages.forEachIndexed { i, pg -> list.addView(pageCard(i, pg)) }
        (list.parent as ViewGroup).findViewWithTag<View>("add")?.isEnabled = pages.size < CarScreenStore.MAX_PAGES
    }

    private fun pageCard(index: Int, pg: CarPage): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = GradientDrawable().apply { setColor(DashPaint.PANEL); cornerRadius = dp(14).toFloat() }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        }
        // Name + move / delete.
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val name = EditText(this).apply {
            setText(pg.name)
            setTextColor(DashPaint.TEXT)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(14))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val text = s?.toString()?.trim().orEmpty().ifEmpty { "Sayfa ${index + 1}" }
                    if (pages.getOrNull(index)?.name != text) { pages[index] = pages[index].copy(name = text); commit(false) }
                }
            })
        }
        head.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(small("▲", index > 0) { pages.add(index - 1, pages.removeAt(index)); commit(true) })
        head.addView(small("▼", index < pages.size - 1) { pages.add(index + 1, pages.removeAt(index)); commit(true) })
        head.addView(small("Sil", pages.size > 1) {
            AlertDialog.Builder(this).setMessage("\"${pages[index].name}\" sayfası silinsin mi?")
                .setPositiveButton("Sil") { _, _ -> pages.removeAt(index); commit(true) }
                .setNegativeButton("Vazgeç", null).show()
        })
        card.addView(head)

        // Layout choice + small picture of the boxes.
        card.addView(label("Düzen", 13f, DashPaint.MUTED).apply { setPadding(0, dp(6), 0, 0) })
        val layout = CarLayouts.of(pg.layout)
        card.addView(spinner(CarLayouts.all.map { it.label }, CarLayouts.all.indexOf(layout)) { pick ->
            val chosen = CarLayouts.all[pick]
            if (chosen.id == pages[index].layout) return@spinner
            val slots = pages[index].slots.take(chosen.size).toMutableList()
            val used = slots.toMutableSet()
            while (slots.size < chosen.size) slots.add(items.firstOrNull { it.id !in used && !it.wide }?.id.orEmpty().also { used.add(it) })
            pages[index] = pages[index].copy(layout = chosen.id, slots = slots)
            commit(true)
        })
        card.addView(LayoutPreview(this, layout.id), LinearLayout.LayoutParams(-1, dp(96)).apply { topMargin = dp(6); bottomMargin = dp(4) })

        // One picker per box.
        val labels = listOf("— Boş —") + items.map { if (it.wide) "${it.label}  ★" else it.label }
        for (slot in 0 until layout.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(label("${slot + 1}", 16f, DashPaint.CYAN, bold = true), LinearLayout.LayoutParams(dp(28), -2))
            val current = items.indexOfFirst { it.id == pg.slots.getOrNull(slot) } + 1
            row.addView(spinner(labels, current) { pick ->
                val id = if (pick == 0) "" else items[pick - 1].id
                val slots = pages[index].slots.toMutableList()
                while (slots.size <= slot) slots.add("")
                if (slots[slot] == id) return@spinner
                slots[slot] = id
                pages[index] = pages[index].copy(slots = slots)
                commit(false)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(row)
        }
        card.addView(label("★ büyük kutuda daha iyi okunur", 12f, DashPaint.MUTED).apply { setPadding(0, dp(4), 0, 0) })
        return card
    }

    // ------------------------------------------------------------------ small view helpers
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun label(text: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun small(text: String, enabled: Boolean, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        isEnabled = enabled
        minWidth = 0
        minimumWidth = dp(48)
        setOnClickListener { onClick() }
    }

    private fun spinner(values: List<String>, selected: Int, onPick: (Int) -> Unit) = Spinner(this).apply {
        adapter = ArrayAdapter(this@CarScreenActivity, android.R.layout.simple_spinner_item, values).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        setSelection(selected.coerceIn(0, values.size - 1), false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                (view as? TextView)?.setTextColor(DashPaint.TEXT)
                onPick(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    /** Little sketch of a layout with numbered boxes, in the car screen's proportions. */
    private class LayoutPreview(context: Context, private val layout: String) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }

        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            val w = minOf(width.toFloat(), h * 800f / 300f)
            val l = (width - w) / 2
            fill.color = DashPaint.BACKGROUND
            canvas.drawRoundRect(l, 0f, l + w, h, 10f, 10f, fill)
            val gap = h * 0.04f
            CarLayouts.rects(layout, l + gap, gap, l + w - gap, h - gap, gap).forEachIndexed { i, r: RectF ->
                fill.color = DashPaint.TRACK
                canvas.drawRoundRect(r, 6f, 6f, fill)
                text.color = DashPaint.CYAN
                text.textSize = minOf(r.height() * 0.5f, h * 0.24f)
                canvas.drawText("${i + 1}", r.centerX(), r.centerY() + text.textSize * 0.35f, text)
            }
        }
    }
}
