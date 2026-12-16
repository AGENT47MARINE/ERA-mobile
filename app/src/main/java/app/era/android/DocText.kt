package app.era.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import java.io.File

/**
 * A document's text, on the phone (SYSTEM-DESIGN.md flow F): a PDF's own text layer when it has a usable one
 * (Android 15+), otherwise each page rendered and read by ML Kit OCR; photos and scans by OCR. Nothing is sent
 * anywhere. Images and rendered pages stay in memory; nothing is written to disk.
 */
object DocText {
    private const val MAX_PAGES = 10
    private const val LONG_SIDE = 2200

    data class Result(val text: String, val pages: Int, val ocrPages: Int)

    /** The PDF needs a password (R7.1). [canOpen] is false on Android 14 and older, which can't open locked PDFs. */
    class Locked(val canOpen: Boolean, val wrongPassword: Boolean) : Exception("locked PDF")

    /** True on Android 15+ (extension 13+), where PdfRenderer takes a password. */
    val canOpenLocked: Boolean get() =
        Build.VERSION.SDK_INT >= 35 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13

    fun isPdf(file: File, mime: String) = mime == "application/pdf" || file.readHeader() == "%PDF"

    /**
     * [password] is used only to open this file, held as briefly as PdfRenderer allows (it takes a String), and never
     * stored, logged or passed on.
     */
    suspend fun extract(context: Context, file: File, mime: String, password: String? = null): Result =
        if (isPdf(file, mime)) pdf(file, password) else image(context, file)

    private fun File.readHeader(): String = inputStream().use { s -> ByteArray(4).also { s.read(it) }.toString(Charsets.ISO_8859_1) }

    private suspend fun image(context: Context, file: File): Result {
        val img = InputImage.fromFilePath(context, Uri.fromFile(file))   // honours the photo's rotation
        return Result(ocr(img), 1, 1)
    }

    @SuppressLint("NewApi")
    private fun open(fd: ParcelFileDescriptor, password: String?): PdfRenderer = try {
        if (password != null && canOpenLocked) PdfRenderer(fd, android.graphics.pdf.LoadParams.Builder().setPassword(password).build())
        else PdfRenderer(fd)
    } catch (e: SecurityException) {                       // pdfium: "password required or incorrect password"
        throw Locked(canOpenLocked, wrongPassword = password != null)
    }

    private suspend fun pdf(file: File, password: String?): Result {
        val out = StringBuilder(); var ocrPages = 0; var pages: Int
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            open(fd, password).use { r ->
                pages = r.pageCount
                for (i in 0 until minOf(r.pageCount, MAX_PAGES)) {
                    val layer = r.openPage(i).use { page -> textLayer(page) }
                    val text = if (layer != null && usable(layer)) layer else {
                        ocrPages++
                        val bmp = r.openPage(i).use { page -> render(page) }
                        try { ocr(InputImage.fromBitmap(bmp, 0)) } finally { bmp.recycle() }
                    }
                    out.append(text).append('\n')
                }
            }
        }
        return Result(out.toString(), pages, ocrPages)
    }

    /** The page's own text, where Android can give it (PdfRenderer text, Android 15 / extension 13+). */
    @SuppressLint("NewApi")
    private fun textLayer(page: PdfRenderer.Page): String? = runCatching {
        if (Build.VERSION.SDK_INT < 35 || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) < 13) return null
        page.textContents.joinToString("\n") { it.text }
    }.getOrNull()

    /** The desktop's gate, simplified: enough characters, mostly letters and digits, no broken-font marks. */
    fun usable(text: String): Boolean {
        val t = text.trim()
        if (t.length < 40 || "(cid:" in t || '\uFFFD' in t) return false
        val good = t.count { it.isLetterOrDigit() || it.isWhitespace() || it in ".,:;/-()₹%&'\"" }
        return good.toDouble() / t.length >= 0.85
    }

    private fun render(page: PdfRenderer.Page): Bitmap {
        val scale = LONG_SIDE.toFloat() / maxOf(page.width, page.height)
        val bmp = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.WHITE)   // PDF pages render onto transparent pixels
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bmp
    }

    /** Devanagari first (it reads Latin too); the Latin model when that finds almost nothing. */
    suspend fun ocr(img: InputImage): String {
        val hi = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        val first = try { hi.process(img).await().text } finally { hi.close() }
        if (first.trim().length >= 40) return first
        val en = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val second = try { en.process(img).await().text } finally { en.close() }
        return if (second.trim().length > first.trim().length) second else first
    }
}
