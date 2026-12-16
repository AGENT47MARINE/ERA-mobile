package app.era.models

/**
 * Which pinned files make up a model set (reel pipeline design §6): "text", "text+vision", "text+vision+lora_reel", "asr".
 * A set is loaded as one unit and only one set is loaded at a time.
 */
object ModelSet {
    data class Spec(val model: String, val mmproj: String?, val loras: List<String>)

    fun parse(set: String): Spec? {
        val parts = set.split('+')
        return when {
            set == "asr" -> Spec("asr", "asr_mmproj", emptyList())
            parts.first() == "text" && parts.size == 1 -> Spec("text", null, emptyList())
            parts.first() == "text" && parts.getOrNull(1) == "vision" && parts.drop(2).all { it.startsWith("lora_") } ->
                Spec("text", "text_mmproj", parts.drop(2))
            set == "vault_filler" -> Spec("vault_filler", null, emptyList())
            else -> null
        }
    }
}
