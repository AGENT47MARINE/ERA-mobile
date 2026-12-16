# third_party

Source code ERA builds into the APK. Nothing here is downloaded at build time; a version changes only on purpose.

| Library | Version | Commit | Licence | Used for |
|---|---|---|---|---|
| llama.cpp (ggml-org/llama.cpp) | release b13235 | 6790357d4f99d81e3ead72b4e7f64e33467d6066 | MIT (llama.cpp/LICENSE) | the text and vision models in the :ml process (PLAN.md §7) |

Removed from the download to save space, because nothing ERA builds uses them: `.git`, `docs`, `models` (test vocabularies), `ui` (the server's web page), `media`.

To update: download the new release tag the same way, remove the same folders, update this table, then rebuild and run the model tests.

## Fonts bundled in the APK (`app/src/main/res/font/`)

| Font | File | Source | Licence |
|---|---|---|---|
| Bungee | bungee.ttf (Bungee-Regular.ttf) | github.com/google/fonts, `ofl/bungee` | SIL Open Font License 1.1 |
| Bungee Outline | bungee_outline.ttf (BungeeOutline-Regular.ttf) | github.com/google/fonts, `ofl/bungeeoutline` | SIL Open Font License 1.1 |
| Audiowide | audiowide.ttf (Audiowide-Regular.ttf) | github.com/google/fonts, `ofl/audiowide` | SIL Open Font License 1.1 |

## Models pushed over USB (not in the APK; pinned in `models.lock.json`)

| Model | File | Source (revision) | Licence |
|---|---|---|---|
| Qwen3.5-2B (text, PLAN R11.1) | Qwen3.5-2B-Q4_0.gguf | huggingface.co/unsloth/Qwen3.5-2B-GGUF @ f6d5376be1edb4d416d56da11e5397a961aca8ae | Apache-2.0 |
