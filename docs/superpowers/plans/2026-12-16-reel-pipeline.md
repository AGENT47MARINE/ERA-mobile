# Reel Pipeline Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A tapped reel's words, pictures and speech all reach its save card. Frames and sound are sealed at the tap and read in the night shift by a speech model, then by Qwen3.5-2B with its picture add-on and an optional reel adapter. Afterwards they are destroyed.

**Architecture:**
- At the tap, ScanService keeps up to 4 distinct frames. A long-press adds playback sound through MediaProjection.
- On Save, they go into an encrypted `media_queue`. Each item has its own AES key, wrapped by a new Keystore key that can be opened without unlocking the phone.
- At night, `ReelReader` runs inside half the night's budget, in two steps:
  1. The `asr` model transcribes the sound.
  2. `text` + `text_mmproj` + (if pinned) `lora_reel` reads the frames and all the text in one JSON call.
- Media reach the `:ml` process through pipe file descriptors, never through a clear file.

**Tech Stack:**
- Kotlin 2.1.20, Android minSdk 31 / compileSdk 36, WorkManager.
- llama.cpp b13235 plus its `mtmd` library over JNI.
- ML Kit text recognition.
- JUnit 4 with sqlite-jdbc for the JVM tests.

**Spec:** `docs/superpowers/specs/2026-12-16-reel-pipeline-design.md` (approved 16 Dec 2026). Executors read both.

**Repo notes:**
- Not a git repository. Each task's last step is "run the module's tests" instead of a commit.
- Build environment: `export JAVA_HOME="C:/Program Files/Android/Android Studio/jbr"`, then `./gradlew.bat …` from the repo root.
- The user deferred on-phone testing. JVM unit tests and `assembleDebug` are the gates. Phone checks (Task 9) are written now and run later.

**PLAN.md edits:** the spec's §9 lists eight edits. Each needs the user's yes, separately from this plan. No task here edits PLAN.md or SYSTEM-DESIGN.md.

## Global Constraints

- One model set loaded at a time in `:ml`. Peak model RAM ≤ 3 GB (PLAN R1.3).
- Up to **4** frames kept per reel. Scan length and cadence are unchanged: every 1.5 s, at most 20 s.
- Sound: **16 kHz mono PCM16**, playback capture only. **Never a microphone audio source.** Asking for RECORD_AUDIO happens only when the user switches "Scan sound" on.
- A **tap** scans with no prompt. A **long-press** scans with sound. Android's prompt comes first, and the clock, frames and sound start only after Allow.
- Media are destroyed after reading, on Discard, when Scan or Scan sound is withdrawn, on erase, and **after 3 days at most** (`MAX_AGE_MS = 259_200_000`).
- The speech and reel steps together get at most **half** of the night's remaining minutes.
- Picture-step fallback order: Q8 mmproj → 2 frames → smaller frames → one frame per call (constants, Task 7).
- No frame, sound or transcript is ever logged. No clear media is ever written to disk.
- Models are pinned in `models.lock.json` under the ids `text`, `text_mmproj`, `asr`, `asr_mmproj` and `lora_reel`. An unpinned file is refused.
- Speech model: Qwen3-ASR-0.6B via mtmd (`qwen3a`). No whisper.cpp.
- Sheet copy (exact): `"{n} frames and {s} s of sound will be read tonight, then deleted"`. Without sound: `"{n} frames will be read tonight, then deleted"`.

## Review Focus

1. **A reel saved while the `:ml` process dies mid-read.** Media must still be destroyed or retried, never left forever. The attempts cap is pinned in Task 7.
2. **A Discard after the frames were already queued**, for example a double tap on Save then Back. No queue rows may remain for a discarded scan. Pinned in Task 3.
3. **Withdrawing Scan sound while sound is queued.** The sound rows and transcripts go, and frames stay. Pinned in Task 2.
4. **Instagram blocks playback capture, so silence or zero bytes are recorded.** The sheet says "no sound" and nothing is queued. Pinned in Task 4.
5. **A night where the model files are missing** (only `text` pinned, no mmproj). Reel saves fall back to the text card, and media wait until they expire, not forever. Pinned in Task 7.

