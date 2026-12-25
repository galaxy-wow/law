package com.minglu.assistant

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.PaddleOCRConfig
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*

data class Picture(
    val bitmap: Bitmap,
    val bytes: ByteArray,
    val page: Int = 1,
    val count: Int = 1,
    val turns: Int = 0,
) {
    fun rotated(): Picture =
        copy(
            bitmap =
                Bitmap.createBitmap(
                    bitmap,
                    0,
                    0,
                    bitmap.width,
                    bitmap.height,
                    Matrix().apply { postRotate(90f) },
                    true,
                ),
            turns = (turns + 1) % 4,
        )
}

fun Bitmap.png() =
    ByteArrayOutputStream().use {
        check(compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
    }

fun Context.readPicture(uri: Uri, page: Int): Picture {
    require(uri.scheme == "content")
    val raw =
        contentResolver.openInputStream(uri)!!.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(32768)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(out.size() + n <= 18 * 1024 * 1024)
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    if (raw.take(5).toByteArray().decodeToString() == "%PDF-") {
        val temp = File.createTempFile("inbox", ".pdf", cacheDir)
        try {
            temp.writeBytes(raw)
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { doc ->
                    doc.openPage(page - 1).use { p ->
                        val scale = 2000f / maxOf(p.width, p.height)
                        val bmp =
                            Bitmap.createBitmap(
                                (p.width * scale).toInt(),
                                (p.height * scale).toInt(),
                                Bitmap.Config.ARGB_8888,
                            )
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        return Picture(bmp, bmp.png(), page, doc.pageCount)
                    }
                }
            }
        } finally {
            temp.delete()
        }
    }
    val opts =
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
    require(opts.outWidth in 1..24000 && opts.outHeight in 1..24000)
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2800) opts.inSampleSize *= 2
    opts.inJustDecodeBounds = false
    return Picture(requireNotNull(BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)), raw)
}

fun decodePage(bytes: ByteArray, turns: Int): Picture {
    val o =
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 2800) o.inSampleSize *= 2
    o.inJustDecodeBounds = false
    var pic = Picture(requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)), bytes)
    repeat(turns) { pic = pic.rotated() }
    return pic
}

interface OcrEngine {
    suspend fun read(bitmap: Bitmap): List<Line>

    suspend fun close()
}

class PaddleOcrEngine(private val app: Context) : OcrEngine {
    private var ocr: PaddleOCR? = null
    private val mutex = Mutex()

    override suspend fun read(bitmap: Bitmap) =
        mutex.withLock {
            val engine =
                ocr
                    ?: run {
                        listOf("det/inference.onnx", "rec/inference.onnx", "rec/inference.yml")
                            .forEach {
                                app.assets.open("models/$it").use { file ->
                                    check(file.available() > 0)
                                }
                            }
                        System.loadLibrary("opencv_java4")
                        PaddleOCR.create(
                                app,
                                PaddleOCRConfig(detLimitType = "max", detLimitSideLen = 960),
                            )
                            .also { ocr = it }
                    }
            engine.recognize(bitmap).results.map { result ->
                Line(
                    result.text,
                    result.box.points.map { Point(it.x / bitmap.width, it.y / bitmap.height) },
                    result.confidence,
                )
            }
        }

    override suspend fun close() =
        mutex.withLock {
            ocr?.release()
            ocr = null
        }
}
