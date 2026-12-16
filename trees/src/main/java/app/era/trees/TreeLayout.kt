package app.era.trees

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Where everything sits (the laptop's `layout()`; the screen and the shared picture draw the same tree): you at the
 * root, a branch for each group of dots fanning upward with the biggest in the middle, and along a branch its dots in
 * the order you met them, so the tips are the newest. A dot joined to nothing lies on the ground beside the root.
 */
object TreeLayout {
    data class P(val x: Float, val y: Float)
    data class Branch(val n: Int, val from: P, val ctrl: P, val to: P, val label: P, val size: Int)
    data class Map(val w: Float, val h: Float, val root: P, val fork: P, val branches: List<Branch>,
                   val pos: kotlin.collections.Map<Long, P>, val stems: kotlin.collections.Map<Long, P>, val loose: List<Long>)

    fun layout(dots: List<Trees.Dot>, threads: List<Trees.Thread>, w: Float = 1000f, h: Float = 620f): Map {
        val root = P(w / 2, h - 44f)
        val at = dots.associate { it.id to it.at }
        val ts = threads.filter { it.dots.size >= 2 }
        val loose = threads.filter { it.dots.size == 1 }.flatMap { it.dots }
        val pos = HashMap<Long, P>(); val stems = HashMap<Long, P>()
        val branches = ArrayList<Branch>()
        val k = ts.size
        val fork = P(root.x, root.y - if (k >= 2) 0.13f * h else 0f)
        if (k > 0) {
            val slots = (0 until k).sortedWith(compareBy({ abs(it - (k - 1) / 2.0) }, { it }))
            val order = arrayOfNulls<Trees.Thread>(k)
            ts.sortedWith(compareBy({ -it.dots.size }, { it.n })).zip(slots).forEach { (t, sl) -> order[sl] = t }
            val span = min(Math.toRadians(152.0), Math.toRadians(46.0) * (k - 1))
            val biggest = ts.maxOf { it.dots.size }
            order.forEachIndexed { i, t0 ->
                val t = t0!!
                val ang = if (k > 1) -span / 2 + span * i / (k - 1) else 0.0
                val dx = sin(ang); val dy = -cos(ang)
                val avail = min((fork.y - 80.0) / max(-dy, 1e-6), (w / 2 - 72.0) / max(abs(dx), 1e-6))
                val m = t.dots.size
                val reach = avail * (0.62 + 0.38 * min(1.0, (m - 1) / max(3.0, biggest - 1.0)))
                val bend = 0.12 * reach * (if (k == 1) 0.0 else if (ang > 0) 1.0 else if (ang < 0) -1.0 else 0.0)
                val cx = fork.x + dx * reach * 0.5 + dy * bend; val cy = fork.y + dy * reach * 0.5 - abs(dx) * abs(bend)
                val ex = fork.x + dx * reach; val ey = fork.y + dy * reach
                val ids = t.dots.sortedWith(compareBy({ at[it] ?: 0 }, { it }))
                val off = min(27.0, 0.07 * reach)
                ids.forEachIndexed { j, id ->
                    val u = 0.34 + 0.66 * (j + 1) / m
                    val x = (1 - u) * (1 - u) * fork.x + 2 * (1 - u) * u * cx + u * u * ex
                    val y = (1 - u) * (1 - u) * fork.y + 2 * (1 - u) * u * cy + u * u * ey
                    val tx = 2 * (1 - u) * (cx - fork.x) + 2 * u * (ex - cx)
                    val ty = 2 * (1 - u) * (cy - fork.y) + 2 * u * (ey - cy)
                    val ln = hypot(tx, ty).takeIf { it > 0 } ?: 1.0
                    val o = if (j == m - 1) 0.0 else if (j % 2 == 0) off else -off
                    pos[id] = P((x - ty / ln * o).toFloat(), (y + tx / ln * o).toFloat())
                    stems[id] = P(x.toFloat(), y.toFloat())
                }
                val lx = min(max(ex + dx * 16.0, 96.0), w - 96.0)
                branches += Branch(t.n, fork, P(cx.toFloat(), cy.toFloat()), P(ex.toFloat(), ey.toFloat()),
                    P(lx.toFloat(), max(22.0, ey - 24.0).toFloat()), m)
            }
        }
        loose.sortedWith(compareBy({ at[it] ?: 0 }, { it })).forEachIndexed { j, id ->
            val side = if (j % 2 == 0) 1f else -1f
            val step = min(58f, (w / 2 - 110f) / max(1f, ceil(loose.size / 2f)))
            pos[id] = P(root.x + side * (84f + step * (j / 2)), root.y + 4f)
        }
        return Map(w, h, root, fork, branches, pos, stems, loose)
    }
}
