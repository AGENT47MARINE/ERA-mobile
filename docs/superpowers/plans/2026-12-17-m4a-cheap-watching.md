# M4A: Cheap watching and Health. Implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: use superpowers:executing-plans. Steps use checkbox (`- [ ]`) syntax.

**Goal:** ERA learns from cheap sources without an accessibility service: what plays (media sessions), allow-listed notification topics, app usage, a screenshots folder and your data exports. It shows all of it in a Seen log, with a pause switch per source, and measures its own load on You → Health.

**Architecture:** Every source turns what it saw into a `Seen` record. One writer, `SeenWriter` in `:brain`, stores it as an `items` row (when there is a thing) plus an `events` row. Brain, Ask and trees already learn from any `events` row (`SignalReader`). The writer checks consent and pause first. Android parts (notification listener, usage reader, folder scan, import picker, screens) stay thin over JVM-tested logic.

**Tech stack:** Kotlin 2.1.20, AGP 8.11.1, compileSdk 36, minSdk 31, Compose, WorkManager, ML Kit text recognition (already in the app), org.json.

**Spec:** `docs/PLAN.md` §5.1 (sources 2, 3, 4, 5, 9), R9.6, R9.11, the "ERA measures itself" section, the M4A row in §13; `docs/SYSTEM-DESIGN.md` "Health (R9.11)".

## Global Constraints
- Each source has a consent purpose that already exists: MEDIA, NOTIFICATIONS, APP_USAGE, IMPORTS, SCREENSHOTS. Notices and erasure SQL exist (`events("media")`, `events("notification")`, `events("usage")`, `events("import")`, `events("ocr")`), so each writer uses exactly those `source` values.
- Notifications: allow-listed apps only (Instagram, Chrome, music apps). Never messaging apps, never a message-style or call notification, never a text with a one-time code. Keep topics and handles only, never the notification text.
- Screenshots: the image is never copied. OCR runs while charging.
- Kept 90 days for events (PLAN §9). Data stays on the phone. No network.
- Pausing a source stops new records and keeps what is stored. Withdrawing consent deletes it (existing erasure).
- The Seen log opens behind the biometric prompt (PLAN: "needed to open the raw Seen log").
- Step-down (R9.11) pauses a rung. It never withdraws consent, because withdrawing deletes.

## Review Focus
1. A notification from Instagram that is a direct message (category MESSAGE or MessagingStyle) must leave no trace.
2. A source paused or withdrawn while its listener is running stops writing at once, with no restart needed.
3. A real Instagram or Takeout export that is large or oddly shaped must not crash or freeze the app (bounded reads, tolerant parsing).
4. Usage sessions across midnight, the device rebooting or a missing pause event must not create sessions of absurd length.
5. Deleting an item from the Seen log removes its events and the item, and the brain forgets it at the next rebuild.

---

### Task 1: Seen records, the writer, pauses and the log (`:brain`)
**Files:** create `brain/src/main/java/app/era/brain/Seen.kt`; test `brain/src/test/java/app/era/brain/SeenTest.kt`.
**Produces:**
- `data class Seen(source: String, app: String, kind: String, weight: Double, ts: Long, key: String? = null, title: String? = null, text: String? = null, url: String? = null, topics: List<String> = emptyList(), handles: List<String> = emptyList(), dwellMs: Long? = null)`
- `class SeenWriter(sql: Sql, zone: ZoneId, allowed: (String) -> Boolean)` where `allowed(source)` = consent granted and not paused. `fun write(s: Seen): Boolean` upserts the item by `item_key` (`last_seen`, `times_seen + 1`), inserts the event, and returns false when not allowed. `fun writeAll(list): Int` runs in one transaction.
- `object Pauses { fun paused(sql, source, now): Boolean; fun pause(sql, source, until: Long?); fun resume(sql, source); fun all(sql, now) }`. Stored in `model_state` as `watch.pause.<source>`; the source `"all"` pauses everything. `until = null` means until resumed.
- `object SeenLog { fun day(sql, start, end): List<Row>; fun forget(sql, itemId: Long?, eventId: Long) }`. `Row(eventId, itemId, ts, source, app, kind, title, why)`. `why` is plain words ("played 4 min", "notification topic", "used 12 min", "screenshot text", "from your Instagram export"). `forget` deletes the item's events and the item, or that one event when there is no item.
- `fun retain(sql, now)`: deletes events older than 90 days (PLAN §9).

