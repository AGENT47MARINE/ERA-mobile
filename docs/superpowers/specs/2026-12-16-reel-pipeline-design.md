# Reel pipeline: three readers, one thinker

Status: draft for approval (16 Dec 2026). Nothing here changes PLAN.md or SYSTEM-DESIGN.md until the plan edits in §9 are approved one by one.

## 1. Intent

When you tap ERA's bubble on an Instagram reel (or a YouTube Short, or a Chrome video), ERA should understand **the whole reel**: the words on screen, what is shown, and what is said. Then it should turn that into a useful save card ("Café Rumah, Anjuna, Goa: brunch, ₹800 for two").

Today a tap only gets the caption, the on-screen text tree and OCR of the frames (M4B, `ScanService.kt`). A talking-head reel with no captions, or a place shown without its name written anywhere, gives a poor card.

The model architecture follows your design (conversation of 15–16 Dec 2026):
- **One foundation model** that knows the general picture: Qwen3.5-2B (R11.1).
- **Separate small readers** that turn each kind of input into something the foundation model can use: OCR for words in pictures, a speech model for sound, the foundation model's own picture add-on for what is shown.
- **Small adapters (LoRA)** on the foundation model for each specialist job, swapped in per task. The first is a "reel" adapter.
- **Everything on the phone.** A server is a later step, once funding allows.

## 2. Goals, non-goals, anti-goals

**Goals**
- A reel's text, pictures and speech all reach its save card.
- English, Hindi and Hinglish reels work, including Devanagari on screen and Hindi speech.
- It fits the base phone (R1.3): 8 GB RAM, 256 GB storage, at most 3 GB peak in ERA's model process, one model loaded at a time.
- Nothing you wait for calls a model. A tap still gives an instant save from text; the heavy reading runs in the night shift while charging (R9.5).
- The runtime can load adapters, so later specialists (Wallet, Hindi) drop in without new code.