---

### Task 1: Media queue: sealing and storage

**Files:**
- Create: `store/src/main/java/app/era/store/MediaCrypto.kt`
- Modify: `store/src/main/java/app/era/store/Keys.kt` (add `mediaWrapKey()`, alias `era.media.wrap`)
- Modify: `store/src/main/java/app/era/store/Schema.kt` (VERSION 6)
- Create: `wallet/src/main/java/app/era/wallet/MediaQueue.kt`
- Modify: `wallet/src/main/java/app/era/wallet/Backups.kt` (`SKIP_TABLES += "media_queue"`)
- Test: `store/src/test/java/app/era/store/MediaCryptoTest.kt`, `wallet/src/test/java/app/era/wallet/MediaQueueTest.kt`

**Interfaces:**
- Produces:
  - `object MediaCrypto { fun seal(plain: ByteArray, wrapKey: SecretKey): Sealed; fun open(cipherText: ByteArray, wrapped: ByteArray, wrapKey: SecretKey): ByteArray }`, with `data class Sealed(val cipherText: ByteArray, val wrappedKey: ByteArray)`. Each call uses a fresh AES-256-GCM item key. `wrappedKey` is the item key encrypted with AES-GCM under `wrapKey`, as `iv(12) | ct+tag`. `cipherText` is `iv(12) | ct+tag`.
  - `Keys.mediaWrapKey(): SecretKey`: a Keystore AES key with no user authentication, made like `taskWrapKey()`.
  - Schema v6:
    - `CREATE TABLE media_queue (id INTEGER PRIMARY KEY, save_id INTEGER, kind TEXT, path TEXT, wrapped_key BLOB, seconds REAL, created INTEGER, attempts INTEGER DEFAULT 0)`, where kind is `'frame'` or `'sound'`.
    - `CREATE TABLE reel_reads (save_id INTEGER PRIMARY KEY, transcript TEXT, shown TEXT, said TEXT)`
  - `class MediaQueue(sql: Sql, dir: File, wrapKey: () -> SecretKey)` with:
    - `put(saveId: Long, kind: String, plain: ByteArray, seconds: Double = 0.0): Long`
    - `pending(kind: String, limit: Int): List<Entry>`
    - `open(e: Entry): ByteArray`
    - `destroy(saveId: Long, kind: String? = null)`
    - `bump(e: Entry)`
    - `expire(now: Long): Int`
    - `sweep(): Int`
    - `summary(saveId: Long): Pair<Int, Double>` (frame count, sound seconds)
    - `data class Entry(val id: Long, val saveId: Long, val kind: String, val path: String, val wrapped: ByteArray, val seconds: Double, val created: Long, val attempts: Int)`
    - `const val MAX_AGE_MS = 259_200_000L`
    - `const val MAX_ATTEMPTS = 3`
  - `destroy` deletes the row first, because the wrapped key is in the row, and then the file. `sweep` deletes files in `dir` that have no row.

- [ ] **Step 1: Write the failing tests**
  - `MediaCryptoTest`:
    - `roundTrip`: seal "frame-bytes", open → equal.
    - `freshKeyEachTime`: two seals of the same bytes give different `wrappedKey`.
    - `wrongWrapKeyFails`: open with another key throws `AEADBadTagException`.
    - Use `KeyGenerator.getInstance("AES")` keys; no Keystore on the JVM.
  - `MediaQueueTest`: uses `JdbcSql.fresh()`, a temp dir and a fixed key.
    - `putThenOpen`: the bytes come back equal. The file on disk does not contain the plain bytes.
    - `destroyRemovesRowAndFile`.
    - `destroyKindOnlySound`: a frame and a sound for one save; `destroy(id, "sound")` leaves the frame.
    - `expireOlderThanThreeDays`: `created = now - MAX_AGE_MS - 1` goes; `now - MAX_AGE_MS + 1000` stays.
    - `sweepRemovesOrphans`: a file with no row is deleted and the count is 1.
    - `summaryCounts`: 3 frames and 18.0 s of sound give `3 to 18.0`.