**Tests:**
- `writesItemAndEvent`
- `repeatBumpsTimesSeen`
- `notAllowedWritesNothing`
- `pauseUntilExpires`
- `pauseAllCoversEverySource`
- `logSaysWhy`
- `forgetRemovesItemAndEvents`
- `retainDrops90DayOld`

### Task 2: Media sessions (`MediaTracker` + notification listener)
**Files:**
- Create `app/.../MediaTracker.kt` (pure) and `app/.../EraListener.kt` (`NotificationListenerService`, also used by Task 3).
- Manifest: the listener service with `BIND_NOTIFICATION_LISTENER_SERVICE`.
- Test `app/src/test/.../MediaTrackerTest.kt`.

**Produces:** `class MediaTracker(emit: (Seen) -> Unit)` with `meta(app, title, artist, durationMs, now)`, `playing(app, now)`, `paused(app, now)`. A track emits `Seen(source = "media", kind = "listened", key = "media:<app>:<title>|<artist>")` when it changes or stops, if it was heard for at least `MIN_MS = 30_000`. Weight is `STAYED_LONG` when heard for at least half its length or at least 3 min, otherwise `STAYED_SHORT`. The listener registers `MediaSessionManager.addOnActiveSessionsChangedListener` with its own component and feeds the controllers' metadata and playback state.

**Tests:**
- `shortPlayEmitsNothing`
- `longPlayEmitsStayedLong`
- `pausesAreNotCounted`
- `trackChangeEmitsPrevious`

### Task 3: Notification topics
**Files:** create `app/.../NotificationTopics.kt` (pure); `EraListener.onNotificationPosted` calls it; test `NotificationTopicsTest.kt`.
**Produces:** `fun read(pkg, category: String?, messaging: Boolean, title: String?, text: String?, now): Seen?`.
- Returns null when the app isn't allow-listed (`ALLOW`: Instagram, Chrome, YouTube, YouTube Music, Spotify, JioSaavn, Gaana, Wynk, Apple Music).
- Also null when `messaging`, when the category is `msg`, `call`, `email` or `social`, or when the text has a one-time code (4–8 digits near "OTP", "code" or "verification").
- Otherwise it keeps hashtags and @handles (at most 5 each) and the title's topic words without names. The result is `source = "notification"`, `kind = "notified"`, `weight = STAYED_SHORT`, no item.

**Tests:**
- `messagingAppIgnored` (com.whatsapp)
- `instagramDmIgnored` (messaging = true)
- `otpIgnored`
- `keepsHandlesAndTags`
- `neverKeepsText` (the full text is not in topics)

### Task 4: App usage
**Files:** create `app/.../UsageSessions.kt` (pure) and `app/.../UsageWork.kt` (worker every 6 h, reads `UsageStatsManager.queryEvents` since a cursor in `model_state`); manifest `PACKAGE_USAGE_STATS`; test `UsageSessionsTest.kt`.
**Produces:**
- `fun fold(events: List<Ev(pkg, type, ts)>, now): List<Session(pkg, start, end)>`, where `type` is RESUMED or PAUSED.
- A session with no end is closed after `MAX_SESSION_MS = 3 h` or at the next RESUMED of another app, whichever comes first.
- A session is split at midnight. Sessions under 5 s are dropped.
- Each becomes `Seen(source = "usage", kind = "session", app = pkg, weight = 0.0, dwellMs = …)` with no item.

**Tests:**
- `pairsResumePause`
- `unendedClosedByNextApp`
- `capsRunaway`
- `splitsAtMidnight`
- `dropsBlips`

