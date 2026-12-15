package com.kiriko.aidetect

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

data class Detection(val box: RectF, val cls: Int, val score: Float, var id: Int = 0) {
    val name: String get() = Classes.en[cls]
}

/** YOLOv8 (ONNX) nesne tespiti. Giris 1x3xSxS, cikis 1x84xN. */
enum class Backend { CPU, XNNPACK, NNAPI_FP16, NNAPI_FP32 }

class Detector(
    context: Context,
    modelAsset: String = "kiriko_vision.onnx",
    val backend: Backend = Backend.XNNPACK,
    inputSize: Int = 320, // dinamik boyutlu modelde kullanilir
) : AutoCloseable {
    var lastPreMs = 0f; var lastInferMs = 0f; var lastPostMs = 0f

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    val size: Int

    private val letterbox: Bitmap
    private val lbCanvas: Canvas
    private val pixels: IntArray
    private val input: FloatBuffer
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        val bytes = context.assets.open(modelAsset).use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // Dinamik modeli secilen boyuta sabitle (XNNPACK sabit boyut ister)
            setSymbolicDimensionValue("batch", 1)
            setSymbolicDimensionValue("height", inputSize.toLong())
            setSymbolicDimensionValue("width", inputSize.toLong())
            when (backend) {
                Backend.CPU -> setIntraOpNumThreads(4)
                Backend.XNNPACK -> {
                    // XNNPACK kendi thread havuzunu kullanir; ORT tarafini 1'de tut
                    setIntraOpNumThreads(1)
                    addConfigEntry("session.intra_op.allow_spinning", "0")
                    addXnnpack(mapOf("intra_op_num_threads" to "4"))
                }
                Backend.NNAPI_FP16 -> {
                    setIntraOpNumThreads(4)
                    addNnapi(java.util.EnumSet.of(ai.onnxruntime.providers.NNAPIFlags.USE_FP16))
                }
                Backend.NNAPI_FP32 -> {
                    setIntraOpNumThreads(4)
                    addNnapi()
                }
            }
        }
        session = env.createSession(bytes, opts)
        inputName = session.inputNames.first()
        @Suppress("UNCHECKED_CAST")
        val shape = (session.inputInfo[inputName]!!.info as ai.onnxruntime.TensorInfo).shape
        size = if (shape[2] > 0) shape[2].toInt() else inputSize
        letterbox = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        lbCanvas = Canvas(letterbox)
        pixels = IntArray(size * size)
        input = FloatBuffer.allocate(3 * size * size)
    }

    /** bmp: dik (dondurulmus) kamera karesi. Kutular bmp koordinatlarinda doner. */
    fun detect(bmp: Bitmap, conf: Float, iou: Float = 0.45f): List<Detection> {
        val t0 = System.nanoTime()
        // --- letterbox ---
        val r = min(size.toFloat() / bmp.width, size.toFloat() / bmp.height)
        val nw = bmp.width * r
        val nh = bmp.height * r
        val dx = (size - nw) / 2f
        val dy = (size - nh) / 2f
        lbCanvas.drawColor(Color.rgb(114, 114, 114))
        lbCanvas.drawBitmap(bmp, null, RectF(dx, dy, dx + nw, dy + nh), paint)
        letterbox.getPixels(pixels, 0, size, 0, 0, size, size)

        val area = size * size
        input.rewind()
        val arr = input.array()
        for (i in 0 until area) {
            val p = pixels[i]
            arr[i] = ((p shr 16) and 0xFF) / 255f
            arr[area + i] = ((p shr 8) and 0xFF) / 255f
            arr[2 * area + i] = (p and 0xFF) / 255f
        }

        val tensor = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, size.toLong(), size.toLong()))
        val dets = ArrayList<Detection>()
        val t1 = System.nanoTime()
        var t2 = t1
        tensor.use {
            session.run(mapOf(inputName to tensor)).use { out ->
                t2 = System.nanoTime()
                val o = out[0] as OnnxTensor
                val shape = o.info.shape // [1, 84, N]
                val ch = shape[1].toInt()
                val n = shape[2].toInt()
                val fb = o.floatBuffer
                val data = FloatArray(fb.remaining()).also { fb.get(it) }
                for (i in 0 until n) {
                    var best = 0f
                    var bestC = -1
                    for (c in 4 until ch) {
                        val s = data[c * n + i]
                        if (s > best) { best = s; bestC = c - 4 }
                    }
                    if (best < conf) continue
                    val map = Classes.channel
                    if (bestC < map.size) bestC = map[bestC].takeIf { it >= 0 } ?: continue
                    val cx = data[i]; val cy = data[n + i]
                    val w = data[2 * n + i]; val h = data[3 * n + i]
                    val x1 = ((cx - w / 2) - dx) / r
                    val y1 = ((cy - h / 2) - dy) / r
                    val x2 = ((cx + w / 2) - dx) / r
                    val y2 = ((cy + h / 2) - dy) / r
                    dets += Detection(
                        RectF(
                            x1.coerceIn(0f, bmp.width.toFloat()), y1.coerceIn(0f, bmp.height.toFloat()),
                            x2.coerceIn(0f, bmp.width.toFloat()), y2.coerceIn(0f, bmp.height.toFloat())
                        ), bestC, best
                    )
                }
            }
        }
        val res = nms(dets, iou)
        val t3 = System.nanoTime()
        lastPreMs = (t1 - t0) / 1e6f; lastInferMs = (t2 - t1) / 1e6f; lastPostMs = (t3 - t2) / 1e6f
        return res
    }

    private fun nms(dets: List<Detection>, thr: Float): List<Detection> {
        val sorted = dets.sortedByDescending { it.score }.toMutableList()
        val keep = ArrayList<Detection>()
        while (sorted.isNotEmpty() && keep.size < 100) {
            val d = sorted.removeAt(0)
            keep += d
            sorted.removeAll { it.cls == d.cls && iou(it.box, d.box) > thr }
        }
        return keep
    }

    override fun close() {
        session.close()
    }
}

fun iou(a: RectF, b: RectF): Float {
    val ix = max(0f, min(a.right, b.right) - max(a.left, b.left))
    val iy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
    val inter = ix * iy
    val u = a.width() * a.height() + b.width() * b.height() - inter
    return if (u <= 0f) 0f else inter / u
}