- [ ] **Step 2: Run them and check they fail.** `./gradlew.bat :store:testDebugUnitTest --tests "*MediaCryptoTest" :wallet:testDebugUnitTest --tests "*MediaQueueTest"` fails with unresolved references.
- [ ] **Step 3: Implement the code.** Add `MediaCrypto`, `Keys.mediaWrapKey`, the Schema v6 migration (`migrations[6]`) and `MediaQueue`. Add `media_queue` to `Backups.SKIP_TABLES`.
- [ ] **Step 4: Run the tests and check they pass.** Same command: PASS. Then run `./gradlew.bat :store:testDebugUnitTest :wallet:testDebugUnitTest`: all PASS, including the existing schema and backup tests.

### Task 2: Consent: "Scan sound" and erase

**Files:**
- Modify: `consent/src/main/java/app/era/consent/Purpose.kt`
- Modify: `consent/src/main/java/app/era/consent/Erasure.kt`
- Modify: `app/src/main/java/app/era/android/YourData.kt` (erase everything also clears `media_queue` and `reel_reads`)
- Modify: `app/src/main/java/app/era/android/ConsentCentre.kt` (the switch row; switching on requests RECORD_AUDIO and stays off if it is denied)
- Test: `consent/src/test/java/app/era/consent/ErasureReelTest.kt` (create the test dir if missing)

**Interfaces:**
- Produces:
  - `Purpose.SCAN_SOUND("scan_sound", Group.WATCHING, listOf("scan"))`. Withdrawing Scan also withdraws it, through `dependents`.
  - Erasure statements:
    - SCAN adds `DELETE FROM media_queue WHERE save_id IN (SELECT id FROM saves WHERE kind = 'scan')` and `DELETE FROM reel_reads WHERE save_id IN (SELECT id FROM saves WHERE kind = 'scan')`. These run **before** the existing `DELETE FROM saves` line.
    - SCAN_SOUND: `DELETE FROM media_queue WHERE kind = 'sound'` and `UPDATE reel_reads SET transcript = NULL, said = NULL`.
  - Files left behind are removed by `MediaQueue.sweep()`, which Task 7 calls at the start of every night and after any withdrawal.
- Consent copy for the switch: "Scan sound: a long-press on the bubble records the reel's sound (not the microphone) for ERA to read tonight, then deletes it. Android lists this as microphone access."

- [ ] **Step 1: Write the failing tests.** `ErasureReelTest`:
  - `scanSoundNeedsScan`: `Purpose.dependents(Purpose.SCAN)` contains SCAN_SOUND.
  - `scanErasesMediaBeforeSaves`: in `Erasure.statements(SCAN)`, the index of the `media_queue` line is lower than the index of `"DELETE FROM saves WHERE kind = 'scan'"`.
  - `soundErasureKeepsFrames`: the SCAN_SOUND statements mention `kind = 'sound'` and never `'frame'`.