### Task 5: Screenshots folder
**Files:** create `app/.../Screenshots.kt` (folder pick via `OpenDocumentTree`, persisted; charging-only worker; OCR via the app's existing ML Kit reader); test `ScreenshotsTest.kt` for the pure parts.
**Produces:**
- `fun isShot(name, mime): Boolean` (image mime, name has "screenshot" or the folder is the picked one).
- `fun clean(ocr): String?` (trims, drops lines under 3 chars, null when under 20 chars).
- Each new file since the cursor becomes an item `key = "shot:<docId>"`, `card_text = text`, plus an event `source = "ocr"`, `kind = "screenshot"`, `weight = SAVE_OR_LIKE`. At most `PER_RUN = 40`.

**Tests:**
- `screenshotNamesMatch`
- `tooLittleTextDropped`
- `textCleaned`

### Task 6: Instagram and Takeout imports
**Files:** create `brain/src/main/java/app/era/brain/Exports.kt` (pure; ported from laptop `engine/saves.py` `parse_instagram_export` and `engine/exports.py`); `app/.../ImportScreen` section with an `OpenDocument` picker for a .zip or .json, read with a 200 MB cap per file and 50 000 records; test `brain/src/test/.../ExportsTest.kt`.
**Produces:**
- `fun read(files: Map<String, () -> ByteArray>): List<Seen>`.
- Instagram:
  - `saved_posts.json` and `saved_collections.json` → kind `saved`, `SAVE_OR_LIKE`.
  - `liked_posts.json` → `liked`, `SAVE_OR_LIKE`.
  - `posts_viewed.json` and `videos_watched.json` → `viewed`, `STAYED_SHORT`.
  - Entries come from `string_map_data` or `label_values` (`href`, `timestamp`, author from `title`).
- Takeout Chrome `BrowserHistory.json` (`"Browser History": [{title, url, time_usec}]`) → `visited`, `STAYED_SHORT`; `chrome://` and `file://` are skipped.
- All records use `source = "import"`, `key = url`. The writer skips duplicates by `item_key` plus `ts`.

**Tests:**
- `instagramSaved`
- `instagramLikedAndViewed`
- `collectionsTolerated`
- `chromeHistory`
- `skipsLocalUrls`
- `badJsonIgnored`

### Task 7: Seen log, sources, pause tile
**Files:** create `app/.../SeenScreen.kt` (You → "What ERA saw today"; biometric gate like `Reveal`; rows grouped by source with why and Delete; date back/forward) and `app/.../PauseTile.kt` (`TileService` "Pause watching for 1 h"); modify `WatchSettings.kt` with a "Sources" card: per source its consent state, its Android access (notification access, usage access, folder), and a Pause switch; manifest tile service. Test: `PauseTextTest` for the status line (`"Paused until 14:30"`, `"Paused"`, `"On"`, `"Needs notification access"`).

### Task 8: Health and step-down
**Files:** create `app/.../Health.kt` (meter: `cpu.seconds` from `Process.getElapsedCpuTime` deltas recorded by each worker; `wake.count` +1 per worker run; `db.bytes` and `models.bytes` daily), `app/.../HealthScreen.kt` (You → Health: today and 7-day lines for storage, model minutes, wake-ups, processor seconds, suggestions shown/accepted per kind, and the battery line "Battery share: measure it with scripts/battery.ps1 over USB"), `brain/src/main/java/app/era/brain/StepDown.kt` (pure), `scripts/battery.ps1`; test `brain/src/test/.../StepDownTest.kt`.
**Produces:**
- `StepDown.decide(days: List<Load(cpuSeconds, wakes)>, on: List<String>): String?`. It returns the highest rung that is on and not paused when the last two days are both over the limit (`CPU_LIMIT = 600` s/day, `WAKE_LIMIT = 96`/day).
- The ladder, highest first, is `["ocr", "notification", "media", "usage"]`. The caller pauses that source with no end date and queues the notice "ERA paused <source> to save battery. Turn it back on in You → Sources."
- `battery.ps1` runs `adb shell dumpsys batterystats --reset`, then after a run it reads `dumpsys batterystats app.era.android` and prints ERA's mAh and its percent share.

**Tests:**
- `oneBadDayNothing`
- `twoBadDaysPausesTopRung`
- `skipsRungsAlreadyOff`
- `nothingLeftReturnsNull`

---
Final: full suite (`./gradlew.bat testDebugUnitTest :app:assembleDebug`), then one fresh reviewer on the most capable model over `b6ffb44..HEAD`, one fix pass, then push to main (the user asked for main).
