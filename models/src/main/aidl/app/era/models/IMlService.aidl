package app.era.models;

// The only door into the :ml process (SYSTEM-DESIGN.md §2.3). Stateless compute: text in, JSON or vectors out.
// Prompts carry vault values only as placeholders and masked forms; the one exception is the vault filler, which reads
// a document you added in full, and whose reply is checked by code and never logged. Frame methods arrive with the vision model.
import android.os.ParcelFileDescriptor;

interface IMlService {
    // Strict JSON matching jsonSchema, or {"error": ...}
    String generateJson(String modelId, String prompt, String jsonSchema, int maxTokens);
    // Same, with pictures/sound read through pipes (reel pipeline design §6.3). modelSet: "text+vision[+lora_x]" or "asr"
    String generateMedia(String modelSet, String prompt, String jsonSchema, int maxTokens, in ParcelFileDescriptor[] media);
    // int8, 256 dims per text, concatenated
    byte[] embed(in String[] texts);
    // {"pid":..., "loaded":..., "models":[...], "rss_mb":...}
    String status();
}