- [ ] **Step 2: Run them and check they fail.** `./gradlew.bat :consent:testDebugUnitTest --tests "*ErasureReelTest"` fails.
- [ ] **Step 3: Implement the code.** Add the Purpose entry, the Erasure branches (the `when` is exhaustive, so it won't compile without SCAN_SOUND), the YourData line and the ConsentCentre row. For RECORD_AUDIO use `ActivityResultContracts.RequestPermission`; denied leaves the purpose off.
- [ ] **Step 4: Run the tests and check they pass.** `./gradlew.bat :consent:testDebugUnitTest :app:testDebugUnitTest`: PASS.

### Task 3: Keep frames at the tap; sheet line; Save and Discard

**Files:**
- Create: `app/src/main/java/app/era/android/FramePick.kt`
- Modify: `app/src/main/java/app/era/android/ScanService.kt` (keep candidate bitmaps, scaled, until `show()`)
- Modify: `app/src/main/java/app/era/android/ScanSheetActivity.kt` (media line, "Drop pictures and sound" switch, queue on Save, drop on Discard and on `onDestroy` without Save)
- Modify: `app/src/main/java/app/era/android/ScanText.kt` (`mediaLine`)
- Test: `app/src/test/java/app/era/android/FramePickTest.kt`, add to `ScanTextTest.kt`

**Interfaces:**
- Consumes: `MediaQueue.put`, `MediaQueue.destroy` (Task 1).
- Produces:
  - `object FramePick`:
    - `fun dHash(luma: IntArray, w: Int, h: Int): Long`: a 64-bit difference hash. Shrink to a 9×8 grid by box averaging, then set bit = left > right.
    - `fun pick(hashes: List<Long>, ocrChanged: List<Boolean>, max: Int = 4): List<Int>`: indices in time order.
    - `const val EDGE = 448`: the long edge in px of a kept frame, encoded as JPEG quality 85.
  - `ScanSession.Pending` gains `val keep: List<ByteArray>` (JPEG bytes, in memory only) and `val sound: ByteArray?` (WAV bytes, Task 4).
  - `ScanText.mediaLine(frames: Int, soundSeconds: Int): String?`: null when frames = 0 and sound = 0. Otherwise it returns the exact copy from Global Constraints.

`pick` algorithm (not fixed by the tests alone):
1. Always take the first frame.
2. Repeatedly add the frame with the largest minimum Hamming distance to the frames already chosen. Add 8 to the distance of frames whose `ocrChanged` is true.
3. Stop at `max`, or when the best distance is below 6.
4. Return the indices sorted.

- [ ] **Step 1: Write the failing tests.**
  - `FramePickTest`:
    - `identicalFramesGiveOne`: 10 equal hashes give `[0]`.
    - `distinctFramesCappedAtFour`: 10 very different hashes give a size of 4.
    - `ocrChangePreferred`: of two equally distant candidates, the one with `ocrChanged = true` wins.
    - `dHashStableUnderBrightness`: luma +20 everywhere gives the same hash.
  - `ScanTextTest`:
    - `mediaLineFramesAndSound`: `mediaLine(4, 18) == "4 frames and 18 s of sound will be read tonight, then deleted"`.
    - `mediaLineFramesOnly`: `mediaLine(3, 0) == "3 frames will be read tonight, then deleted"`.
    - `mediaLineNothing`: `mediaLine(0, 0) == null`.
- [ ] **Step 2: Run them and check they fail.** `./gradlew.bat :app:testDebugUnitTest --tests "*FramePickTest" --tests "*ScanTextTest"` fails.
- [ ] **Step 3: Implement the code.**
  - In `ScanService.shoot`, before OCR, scale a copy to `EDGE`. Keep its luma hash and JPEG bytes in a list capped at 14, and recycle the full bitmap as now.
  - In `show()`, run `FramePick.pick` and pass the kept JPEGs in `Pending.keep`.
  - In `ScanSheetActivity.save`, after `SaveIntake.scan` returns the save id, `put` each kept frame (and the sound) unless the drop switch is on.
  - Change `SaveIntake.scan` to return the save id (`Long`) and update its callers and `SaveIntakeTest`.
  - Discard, or leaving without Save, clears `Pending` and puts nothing in the queue.
- [ ] **Step 4: Run the tests and check they pass.** `./gradlew.bat :app:testDebugUnitTest`: PASS.

### Task 4: Long-press = scan with sound

**Files:**
- Create: `app/src/main/java/app/era/android/SoundGrantActivity.kt` (transparent; launches `MediaProjectionManager.createScreenCaptureIntent()`)
- Create: `app/src/main/java/app/era/android/SoundCaptureService.kt` (foreground, `foregroundServiceType="mediaProjection"`)
- Create: `app/src/main/java/app/era/android/Wav.kt`
- Modify: `app/src/main/java/app/era/android/ScanService.kt`:
  - Long-press (≥ 500 ms with no move) → `SoundGrantActivity` when SCAN_SOUND is granted and RECORD_AUDIO is held. Otherwise show a toast "Turn on Scan sound in ERA".
  - On Allow, `startWithSound()` runs the normal `start()`. On Deny, nothing starts.
  - If no frame changes for 3 s after Allow, the bubble shows "▶" ("Play the reel").
- Modify: `app/src/main/AndroidManifest.xml`: add `RECORD_AUDIO`, `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PROJECTION`, plus the service and the activity (not exported).
- Test: `app/src/test/java/app/era/android/WavTest.kt`, `app/src/test/java/app/era/android/MicLintTest.kt`

**Interfaces:**
- Consumes: `ScanSession.Pending.sound` (Task 3).
- Produces:
  - `object Wav`:
    - `fun encode(pcm: ShortArray, rate: Int = 16_000): ByteArray` (a 44-byte RIFF header plus the samples)
    - `fun seconds(wav: ByteArray): Double`
    - `fun silent(pcm: ShortArray): Boolean` (true when the peak |sample| < 64)
  - The capture uses `AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUid(uidOf(frontPkg))` with usages MEDIA, GAME and UNKNOWN, 16 kHz, mono, PCM16, for at most `ScanService.MAX_MS` (20 000). It stops with the scan.
  - Silent or empty audio sets `sound = null` and adds `note = "No sound: this app doesn't allow its sound to be recorded"`.

- [ ] **Step 1: Write the failing tests.**
  - `WavTest`:
    - `headerAndLength`: 16 000 samples give 32 044 bytes, starting with "RIFF" and "WAVE" at offset 8, with `seconds == 1.0`.
    - `silenceDetected`: all zeros → `silent == true`; one sample at 1000 → false.
  - `MicLintTest`: walks `src/main/java` and fails if any line contains `AudioSource.MIC`, `AudioSource.VOICE_`, `AudioSource.CAMCORDER`, `AudioSource.DEFAULT`, `MediaRecorder(` or `setAudioSource(`, outside comments. It also asserts that `SoundCaptureService.kt` contains `AudioPlaybackCaptureConfiguration`.
- [ ] **Step 2: Run them and check they fail.** `./gradlew.bat :app:testDebugUnitTest --tests "*WavTest" --tests "*MicLintTest"` fails because Wav is missing and SoundCaptureService doesn't exist yet.
- [ ] **Step 3: Implement the code.** Write `Wav`, `SoundGrantActivity`, `SoundCaptureService` (notification channel "Scan sound", text "ERA is recording this reel's sound") and the long-press and manifest changes. Hand the WAV bytes to `ScanSession.Pending.sound` in memory only.
- [ ] **Step 4: Run the tests and check they pass.** `./gradlew.bat :app:testDebugUnitTest :app:assembleDebug`: PASS, BUILD SUCCESSFUL.

### Task 5: Native runtime: mtmd, images, audio and LoRA

**Files:**
- Modify: `models/src/main/cpp/CMakeLists.txt`: `add_subdirectory(${LLAMA_SRC}/tools/mtmd build-mtmd)` with `MTMD_VIDEO` off and no ffmpeg helper; link `mtmd`.
- Modify: `models/src/main/cpp/era_llm.cpp`
- Modify: `models/src/main/java/app/era/models/Llama.kt`

**Interfaces:**
- Produces (Kotlin, `Llama`):
  - `fun loadSet(model: String, mmproj: String?, loras: List<String>, nCtx: Int, threads: Int): Llama?`: the LoRAs are applied at scale 1.0 through `llama_adapter_lora_init` and set on the context.
  - `fun generateMedia(prompt: String, schema: String, maxTokens: Int, media: List<ByteArray>): String`: each element is a JPEG/PNG or a WAV file in memory. They are read with `mtmd_helper_bitmap_init_from_buf`, and the prompt carries `mtmd_default_marker()` once per item, at the front, in order.
  - `val hasVision: Boolean`, `val hasAudio: Boolean` (from `mtmd_support_vision` and `mtmd_support_audio`).
  - Errors are `{"error":"no_mmproj"}`, `{"error":"media_unreadable"}`, or the existing codes.
- JNI: `nativeLoadSet(path, mmproj, loras: Array<String>, nCtx, threads): Long` and `nativeGenerateMedia(handle, prompt, schema, maxTokens, media: Array<ByteArray>): String`. Free the mtmd context and the adapters in `nativeFree`.
- Sampling, grammar and the chat template are unchanged. The template wraps the marker-prefixed prompt, and evaluation uses `mtmd_helper_eval_chunks` before grammar-constrained decoding.

- [ ] **Step 1: Build.** `./gradlew.bat :models:assembleDebug` gives BUILD SUCCESSFUL, and `libera_llm.so` for arm64 exports `Java_app_era_models_Llama_nativeLoadSet` and `nativeGenerateMedia`. Check with `llvm-nm -D` from the NDK.
- [ ] **Step 2: Run the existing tests.** `./gradlew.bat :models:testDebugUnitTest`: PASS. There is no JVM test for native code; the phone check is Task 9.

### Task 6: `:ml` service: model sets and media over pipes

**Files:**
- Modify: `models/src/main/aidl/app/era/models/IMlService.aidl` (find the exact path with `find -name IMlService.aidl`)
- Modify: `models/src/main/java/app/era/models/MlService.kt`
- Create: `models/src/main/java/app/era/models/MediaPipe.kt`
- Modify: `models/src/main/java/app/era/models/ModelInbox.kt` (only if the lock parser rejects new ids)
- Modify: `scripts/pin-models.ps1` (example lines for `text_mmproj`, `asr`, `asr_mmproj`, `lora_reel`)
- Test: `models/src/test/java/app/era/models/ModelSetTest.kt`, `models/src/test/java/app/era/models/MediaPipeTest.kt`

**Interfaces:**
- Consumes: `Llama.loadSet` and `Llama.generateMedia` (Task 5).
- Produces:
  - AIDL: `String generateMedia(String modelSet, String prompt, String jsonSchema, int maxTokens, in ParcelFileDescriptor[] media);`
  - `object ModelSet { fun parse(set: String): Spec? }` with `data class Spec(val model: String, val mmproj: String?, val loras: List<String>)`:
    - `"text+vision"` → `text`, `text_mmproj`.
    - `"text+vision+lora_reel"` → the same plus `lora_reel`.
    - `"asr"` → `asr`, `asr_mmproj`.
    - Anything else → null.
    - A LoRA id that isn't pinned is dropped from the spec at resolve time; it is not an error.
  - `object MediaPipe`:
    - `fun send(items: List<ByteArray>): Array<ParcelFileDescriptor>`: `createReliablePipe`, with a writer thread per item.
    - `fun read(fd: ParcelFileDescriptor, max: Int = 4 shl 20): ByteArray?`: null if larger than `max`.
  - The service:
    - Keys its loaded handle by the set string and unloads any other set first.
    - Returns `{"error":"no_model"}` when the base or the mmproj isn't pinned.
    - Uses a watchdog limit of `(30 + maxTokens / 4 + 20 * media.size)` seconds.

- [ ] **Step 1: Write the failing tests.**
  - `ModelSetTest`:
    - `visionSet`: `parse("text+vision")` gives `Spec("text","text_mmproj",[])`.
    - `reelSet`: `parse("text+vision+lora_reel")!!.loras == ["lora_reel"]`.
    - `asrSet`: `parse("asr")` gives `Spec("asr","asr_mmproj",[])`.
    - `unknown`: `parse("foo") == null`.
  - `MediaPipeTest`: `readCapsSize` checks that `read` over a `ByteArrayInputStream`-backed helper returns null past `max`. Put the reading loop in `fun readStream(i: InputStream, max: Int): ByteArray?` so it runs on the JVM.
- [ ] **Step 2: Run them and check they fail.** `./gradlew.bat :models:testDebugUnitTest --tests "*ModelSetTest" --tests "*MediaPipeTest"` fails.
- [ ] **Step 3: Implement the code.** Write `ModelSet`, `MediaPipe`, the AIDL method and the `MlService.generateMedia` override. `generateJson` keeps working unchanged, using the set `"text"`.
- [ ] **Step 4: Run the tests and check they pass.** `./gradlew.bat :models:testDebugUnitTest :app:assembleDebug`: PASS.

### Task 7: Night shift: `ReelReader`

**Files:**
- Create: `app/src/main/java/app/era/android/ReelReader.kt`
- Modify: `app/src/main/java/app/era/android/NightShift.kt` (call `ReelReader.run` before `SaveCardWriter.withModel`, with `until = start + left/2`)
- Modify: `app/src/main/java/app/era/android/SaveCardWriter.kt` (skip saves that still have queued frames, so their card comes from `ReelReader`)
- Modify: `wallet/src/main/java/app/era/wallet/SaveCards.kt` (add `REEL_SCHEMA`, `reelPrompt`, `fromReel`)
- Test: `wallet/src/test/java/app/era/wallet/ReelCardsTest.kt`, `app/src/test/java/app/era/android/ReelBudgetTest.kt`

**Interfaces:**
- Consumes:
  - `MediaQueue` (Task 1).
  - `IMlService.generateMedia` and `MediaPipe.send` (Task 6).
  - The existing `SaveCards.fromModel` and `SaveCards.prompt`.
- Produces:
  - `SaveCards.REEL_SCHEMA`: `SCHEMA` plus the required string properties `shown` (≤ 200 chars) and `said` (≤ 200 chars).
  - `SaveCards.reelPrompt(sources: Map<String,String>, frames: Int, sharedFrom: String, today: LocalDate): String`. It equals `prompt(...)` with one line added before the sources: `"The {frames} pictures above are frames of the reel, in order. In \"shown\" say in one line what they show; in \"said\" say in one line what is spoken (empty if no transcript)."`
  - `SaveCards.fromReel(reply: String, sources: Map<String,String>, writer: String): Triple<Moment, String, String>?`: the card (grounded as in `fromModel`), plus `shown` and `said` trimmed to 200 chars.
  - `object ReelReader`:
    - `suspend fun run(app: EraApp, until: Long): String`
    - `fun budgetUntil(start: Long, leftMinutes: Double): Long = start + (leftMinutes * 30_000).toLong()`
    - `val FALLBACK = listOf(Step("text+vision", 4, 448), Step("text+vision", 2, 448), Step("text+vision", 2, 336), Step("text+vision", 1, 336))`, with `data class Step(val set: String, val frames: Int, val edge: Int)`. The first entry is used; M0 picks the index later. The Q8 mmproj is a pin change, not code.
  - The sources map for a reel: `caption` (the save's card_text), `said` (the transcript, if any), and `page`/`page_text` as today.

`ReelReader.run` order (the spec's §5.2–5.3):
1. `sweep()`, then `expire(now)`. Expired reels are counted under `reel.expired`.
2. **Speech step.** For each `pending("sound", 20)` while before `until`:
   - Call `generateMedia("asr", "Transcribe.", "", 400, pipe(wav))`.
   - On success: upsert `reel_reads.transcript`, then `destroy(saveId, "sound")`.
   - On error: `bump`. Destroy once `attempts + 1 ≥ MAX_ATTEMPTS`, or on `no_model`/`no_runtime`, where the sound is destroyed at once with no card.
3. **Reel card step.** For each save with pending frames while before `until`:
   - Use `generateMedia("text+vision" + (if lora_reel pinned) "+lora_reel", reelPrompt(...), REEL_SCHEMA, 700, frames)`.
   - On success: store the card through `SaveCardWriter.store` (make it `internal`), upsert `shown`/`said`, then `destroy(saveId, "frame")`, and count `reel.read`.
   - On `no_model`: leave the frames (they expire) and let `SaveCardWriter` write the text card. Count `reel.no_model`.
   - On another error: `bump`, then destroy at `MAX_ATTEMPTS`.
4. Never log prompt, reply, transcript or bytes.

- [ ] **Step 1: Write the failing tests.**
  - `ReelCardsTest`:
    - `schemaHasShownSaid`: `JSONObject(REEL_SCHEMA).getJSONArray("required")` contains "shown" and "said".
    - `promptMentionsFrameCount`: `reelPrompt(mapOf("caption" to "Goa café"), 3, "instagram", LocalDate.of(2026,12,16))` contains `"The 3 pictures above"`.
    - `fromReelParses`: a valid reply with kind "place", shown "a beach café", said "" gives a non-null triple with second == "a beach café".
    - `fromReelTrims`: a 500-char `shown` is trimmed to 200.
  - `ReelBudgetTest`:
    - `halfTheNight`: `budgetUntil(0, 40.0) == 1_200_000`.
    - `shortNight`: `budgetUntil(0, 20.0) == 600_000`.
- [ ] **Step 2: Run them and check they fail.** `./gradlew.bat :wallet:testDebugUnitTest --tests "*ReelCardsTest" :app:testDebugUnitTest --tests "*ReelBudgetTest"` fails.
- [ ] **Step 3: Implement the code.** Write the `SaveCards` additions, `ReelReader` and the `NightShift` and `SaveCardWriter` changes. Add the health counters `reel.read`, `reel.expired`, `reel.no_model` and `reel.speech`.
- [ ] **Step 4: Run the tests and check they pass.** `./gradlew.bat testDebugUnitTest`: all modules PASS, including `NightShiftLintTest` (`ReelReader` has no `@Composable`).

### Task 8: Health line and erase sweep

**Files:**
- Modify: the You → Health screen file (find it with `grep -rln "model.minutes" app/src/main`)
- Modify: `app/src/main/java/app/era/android/ConsentCentre.kt` (call `MediaQueue.sweep()` after any withdrawal)

**Interfaces:**
- Consumes: the health counters from Task 7, and `MediaQueue.sweep` from Task 1.
- Produces: a Health row "Reels read tonight: {read} · read without pictures or sound: {expired + no_model}".

- [ ] **Step 1: Implement the code.** Add the row in the existing Health style and the sweep call.
- [ ] **Step 2: Build.** `./gradlew.bat :app:testDebugUnitTest :app:assembleDebug`: PASS.

### Task 9: Phone checks (written now, run later)

**Files:**
- Create: `m0-bench/app/src/main/java/app/era/m0/SoundProbe.kt` (records 10 s of playback capture from a chosen package and reports bytes, peak and whether it's silent; never the mic)
- Create: `scripts/m0/reel-checks.md` (the steps for spec §8 items 1, 1b, 2, 3 and 4, with pass lines: Instagram capture not silent; reel resumes or "▶" appears; ASR word error rate and seconds per 20 s clip; ≤ 3 GB peak from `status().rss_mb`; ≤ 90 s per reel)

- [ ] **Step 1: Write the probe.** Build it with `./gradlew.bat -p m0-bench assembleDebug` (BUILD SUCCESSFUL).
- [ ] **Step 2: Write the checklist.** Note in it that running is deferred, by the user's choice.

---

## Self-review notes

- Spec coverage by section:
  - §5.1 frames: Task 3. Sound: Task 4.
  - §5.2 speech: Task 7. §5.3 reel card: Task 7. §5.4 storage: Tasks 1 and 7.
  - §6.3 runtime: Tasks 5 and 6. §6.4 adapter: the slot is in Tasks 6 and 7; training is out of scope.
  - §7 consent and privacy: Tasks 1, 2 and 4.
  - §8 checks: Task 9. The fallback ladder: the Task 7 constants.
  - §9 is the user's call; it is not a task.
- Frames pass from `ScanService` to the sheet in memory only (`Pending.keep`), as OCR text does today. The queue is written only on Save.
