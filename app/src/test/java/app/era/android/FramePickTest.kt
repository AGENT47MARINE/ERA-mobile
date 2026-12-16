package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Test

class FramePickTest {
    @Test fun identicalFramesGiveOne() = assertEquals(listOf(0), FramePick.pick(List(10) { 0x0F0F0F0F0F0F0F0FL }, List(10) { false }))

    @Test fun distinctFramesCappedAtFour() {
        // each hash differs from every other in many bits
        val hashes = List(10) { i -> java.util.Random(i.toLong() * 7919).nextLong() }
        assertEquals(4, FramePick.pick(hashes, List(10) { false }).size)
    }

    @Test fun ocrChangePreferred() {
        // frames 1 and 2 are equally far from frame 0 (16 bits each, and far from each other); only frame 2's text changed
        val h0 = 0L
        val h1 = 0xFFFFL
        val h2 = 0xFFFFL shl 32
        assertEquals(listOf(0, 2), FramePick.pick(listOf(h0, h1, h2), listOf(false, false, true), max = 2))
    }

    @Test fun dHashStableUnderBrightness() {
        val w = 36; val h = 32
        val luma = IntArray(w * h) { i -> ((i % w) * 7 + (i / w) * 3) % 200 }
        val brighter = IntArray(luma.size) { luma[it] + 20 }
        assertEquals(FramePick.dHash(luma, w, h), FramePick.dHash(brighter, w, h))
    }
}