**Non-goals (this design)**
- Training the reel adapter. This design adds the place for it and a prompt-only version; training is its own later step (§6.4).
- Automatic reel watching without a tap (M4A's frame queue). The two share the night-shift reading step but this design is only about taps.
- Downloading videos, or reading anything from Instagram's servers.
- A server fallback.
- A learned router choosing between adapters. For now the task picks the adapter.

**Anti-goals (a failure even if it works)**
- Pictures or sound kept in the clear, or kept after they have been read.
- Any capture without a tap, or in an app not on your list, or in banking/UPI apps.
- The phone getting hot or slow during the day because of reel reading.
- Recording the room through the microphone without you knowing.

## 3. Constraints

- Install by USB only; models pushed once over USB and pinned in `models.lock.json` (sha256). Models are never downloaded by the app (the app does hold INTERNET for the feed, ERA's browser and the page reader; none of this pipeline uses it).
- Runtime: llama.cpp b13235 vendored in `third_party/llama.cpp`, CPU only, built into `libera_llm.so` by `models/src/main/cpp/CMakeLists.txt`. Models run in the separate `:ml` process (`MlService`).
- The night shift (`NightShift.kt`) runs only while charging, battery not low and idle, inside a nightly model-minutes budget (40 min, halved after a day over).
- Tap to scan already exists: frames every 1.5 s for up to 20 s, ML Kit OCR on each, pictures dropped at once (`ScanService.kt`), then a check sheet and a save of kind "scan" (`ScanSheetActivity.kt`, `SaveIntake.scan`).
- Raw screen text and screenshots are never written to disk; the only exception allowed so far is sealed frames in a queue, each with its own key (PLAN §13).
- DPDP consent: every new kind of capture needs its own purpose switch.
- Google Play's accessibility policy (only matters before a Play release): ERA must show its own in-app consent for screen reading and declare it in the Play Console.

## 4. Approaches considered

| | Approach | Trade-off |
|---|---|---|
| A | Text only (screen text + OCR) plus a reel adapter | Smallest (one 1.2 GB model). Misses speech and anything only shown |
| **B** | **Three readers, one thinker** (chosen 16 Dec 2026) | Understands text, pictures and speech; matches the foundation + specialists architecture; each step fits in memory alone. Needs a sound capture prompt and about 3 GB of models |
| C | One all-in-one model taking frames and sound directly | Simplest wiring, but larger and slower on a phone, weaker Hindi speech, and fits adapters less cleanly |

You chose B. A's reel adapter is part of B.

## 5. How it works

```
TAP (instant, as today)                         NIGHT SHIFT (charging, idle)
───────────────────────                         ────────────────────────────
screen text tree ──┐                            1. Speech step
frames → ML Kit OCR ┼→ save "scan" (rules card)     load speech model → transcript of the sound
                    │                               → stored on the save; sound destroyed; unload
keep 4 frames  ─────┼→ sealed media queue       2. Reel card step
keep the sound ─────┘   (per-item keys)             load Qwen3.5-2B + picture add-on + reel adapter
                                                    input: 4 frames + caption + screen text + OCR + transcript
                                                    output: save card JSON + "shown" + "said" summaries
                                                    → card stored; frames destroyed; unload
```

### 5.1 At the tap (changes to M4B)

1. **Frames.** Capture stays as now: every 1.5 s up to 20 s, OCR on each. New: up to **4 frames** are kept for the night, chosen to be as different from each other as possible (a small picture-difference hash, plus preferring frames whose OCR text changed). Each kept frame is shrunk to the picture add-on's input size, sealed with its own key and written to the media queue. The rest are dropped at once as now.
2. **Sound** (only if the "Scan sound" purpose is on, §7; decided 16 Dec 2026). **A tap scans pictures and text only, with no prompt, as now. A long-press on the bubble means "scan with sound":** ERA first shows Android's "Start recording or casting?" prompt (Android 14+ asks every time, and the prompt needs a small ERA activity; the accessibility service cannot show it). The 20 s clock, the frames and the sound all start only after you allow it, so no frame is a picture of the prompt. ERA then records the playing app's sound through audio playback capture (16 kHz mono, about 640 KB for 20 s) inside a media-projection foreground service with its notification, seals it and writes it to the media queue. If you decline, or the app blocks capture, the scan carries on without sound and the sheet says so. If the prompt paused the reel, ERA shows "Play the reel" on the bubble and starts once frames change.
3. **The check sheet** shows "4 frames and 18 s of sound will be read tonight, then deleted", with a switch to drop them. Save and Discard work as now; Discard destroys the queued media immediately.
4. The save is created as today with a rules card, so nothing waits.

### 5.2 Night shift: speech step

- Runs before save cards in `NightShift.run`, for each save with queued sound.
- **Budget (my call):** the speech and reel card steps together get at most half of the night's minutes, so a backlog of reels never starves ordinary cards, tree readings or the brief. Reels left over wait for the next night, oldest first.
- Loads the speech model, transcribes, stores the transcript in the save's sources (`said`), destroys the sound and its key, unloads the model.
- If the speech model is missing or fails, the sound is destroyed anyway and the card is made without it.

### 5.3 Night shift: reel card step

- Replaces the plain save-card call for saves with queued frames.
- Loads Qwen3.5-2B with its picture add-on (mmproj) and, when installed, the reel adapter.
- One call per reel: the 4 frames plus all the text (caption, screen text, OCR, transcript), with the save-card JSON schema extended by two short fields, `shown` (what the pictures show) and `said` (one line on what was spoken). These two fields are stored on the save, so search and trees can use them.
- Frames and their keys are destroyed after the call, whether it worked or not.
- Saves without frames (ordinary shares, scans with no frames kept) use the current text-only path unchanged.

Doing picture reading and the card in one call saves a second model load and lets the model check the words against the pictures. A separate describe-then-think pass was considered and is not needed.

### 5.4 What is stored after the night

On the save: the card, `shown`, `said`, and the transcript (as part of the save's sources, under the same erase rules as scans today). No frame, no sound.

## 6. Models

### 6.1 The set

| Role | Model | Approx. size | Loaded with | Notes |
|---|---|---|---|---|
| Foundation (text + thinking) | Qwen3.5-2B Q4_0 (pinned) | 1.2 GB | — | Already chosen (R11.1) |
| Pictures | Qwen3.5-2B's own mmproj | ~670 MB F16; a Q8 build is about half | the foundation model | Replaces MiniCPM-V 4.7-1B in PLAN §7 |
| Speech | **Qwen3-ASR-0.6B** (through llama.cpp's mtmd, `qwen3a`) | ~0.6–1 GB | alone | M0 checks it on Hindi/Hinglish clips, comparing its quantisations. Plain Whisper is not a candidate: it would need whisper.cpp, a second copy of ggml (builder check; my call) |
| OCR | ML Kit text recognition (Latin + Devanagari) | ~4 MB per script, in the app | — | Unchanged |
| Reel adapter | LoRA on Qwen3.5-2B | ~20–40 MB | the foundation model | Optional; prompt-only until trained |

Total on the phone: about 2.5–3 GB of models, well inside the 5 GB limit (PLAN R1.3 as of 16 Dec).

### 6.2 Memory

Only one step is loaded at a time:
- Speech step: the speech model alone, about 1–1.5 GB with working space.
- Reel card step: foundation + picture add-on + adapter, about 2–2.5 GB with working space for ~4 frames and the text.

Both stay under the 3 GB ceiling. M0 measures the real peaks.

### 6.3 Runtime changes

- Build llama.cpp's `mtmd` library into `libera_llm.so` (it lives under `tools/mtmd`, which the current CMake turns off with the tools). The video helper that calls ffmpeg is not built.
- New JNI calls: load a model with an optional mmproj and optional LoRA adapters; generate JSON with images (and audio for the ASR model) plus a prompt; transcribe audio.
- `models.lock.json` gains entries for the mmproj, the speech model and any adapter; unpinned files are refused as today.
- `MlService` keeps loading one model set at a time and unloads between steps.

### 6.4 The reel adapter (later step)

- Trained on the laptop (or a rented GPU for a few hours) against Qwen3.5-2B, from made-up reel notes with correct cards, in English, Hindi and Hinglish, the way the laptop comparison data was made.
- Converted to GGUF with llama.cpp's LoRA converter, pinned, pushed over USB.
- Kept only if it beats prompt-only on the laptop bench (cards made, fields right, wrong-kind rate).
- The same mechanism takes a Wallet or Hindi adapter later; the task picks the adapter (reel save → reel, document → wallet).

## 7. Consent, privacy and safety

- **New purpose "Scan sound"**, off by default, in the Watching group next to Scan. With it off, scans are exactly as today plus kept frames.
- **Kept frames** are covered by the existing Scan purpose, with the sheet telling you each time and a switch to drop them.
- **Media queue:** each frame and clip sealed with AES-GCM under its own key, wrapped by the Keystore; deleting the key destroys the item. Items are destroyed after reading, on Discard, when Scan is switched off, on erase, and **after 3 days at most** if the phone never charged and idled; a reel whose media expired unread keeps its text card quietly, and You → Health counts "reels read without pictures/sound" (my call: PLAN's frame queue says 24 h, which would lose most taps made in the morning on a phone charged at night).
- **Microphone permission held, microphone never used** (decided 16 Dec 2026). Android requires RECORD_AUDIO for playback capture, so ERA asks for it only when you switch Scan sound on, and the consent text says why. Only `AudioPlaybackCaptureConfiguration` recording exists in the code; a lint/unit check fails the build if any microphone audio source is used. If an app blocks playback capture, there is no sound for that app; ERA never falls back to the mic.
- **Manifest additions:** RECORD_AUDIO, FOREGROUND_SERVICE_MEDIA_PROJECTION and a `mediaProjection` foreground service. Before any Play release these need the Play declarations (accessibility and microphone).
- Secure windows, password fields and the banking/UPI deny-list are untouched: the accessibility service never sees those windows, so it can neither screenshot nor record them.
- Erase (`Erasure.kt`) also clears the media queue and the `shown`/`said`/transcript fields. Today `frame_queue` is wiped under the Screenshots purpose; tapped-reel media move under Scan (and Scan sound), so the erase mapping changes.

## 8. M0 checks (on the phone, before building past the runtime)

1. **Does Instagram allow its sound to be captured?** A probe app records 10 s of a reel with playback capture. Same for YouTube and Chrome. If Instagram blocks it, the speech step only serves the apps that allow it.
1b. **Does Android's recording prompt pause the reel?** On the reference phone, with Instagram, YouTube and Chrome. Decides whether the "Play the reel" hint is needed.
2. **Speech model:** Qwen3-ASR-0.6B (Q8 and F16) on 20 synthetic Hindi, Hinglish and English clips: word error rate, seconds per 20 s clip, peak RAM. If Hindi is unusable, the speech step ships for English only and the choice comes back to you.
3. **Picture step:** Qwen3.5-2B + mmproj (F16 vs Q8) on 30 synthetic frames: seconds per frame, peak RAM, whether places and products are named right.
4. **One reel end to end** inside the night-shift budget: target ≤ 90 s per reel.

**If the picture step misses** the 3 GB peak or 90 s per reel, step down in this order until it fits (my call): Q8 mmproj → 2 frames instead of 4 → smaller frames → one frame per call. If it still misses, dropping pictures (text plus speech only) would reverse the B choice, so it comes back to you.

## 9. Plan changes to propose (each needs your yes)

1. **R10.3:** "No speech capture and no video download" becomes: playback sound captured on a tap with the Scan sound purpose on; up to 4 sealed frames kept for the night; still no video download and no microphone.
2. **§7 Vision row:** MiniCPM-V 4.7-1B replaced by Qwen3.5-2B's own picture add-on.
3. **§7 new Speech row:** Qwen3-ASR-0.6B, confirmed in M0.
4. **New R11.3 (adapters):** one foundation model plus small LoRA adapters per specialty, picked by task; first adapter "reel"; trained on the laptop and pushed over USB.
5. **§13 frame queue:** becomes a media queue (frames and sound), destroyed after reading or after 3 days at most.
6. **Consent:** new "Scan sound" purpose.
7. **M4B row:** acceptance adds "a tapped talking-head reel's card includes what was said".
8. **Risk row "Reels with little text and spoken content":** mitigation updated from "v1.1 audio decision" to this pipeline.

## 10. Left to the builder

- The frame-difference method and the exact frame input size.
- The JSON field names and how `shown`/`said` feed full-text search.
- The exact JNI shape for images/audio.
- Error handling inside the night shift (skip a reel and move on, never block the queue).
- Tests: the media queue's destroy paths, the sheet text, the night-shift order, and the consent switch, with synthetic frames and clips only.
