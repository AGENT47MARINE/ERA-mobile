package app.era.android

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import app.era.trees.TreeLayout
import app.era.trees.Trees
import org.json.JSONObject
import java.io.File

/**
 * Hands a shared tree to the Android share sheet (PLAN.md §8B): text, Markdown, a picture or an `.actiontree` file.
 * ERA sends nothing itself; files are written to the app's cache and offered through its FileProvider only.
 */
object TreeShareOut {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "shared").apply { mkdirs(); listFiles()?.forEach { it.delete() } }

    fun text(ctx: Context, text: String, title: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, title)
        ctx.startActivity(Intent.createChooser(send, "Share “$title”").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun file(ctx: Context, bytes: ByteArray, name: String, mime: String, title: String) {
        val f = File(dir(ctx), name).apply { writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Share “$title”").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    fun fileName(title: String, ext: String) = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "tree" } + ext

    /** A 1080 × 1350 picture for a post: the tree drawn as on the screen, the pattern and the first steps. Built only
     *  from the bundle, so it holds exactly what the switches let leave. */
    fun picture(b: JSONObject): ByteArray {
        val w = 1080; val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(250, 248, 242))
        val ink = Color.rgb(40, 52, 44); val leaf = Color.rgb(46, 125, 80); val note = Color.rgb(196, 120, 40)
        val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 56f; isFakeBoldText = true }
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 34f }
        val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 110, 100); textSize = 28f }
        val rd = b.getJSONObject("reading")
        var y = 64f
        fun block(text: String, p: TextPaint, gap: Float = 16f) {
            val l = StaticLayout.Builder.obtain(text, 0, text.length, p, w - 128).setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(4).build()
            c.save(); c.translate(64f, y); l.draw(c); c.restore(); y += l.height + gap
        }
        block(rd.optString("title").ifBlank { b.optString("title") }, title)
        if (b.optString("purpose").isNotBlank()) block("For: " + b.optString("purpose"), small, 24f)
        // the tree, from the bundle's own dots and branches
        val dots = b.getJSONArray("dots").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { d ->
            Trees.Dot(d.getLong("n"), "", d.optString("kind"), null, "", d.optString("title"), "", "", "",
                (d.optDouble("ts", 0.0) * 1000).toLong(), "", JSONObject(), null)
        }
        val threads = b.getJSONArray("threads").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { t ->
            val ids = t.getJSONArray("dots").let { x -> (0 until x.length()).map { x.getLong(it) } }
            Trees.Thread(t.getInt("n"), t.getInt("n"), ids, t.optString("name"), emptyList(), null, null, 0, t.optString("pace"))
        }
        val inThreads = threads.flatMap { it.dots }.toSet()
        val all = threads + dots.filter { it.id !in inThreads }.mapIndexed { k, d -> Trees.Thread(threads.size + k + 1, 0, listOf(d.id), d.title, emptyList(), null, null, 0, "single") }
        val map = TreeLayout.layout(dots, all, 1000f, 620f)
        val sx = (w - 80f) / map.w; val top = y
        fun X(x: Float) = 40f + x * sx
        fun Y(v: Float) = top + v * sx
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(120, 92, 60); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        stroke.strokeWidth = 10f
        c.drawLine(X(map.root.x), Y(map.root.y), X(map.fork.x), Y(map.fork.y), stroke)
        for (br in map.branches) {
            stroke.strokeWidth = 4f + br.size
            c.drawPath(Path().apply { moveTo(X(br.from.x), Y(br.from.y)); quadTo(X(br.ctrl.x), Y(br.ctrl.y), X(br.to.x), Y(br.to.y)) }, stroke)
        }
        stroke.strokeWidth = 3f
        map.stems.forEach { (id, s) -> map.pos[id]?.let { p -> c.drawLine(X(s.x), Y(s.y), X(p.x), Y(p.y), stroke) } }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        for (d in dots) { val p = map.pos[d.id] ?: continue; fill.color = if (d.kind == "note") note else leaf; c.drawCircle(X(p.x), Y(p.y), 14f, fill) }
        fill.color = ink; c.drawCircle(X(map.root.x), Y(map.root.y), 18f, fill)
        y = Y(map.h) + 8f
        rd.optJSONArray("pattern")?.let { a -> for (i in 0 until minOf(2, a.length())) block(a.getJSONObject(i).optString("text"), body) }
        rd.optJSONArray("direction")?.let { a -> for (i in 0 until minOf(3, a.length())) if (y < h - 140) block("${i + 1}. " + a.getJSONObject(i).optString("text"), body, 10f) }
        c.drawText("${dots.size} dots · joined on a phone with ERA", 64f, h - 48f, small)
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
