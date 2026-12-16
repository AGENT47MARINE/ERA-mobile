package app.era.m0

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * ML Kit OCR on the screenshots in m0/ocr/ (push them with scripts/m0/phone-bench.ps1 -Stage ocr).
 * Writes the recognised text per image and engine to m0/ocr_out/ for scoring on the laptop,
 * and latency per image to ocr.jsonl.
 */
object OcrBench {

    suspend fun run(ctx: Context, log: (String) -> Unit) = withContext(Dispatchers.Default) {
        val inDir = File(Results.dir(ctx), "ocr")
        val outDir = File(Results.dir(ctx), "ocr_out").apply { mkdirs() }
        val images = inDir.listFiles { f -> f.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp") }
            ?.sortedBy { it.name }.orEmpty()
        if (images.isEmpty()) {
            log("No images in ${inDir.absolutePath}")
            return@withContext
        }

        val engines = listOf(
            "latin" to TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
            "devanagari" to TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()),
        )
        for ((name, client) in engines) {
            // Warm-up so the first image doesn't carry model loading time
            BitmapFactory.decodeFile(images[0].path)?.let { client.process(InputImage.fromBitmap(it, 0)).await() }

            val times = mutableListOf<Double>()
            for (f in images) {
                val bmp = BitmapFactory.decodeFile(f.path) ?: continue
                val t0 = SystemClock.elapsedRealtimeNanos()
                val res = client.process(InputImage.fromBitmap(bmp, 0)).await()
                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                times += ms
                File(outDir, "${f.nameWithoutExtension}.$name.txt").writeText(res.text)
                Results.append(
                    ctx, "ocr.jsonl", JSONObject()
                        .put("engine", name).put("image", f.name)
                        .put("w", bmp.width).put("h", bmp.height)
                        .put("ms", ms).put("chars", res.text.length).put("blocks", res.textBlocks.size)
                )
                bmp.recycle()
            }
            client.close()
            val sorted = times.sorted()
            if (sorted.isNotEmpty()) {
                log("$name: ${sorted.size} images, median ${"%.0f".format(sorted[sorted.size / 2])} ms, " +
                        "max ${"%.0f".format(sorted.last())} ms")
            }
        }
        log("OCR text written to ${outDir.absolutePath}")
    }
}
