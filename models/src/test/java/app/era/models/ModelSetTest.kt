package app.era.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelSetTest {
    @Test fun visionSet() = assertEquals(ModelSet.Spec("text", "text_mmproj", emptyList()), ModelSet.parse("text+vision"))
    @Test fun reelSet() = assertEquals(listOf("lora_reel"), ModelSet.parse("text+vision+lora_reel")!!.loras)
    @Test fun asrSet() = assertEquals(ModelSet.Spec("asr", "asr_mmproj", emptyList()), ModelSet.parse("asr"))
    @Test fun plainText() = assertEquals(ModelSet.Spec("text", null, emptyList()), ModelSet.parse("text"))
    @Test fun unknown() = assertNull(ModelSet.parse("foo"))
}
