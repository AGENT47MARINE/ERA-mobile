# Reel pipeline: phone checks

These are the checks from `docs/superpowers/specs/2026-12-16-reel-pipeline-design.md` §8. Running them is deferred by the user's choice (16 Dec 2026): the code is built, these confirm it on the reference phone. Synthetic data only; nothing here moves money or reads messages.

| # | Check | How | Pass |
|---|---|---|---|
| 1 | Instagram's sound can be recorded | M0 bench → **7 · Sound capture probe**: play a reel in Instagram, tap the button, allow, switch to Instagram within 2 s. Repeat with the package changed to YouTube and Chrome. Results in `sound.jsonl` | `silent: false` and `bytes` ≈ 320 000 for Instagram |
| 1b | Android's recording prompt and the reel | In ERA: long-press the bubble on a playing reel, allow | The reel keeps playing, or the bubble shows ▶ and frames start after you press play |
| 2 | Speech model | Push Qwen3-ASR-0.6B (Q8 and F16) and its projector, pinned as `asr` / `asr_mmproj`. Run 20 synthetic 20 s clips (Hindi, Hinglish, English) through the night shift | Word error rate noted per language; ≤ 30 s per clip; peak `rss_mb` ≤ 3000 |
| 3 | Picture step | Push `text_mmproj` (F16, then Q8). Read 30 synthetic frames | ≤ 8 s per frame; places and products named right on most; peak `rss_mb` ≤ 3000 |
| 4 | One reel end to end | Long-press scan a synthetic reel, save, then charge and idle the phone | Its card has `shown` and `said`; frames and sound gone from `media_queue`; ≤ 90 s per reel |

If check 3 or 4 misses, step down `ReelReader.STEP` (0 → 3): 2 frames, then smaller frames, then one frame per call. If even step 3 misses, dropping pictures goes back to the user (it reverses design choice B).
