# ERA for Android — System Design

| | |
|---|---|
| Status | Final, ready for M0 |
| Date | 7 December 2026, scope update 10 December 2026 (Context Wallet, Context trees, Action tasks, consent; PLAN.md R6), backup design 11 December 2026 (PLAN.md R7.3, §4.4), automations and agents 13 December 2026 (PLAN.md R8, §3.6), schema v3 tables `collections` and `file_index` 14 December 2026, routines, suggestions and trust 14 December 2026 (PLAN.md R9, §3.7) |
| Companion to | [PLAN.md](PLAN.md), which holds *what* we build and why. This document covers *how* it is built |
| Install | **USB only** (adb from Android Studio or the install script). No Play Store, no download links, no wireless debugging |

Every number marked *(est.)* is an estimate to be confirmed in M0. Section 9 lists what to revisit as the system grows.

---

## 1. Requirements

### 1.1 Functional

| ID | Requirement |
|---|---|
| F1 | Watch Instagram and Chrome through the accessibility service: what is on screen, how long you stay, what you search for |
| F2 | Receive shares from any app and turn them into grounded cards |
| F3 | Read now-playing media sessions, allow-listed notifications and usage stats |
| F4 | Import the Instagram data export and Google Takeout Chrome history |
| F5 | Turn events into interests, taste clusters, taste-model weights and time-of-day profiles |
| F6 | Fetch a fixed list of public feeds and rank them with your profile into For You, alongside resurfaced items and weekly insights |
| F7 | Ask: answer questions over saves and seen items, including visual memory search |
| F8 | You: interests and topic sliders, pause sources, view the Seen log, consent centre, export, delete everything |
| F9 | Two home-screen widgets |
| F10 | A developer screen: live events, the adapter's view of the screen, recording snapshots, health |
| F11 | **Context Wallet:** compressed, editable context lines with keywords; a vault of document cards and sensitive values read from scans, shares and picked files, checked by code, masked, revealed only after a biometric check; expiry and due-date reminders |
| F12 | **Context trees:** join dots (saves, notes, feed stories, context lines, watched items) into an aim with branches, links and a checked reading; suggest and grow; share through the share sheet |
| F13 | **Action tasks:** recipe-based plans, questions answered from context first, approvals with a biometric check, reminders, calendar, drafts, in-app browser forms and UPI handoff, an outside log |
| F14 | **Consent:** a notice and a switch per purpose, a consent log, withdrawal that deletes the purpose's data, export and erasure (DPDP) |
| F15 | **Automations and agents (R8):** plain-word jobs with a time, save, Wallet-date or new-file trigger and a notify, remind, brief, agent or collection action; signed, fired exactly once, interruptions rationed; five on-phone agents writing cards |
| F16 | **Routines, suggestions and trust (R9):** ERA mines repeats and offers jobs; prepares tasks and lists up to your approval; a trust ladder per routine; moments; Autofill from the Wallet; bills from business messages; one ranked suggestion queue; a health panel; static embeddings and a single-model night shift |

### 1.2 Non-functional

| Area | Target |
|---|---|
| Privacy | No personal data leaves the phone. Raw screen text and screenshots never reach disk, except sealed Reel frames (≤ 24 h). Vault values reach no model, log or export unasked: they travel as placeholders |
| Safety of actions | No `commit` or `pay` step without your approval and a biometric check. ERA never handles a UPI PIN, CVV, OTP or banking password |
| Battery | ERA ≤ 5 % per day in total. The real-time path ≤ 3 % |
| Smoothness | Zero visible jank in Instagram or Chrome. The real-time path ≤ 50 ms CPU per settled screen, off the main thread |
| Ask latency | Search results ≤ 300 ms. Grounded answer ≤ 15 s *(est.)* |
| App start | For You is shown from cache ≤ 1 s |
| Memory | Main process ≤ 250 MB (≤ 350 MB while the in-app browser is open). ML process ≤ 2.8 GB peak with the default models, ≤ 3.2 GB while the 4B vault filler runs alone overnight, holding one generative model at a time |
| Storage | Models ~5 GB (~2.5 GB for the text, vision and embedding models, plus ~2.5 GB for the 4B vault reader), data ≤ 300 MB at 90 days *(est.)* |
| Reliability | The accessibility service survives reboots and app updates. No event loss beyond the last 2 s on a crash. Deferred work is resumable and idempotent |
| Offline | Everything works offline except fetching the feeds and web steps of tasks. Wallet answers work offline |

### 1.3 Constraints

- One developer, personal use, sideloaded.
- **Installed over USB with adb only.**
- Phones with 8–12 GB RAM and no usable NPU, Android 12–16 (minSdk 31, targetSdk 36).
- Kotlin, Jetpack Compose, Glance. No backend.
- Built in this order: Context Wallet (M1), Context trees (M2), Action tasks (M3), then watching (M4). The first three must work with **no accessibility service at all** (PLAN.md R6.11).
- The desktop repo (`ERA-MISC`) supplies the algorithms and thresholds, not the code.

---

## 2. High-level design

### 2.1 Processes and components

The app runs as **two Linux processes**.

```
┌──────────────────────────── process: app.era.android (main) ──────────────────────────────┐
│                                                                                           │
│  OBSERVE                         CORE                                PRESENT              │
│  ┌──────────────────────┐       ┌──────────────────────────────┐    ┌──────────────────┐  │
│  │ EraAccessibility     │──────▶│ Capture pipeline             │    │ Compose UI       │  │
│  │  Service (M4)        │       │  settle → adapter → dwell →  │    │ For You · Ask ·  │  │
│  │  ├ InstagramAdapter  │       │  OCR? → extract → EventWriter│    │ Wallet · Trees · │  │
│  │  └ ChromeAdapter     │       └──────────────┬───────────────┘    │ Tasks · You · Dev│  │
│  │ EraNotification      │                      │                    └────────▲─────────┘  │
│  │  Listener (+media)   │──────────────────────┤                             │            │
│  │ ShareReceiverActivity│──────────────────────┤        ┌────────────────────┴─────────┐  │
│  │ DocumentScanner      │──────────────────────┤        │ Brain                        │  │
│  │ UsageCollector       │──────────────────────┤        │ Interests · TasteMap ·       │  │
│  │ ImportService        │──────────────────────┤        │ TasteModel · Ranker · Ask ·  │  │
│  │ ScreenCaptureService │ (fallback, FGS)      │        │ Cards · Resurfacer · Insights│  │
│  └──────────────────────┘                      │        ├──────────────────────────────┤  │
│                                                │        │ ContextWallet                │  │
│                                                │        │  ContextLines · Keywords ·   │  │
│                                                │        │  ContextPack · Vault ·       │  │
│                                                │        │  Placeholders                │  │
│                                                │        │ Trees  (engine, reading,     │  │
│                                                │        │         share)               │  │
│                                                │        │ Tasks  (recipes, runner,     │  │
│                                                │        │         approvals, executors)│  │
│                                                │        │ Consent (notice, log, erase) │  │
│                                                ▼        └──────────────┬───────────────┘  │
│                                   ┌──────────────────┐                 │                  │
│                                   │ Store            │◀────────────────┤                  │
│                                   │ SQLCipher+FTS5   │   ┌─────────────┴──────────────┐   │
│                                   │ VectorIndex(int8)│   │ Work: NightlyPipeline      │   │
│                                   │ FrameVault       │   │ (WorkManager slices)       │   │
│                                   │ Keystore keys:   │   │ FeedRefresh · Retention ·  │   │
│                                   │  db · vault ·    │   │ TaskRunner tick · Reminders│   │
│                                   │  per-task        │   └─────────────┬──────────────┘   │
│                                   └──────────────────┘                 │                  │
│  PublicFetcher (allow-list) ◀── FeedRefresh, share previews            │                  │
│  TaskBrowser (WebView, visible) ◀── operate/research steps             │                  │
│  Intents out ──▶ calendar · alarm · maps · share drafts · upi://pay    │                  │
│  Glance widgets ◀── WidgetSnapshot                                     │ binder (AIDL)    │
└────────────────────────────────────────────────────────────────────────┼──────────────────┘
                                                                         ▼
┌──────────────────────────── process: app.era.android:ml ──────────────────────────────────┐
│  MlService (bound, stateless): llama.cpp JNI (text, vision, 4B filler) · LiteRT-LM (embed)│
│  one generative model loaded at a time · idle unload after 120 s · no DB, no network      │
│  never receives a vault value: only placeholders and masked forms                         │
└───────────────────────────────────────────────────────────────────────────────────────────┘
```

**Why two processes.** llama.cpp runs native code that allocates gigabytes. An out-of-memory kill or a native crash in that code must not take down the accessibility service, which the user would then have to re-enable by hand. The `:ml` process is **stateless compute**: text, frames or questions go in, and JSON or vectors come out. Only the main process ever opens the database or holds keys. When memory runs low, Android kills the `:ml` process first.

ML Kit OCR stays in the main process. It is small and fast, and the real-time path needs it.

### 2.2 Data flows

**A. Real-time capture** (screen on, Instagram or Chrome in front):
```
AccessibilityEvent ──▶ Settler (500 ms quiet) ──▶ Adapter.parse(root) ──▶ ScreenRead
   ──▶ DwellTracker (item on screen, start/stop) ──▶ [text thin?] takeScreenshot → OCR
   ──▶ Extractor (topics, handles, hashtags, key phrases, language; rules + lexicon, no LLM)
   ──▶ EventWriter (batched every 2 s or 50 events) ──▶ events, items (+FTS)
   ──▶ [Reel, dwell ≥ 3 s, under the frame budget] FrameVault.seal(frames) ──▶ frame_queue
   ──▶ LiveBus (SharedFlow) ──▶ Dev screen, Seen today strip
```

**B. Share:**
```
ShareReceiverActivity ──▶ saves(status=queued) ──▶ jobs(kind=card)
   ──▶ [if a URL] PublicFetcher preview (og/meta) ──▶ NightlyPipeline, or right away if charging
   ──▶ MlService.generateJson(card schema) ──▶ ground() ──▶ cards + vector ──▶ event(kind=shared, 1.0)
```
Shared items are processed **immediately** when the phone is charging. Otherwise the card shows "reading tonight" with the preview filled in.

**C. Nightly pipeline** (charging + idle + cool, in 9-minute WorkManager slices):
```
frames → tags + image vectors  ▸  cluster the day's events → labels  ▸  embed new items/saves/feed  ▸
interests + time-slot profiles  ▸  recluster taste map  ▸  retrain taste model (+ ranker, gated)  ▸
fetch + rank feed  ▸  weekly insight (Sundays)  ▸  widget snapshot  ▸  retention sweep
```

**D. Ask:**
```
query ──▶ Understand (rules → MlService small JSON) ──▶ Retrieval (FTS5 BM25 ∥ text vectors ∥ frame image vectors) ──▶ RRF
   ──▶ Choose (clear match / closest) ──▶ MlService.generateJson(answer schema, passages) ──▶ ground ──▶ UI
```
With the embedding table (R9.4, M6C): meaning votes 1, words and titles 0.3, over k = 10. Without it, word vectors are too weak to lead and the votes stay equal over k = 60. *Choose* uses a coverage per item: the share of the question's topic words it holds, or, if higher, how far it stands out by meaning in this pool (a quarter per standard deviation above the mean, at most 0.75). The cap sits below "sure" (0.8), so a match by meaning alone, such as a Hindi question about an English save, is shown among the closest and never as "this is it". These numbers come from the laptop comparison in `scripts/m6c/RESULTS.md`.

**E. Feed:**
```
FeedRefresh (every 6 h while on Wi-Fi, plus nightly) ──▶ PublicFetcher(allow-listed RSS) ──▶ feed_items
   ──▶ embed (nightly, or in small batches while charging) ──▶ score ──▶ cached order
On open: cached order × current time-slot factor (cheap re-rank, no model)
```

**F. Vault document** (Context Wallet layer 3):
```
Scan (ML Kit Document Scanner) / share / pick ──▶ consent check (vault on?) ──▶ jobs(kind=vault_read)
   ──▶ text: PDF text layer, or OCR (ML Kit) for photos and scans ──▶ Candidate signals (words, identifiers)
   ──▶ MlService.generateJson(fill schema: quote then value, logprobs) ──▶ VaultVerifier
       (quote in text · value in quote · Verhoeff / PAN / passport formats · labelled DOB rule · confidence bands)
   ──▶ vault_cards (number sealed with the vault key, number_masked, status auto|review)
   ──▶ ContextLines: commitment line ("Car insurance renews by 13 Dec"), keywords, never the number
```
Runs at once while charging, otherwise the card shows "reading tonight". The 4B filler only runs in the nightly slice.

**G. Context lines** (Context Wallet layer 2, nightly):
```
kept evidence (events, saves, cards, vault commitments, trees, feedback, your edits)
   ──▶ derive lines per family (caps, decay, merge duplicates; your lines locked) ──▶ keywords (TF-IDF + entities)
   ──▶ context_lines (each with evidence ids) ──▶ ContextPack.build(purpose, query, tokenBudget) for Ask / Trees / Tasks
```

**H. Context tree:**
```
dots (saves, notes, stories, context lines, watched items) ──▶ vectors ──▶ z-scores against your library
   ──▶ branches (connected at OUT_Z, long chains split) ──▶ links (nearest 2 in-branch, ≤ 3 bridges) ──▶ signals
   ──▶ [charging] gists + quotes (own_words check) ──▶ reading (playbook + ContextPack) ──▶ sentence checks
   ──▶ tree_readings (each kept sentence with the dots it rests on); plain reading from counts until then
```

**I. Action task:**
```
goal / tree / vault card ──▶ RecipePicker (text model + rules) ──▶ fill blanks (ContextPack, placeholders) ──▶ RecipeValidator
   ──▶ TaskRunner loop: settle questions (context first → ask or assume) ──▶ start ready steps ──▶ executors
       remind/schedule ─▶ notification · calendar/alarm intents          (reversible, no approval)
       write           ─▶ document in ERA                                (reversible)
       message         ─▶ draft via share intent; you tap Send           (commit, your turn)
       operate         ─▶ TaskBrowser fills fields, stops at the final button ─▶ approval + biometric
       pay             ─▶ PaymentSafetyCheck ─▶ approval + biometric ─▶ upi://pay intent ─▶ your UPI app (your PIN)
                           ─▶ result (success/failure/cancelled) ─▶ task + vault card marked paid on success
   ──▶ every outside effect ──▶ outside_log (hash-chained, sealed)
```
Vault values are swapped in for their placeholders only inside `TaskBrowser.fill()` and `UpiHandoff.launch()`, after the biometric check, and never written back to the task record.

### 2.3 Internal contracts

There is no HTTP server. The desktop's FastAPI brain becomes plain Kotlin interfaces inside one process, plus one AIDL interface to `:ml`.

```kotlin
// observe/
interface AppAdapter {
    val packageName: String
    val version: Int
    fun parse(root: AccessibilityNodeInfo, event: AccessibilityEvent): ScreenRead?
}
data class ScreenRead(
    val app: String, val surface: Surface, val itemKey: String?,     // handle+caption hash or canonical URL
    val handle: String?, val caption: String?, val hashtags: List<String>,
    val url: String?, val title: String?, val isAd: Boolean,
    val textChars: Int, val skip: SkipReason?                        // INCOGNITO, SECURE, DM, DENYLISTED_DOMAIN
)
interface EventSink { fun emit(e: ObservedEvent) }                  // non-blocking; EventWriter batches

// brain/
interface Extractor { fun extract(read: ScreenRead, ocrText: String?): Extraction }
interface Ranker { fun rank(cands: List<Candidate>, ctx: RankContext): List<Scored> }   // includes "because" reasons
interface Retrieval { fun search(q: ParsedQuery, k: Int = 30): List<Hit> }

// feed/
interface PublicFetcher { suspend fun get(url: String): FetchResult }   // refuses hosts that are not allow-listed

// wallet/
interface ContextPack { fun build(purpose: Purpose, query: String?, tokenBudget: Int): Pack }   // rules first; logs line ids only
interface Vault {
    fun add(doc: DocumentInput): VaultCard?                            // read, fill, verify; null = no card
    fun cards(filter: CardFilter): List<MaskedCard>                    // numbers always masked
    suspend fun reveal(cardId: Long, auth: BiometricResult): RevealedValue  // 30 s, never logged
    fun placeholder(cardId: Long, field: Field): Placeholder           // ⟦PAN_1⟧
}
interface PlaceholderResolver { suspend fun resolve(p: Placeholder, auth: BiometricResult): CharArray }  // TaskBrowser and UpiHandoff only

// trees/
interface Trees {
    fun create(aim: String, dots: List<DotRef>): TreeId
    fun addDots(tree: TreeId, dots: List<DotRef>)
    fun read(tree: TreeId): ReadingJob                                 // charging-gated; plain reading until done
    fun suggest(tree: TreeId): List<Suggestion>
    fun share(tree: TreeId, form: ShareForm, switches: ShareSwitches): SharePreview
}

// tasks/
interface Recipes { fun pick(goal: Goal, ctx: Pack): Plan }             // validated step graph, ≤ 20 steps, ≤ 8 questions
interface TaskRunner { fun start(task: TaskId); fun answer(q: QuestionId, a: Answer); suspend fun approve(a: ApprovalId, auth: BiometricResult) }
interface Executor { suspend fun run(step: StepCopy): Outcome }         // never writes the task; returns an outcome
interface UpiHandoff { suspend fun launch(req: UpiRequest, auth: BiometricResult): UpiResult }  // SUCCESS, FAILURE, CANCELLED, UNKNOWN
interface OutsideLog { fun append(entry: OutsideEntry): Long }          // hash-chained

// consent/
interface Consent { fun granted(p: Purpose): Boolean; fun grant(p: Purpose, notice: Int); fun withdraw(p: Purpose, erase: Boolean) }

// models/ — AIDL, implemented in :ml
interface IMlService {
    String generateJson(String modelId, String prompt, String jsonSchema, int maxTokens);
    byte[] embed(in String[] texts);                       // int8, 256-d each
    String tagFrame(in SharedMemory frame, String schema);
    byte[] embedImage(in SharedMemory frame);              // EmbeddingGemma 2, same 256-d space as embed()
    MlStatus status();                                     // loaded model, RAM, last error
}
```

Inside `:ml`, each model ID maps to a runtime:
- **llama.cpp:** the text and vision GGUF models. CPU by default; OpenCL GPU only on a detected Adreno 7xx/8xx.
- **LiteRT-LM:** EmbeddingGemma 2, and Gemma-4-E2B if it wins M0.
- **ExecuTorch (Vulkan):** prompt reading, only on Mali-GPU phones.

The caller never knows which runtime served it.

`ObservedEvent` matches the `events` table (§3.1). Every model output is parsed against a schema. Invalid output is retried once, then the job is marked `failed_soft` and skipped. Models propose, code decides.

### 2.4 Storage choices

| Data | Choice | Why |
|---|---|---|
| Structured data, full-text search | **SQLCipher for Android** (`net.zetetic:sqlcipher-android`) through Room. WAL mode, FTS5 | Encrypted at rest, real FTS5, BM25 ranking. M1 confirms that FTS5 is compiled in |
| Vectors | Sealed int8 flat files plus an in-memory index | ≤ 150k vectors × 256 B ≈ 38 MB. Brute-force search takes ≤ 40 ms *(est.)*, the same approach as the desktop's `engine/vectors.py`. No extra dependency |
| Reel frames | `FrameVault`: one file per frame, AES-GCM with its own key, wrapped by the Keystore | Deleting the key destroys the frame |
| Keys | Android Keystore (StrongBox if present). The DB key is wrapped by a Keystore AES key. `setUserAuthenticationRequired(false)` for the DB key; `true` (biometric-strong or device credential, short validity) for the **vault key**, the approval key and the Seen-log, export and delete key. One extra key per task, wrapped by the DB key | The DB must open in the background for the accessibility service and nightly work. Vault values, approvals and sensitive views need you present |
| Vault values | Column-level encryption inside SQLCipher (double encryption) with a **Keystore RSA-OAEP key pair**: each value gets its own AES-GCM key, wrapped with the public key. The private key needs a biometric check (`setUserAuthenticationRequired(true)`) | Sealing with the public key needs no unlock, so the nightly filler can store new vault cards while you sleep. Only opening a value needs you present *(confirmed in M1)* |
| Scanned originals | Optional sealed files under the vault key | Only if you choose "keep the original" |
| Backup copies of vault values | Each vault value is sealed a second time to a **backup key pair** (RSA-OAEP 3072 + AES-GCM, the same `Sealer`), created in software when you first set up backups. Its public half is stored in the database; its private half exists only encrypted under your backup passphrase (§4.4) | A backup can carry vault values without opening them, and a new phone can open them without the old phone's Keystore. Cost: a second sealed copy per value, and a passphrase you must not lose |
| Models | App-internal `files/models/`, checked against SHA-256 | Delivered over USB (§7) |
| Settings | DataStore (Proto) | Non-secret switches only |
| Widget data | A small sealed snapshot file | Widgets never query the DB directly |

---

## 3. Deep dive

### 3.1 Data model

```sql
-- observed reality
CREATE TABLE items (
  id INTEGER PRIMARY KEY, app TEXT NOT NULL, item_key TEXT NOT NULL UNIQUE,
  url TEXT, handle TEXT, title TEXT, card_text TEXT, text_alt TEXT,        -- text_alt = romanised copy
  lang TEXT, first_seen INTEGER, last_seen INTEGER, times_seen INTEGER DEFAULT 1,
  vec_row INTEGER, label TEXT, is_ad INTEGER DEFAULT 0
);
CREATE VIRTUAL TABLE items_fts USING fts5(title, card_text, text_alt, content='items', content_rowid='id');

CREATE TABLE events (
  id INTEGER PRIMARY KEY, ts INTEGER NOT NULL, app TEXT, surface TEXT, kind TEXT NOT NULL,
  item_id INTEGER REFERENCES items(id), dwell_ms INTEGER, weight REAL NOT NULL,
  topics TEXT, handles TEXT, lang TEXT, source TEXT NOT NULL, slot INTEGER         -- slot = 0..7 (weekday/weekend × 4 parts of day)
);
CREATE INDEX ev_ts ON events(ts); CREATE INDEX ev_item ON events(item_id);

-- explicit
CREATE TABLE saves (id INTEGER PRIMARY KEY, item_id INTEGER, shared_at INTEGER, status TEXT, kind TEXT, raw_ref TEXT);
CREATE TABLE cards (save_id INTEGER PRIMARY KEY, schema_v INTEGER, json TEXT, quotes TEXT, grounded INTEGER);

-- profile
CREATE TABLE interests (category TEXT, slot INTEGER, score REAL, updated INTEGER, PRIMARY KEY(category, slot)); -- slot -1 = overall
CREATE TABLE taste_clusters (id INTEGER PRIMARY KEY, name TEXT, centroid BLOB, w4 REAL, w45 REAL, w365 REAL, updated INTEGER);
CREATE TABLE entities (id INTEGER PRIMARY KEY, kind TEXT, name TEXT, name_alt TEXT, apps TEXT, score REAL, last_seen INTEGER); -- creators/brands/places/topics, for combining apps
CREATE TABLE model_state (name TEXT PRIMARY KEY, version INTEGER, blob BLOB, metrics TEXT, promoted_at INTEGER); -- taste model, ranker
-- Context Wallet layer 2 (replaces the old memory table)
CREATE TABLE context_lines (id INTEGER PRIMARY KEY, family TEXT NOT NULL, text TEXT NOT NULL, text_alt TEXT,
  origin TEXT NOT NULL, locked INTEGER DEFAULT 0, private INTEGER DEFAULT 0, weight REAL, evidence TEXT, updated INTEGER);
  -- family: about|taste|people|places|goals|routines|rules|keywords|trees|commitments; origin: learned|yours
CREATE TABLE context_tombstones (text_key TEXT PRIMARY KEY, deleted INTEGER);   -- never learn a deleted line again
CREATE TABLE context_history (id INTEGER PRIMARY KEY, line_id INTEGER, before TEXT, after TEXT, ts INTEGER);
CREATE TABLE rules (id INTEGER PRIMARY KEY, text TEXT, category TEXT, effect REAL); -- "less cricket"

-- Context Wallet layer 3 (vault)
CREATE TABLE vault_cards (id INTEGER PRIMARY KEY, key TEXT UNIQUE, type TEXT, section TEXT, title TEXT, summary TEXT,
  holder TEXT, issuer TEXT, number_sealed BLOB, number_masked TEXT, amount TEXT,
  issue_date TEXT, expiry_date TEXT, due_date TEXT, score REAL, sources TEXT,
  status TEXT, confidence TEXT, evidence TEXT, filler TEXT, mine INTEGER, paid_at INTEGER);  -- evidence quotes stored masked
CREATE TABLE vault_values (placeholder TEXT PRIMARY KEY, kind TEXT, value_sealed BLOB, masked TEXT, card_id INTEGER);
-- Backups (PLAN.md R7.3, §4.4). number_backup / value_backup: the same value sealed to the backup public key;
-- NULL until backups are set up (columns added by an ALTER TABLE migration in the backup milestone)
--   ALTER TABLE vault_cards ADD COLUMN number_backup BLOB;
--   ALTER TABLE vault_values ADD COLUMN value_backup BLOB;
CREATE TABLE backup_key (id INTEGER PRIMARY KEY CHECK (id = 1), key_id TEXT, public_key BLOB,
  private_wrapped BLOB, kdf TEXT, created INTEGER);   -- private_wrapped: PKCS#8 encrypted under the Argon2id passphrase key
CREATE TABLE backup_log (id INTEGER PRIMARY KEY, ts INTEGER, action TEXT, file_name TEXT, bytes INTEGER, result TEXT); -- no content
CREATE TABLE card_checked (source_hash TEXT PRIMARY KEY, ts INTEGER, reason TEXT);
CREATE TABLE card_labels (id INTEGER PRIMARY KEY, card_id INTEGER, verdict TEXT, prior_status TEXT, ts INTEGER);

-- Context trees (desktop schema, context/tree.py)
CREATE TABLE trees (id TEXT PRIMARY KEY, title TEXT, purpose TEXT, created INTEGER, updated INTEGER, origin TEXT, settings TEXT);
CREATE TABLE tree_dots (id INTEGER PRIMARY KEY, tree TEXT, kind TEXT, ref TEXT, uid TEXT, title TEXT, text TEXT,
  gist TEXT, quote TEXT, at INTEGER, added_by TEXT, vec BLOB, meta TEXT, branch INTEGER, UNIQUE(tree, uid));
CREATE TABLE tree_links (tree TEXT, a INTEGER, b INTEGER, kind TEXT, reason TEXT, strength REAL, z REAL, named_by TEXT,
  PRIMARY KEY(tree, a, b));
CREATE TABLE tree_readings (id INTEGER PRIMARY KEY, tree TEXT, json TEXT, signature TEXT, by TEXT, created INTEGER);

-- Action tasks
CREATE TABLE tasks (id TEXT PRIMARY KEY, goal TEXT, recipe TEXT, autonomy TEXT, spend_limit TEXT, state TEXT,
  next_line TEXT, ground TEXT, counters TEXT, key_wrapped BLOB, created INTEGER, updated INTEGER);
CREATE TABLE task_steps (task TEXT, id TEXT, kind TEXT, effect TEXT, title TEXT, after TEXT, needs TEXT, state TEXT,
  tool TEXT, args_sealed BLOB, result TEXT, tries INTEGER DEFAULT 0, next_at INTEGER, PRIMARY KEY(task, id));
CREATE TABLE task_questions (task TEXT, id TEXT, type TEXT, text TEXT, options TEXT, suggested TEXT, critical INTEGER,
  answer TEXT, answered_by TEXT, asked_at INTEGER, PRIMARY KEY(task, id));       -- answered_by: you|context|default
CREATE TABLE task_approvals (id INTEGER PRIMARY KEY, task TEXT, step TEXT, card TEXT, state TEXT, expires INTEGER, ts INTEGER);
CREATE TABLE outside_log (id INTEGER PRIMARY KEY, task TEXT, ts INTEGER, kind TEXT, target TEXT, detail_sealed BLOB,
  prev_hash BLOB, hash BLOB);                                                     -- page, form, draft, calendar, upi

-- consent
CREATE TABLE consent_log (id INTEGER PRIMARY KEY, purpose TEXT, action TEXT, notice_version INTEGER, ts INTEGER,
  prev_hash BLOB, hash BLOB);                                                     -- action: grant|withdraw|erase

-- automations and agents (schema v3, PLAN.md R8, §3.6)
CREATE TABLE automations (id TEXT PRIMARY KEY, request TEXT, name TEXT, trigger_json TEXT, action_json TEXT,
  flags TEXT, created INTEGER, signature BLOB,                                   -- HMAC (era.jobs) over the fixed fields above
  enabled INTEGER DEFAULT 1, next_at INTEGER, last_result TEXT);                 -- runtime state: not signed
CREATE TABLE automation_fires (job_id TEXT, fire_key TEXT, ts INTEGER, outcome TEXT,
  PRIMARY KEY(job_id, fire_key));                                                 -- claimed before the action runs
CREATE TABLE notify_queue (id INTEGER PRIMARY KEY, kind TEXT, template TEXT, fields_json TEXT, created INTEGER,
  delivered INTEGER);                                                             -- typed fields only, never a file's text
CREATE TABLE agent_cards (key TEXT PRIMARY KEY, agent TEXT, title TEXT, body_json TEXT, priority INTEGER,
  created INTEGER, expires INTEGER);                                              -- e.g. brief:2026-12-14
CREATE TABLE collections (name TEXT, save_id INTEGER, added INTEGER,
  PRIMARY KEY(name, save_id));                                                    -- saves a "file into a collection" job put away
CREATE TABLE file_index (folder TEXT, file_key TEXT, name TEXT, size INTEGER, seen INTEGER,
  PRIMARY KEY(folder, file_key));                                                 -- file versions already seen in a picked folder; names only

-- routines, suggestions and trust (schema v4, PLAN.md R9, §3.7)
CREATE TABLE routine_candidates (key TEXT PRIMARY KEY, pattern TEXT, trigger_json TEXT, action_json TEXT, evidence_json TEXT,
  strength REAL, state TEXT, declines INTEGER DEFAULT 0, muted_until INTEGER, job_id TEXT, first_seen INTEGER, updated INTEGER);
CREATE TABLE suggestions (id INTEGER PRIMARY KEY, kind TEXT, key TEXT UNIQUE, payload_json TEXT, score REAL,
  state TEXT, created INTEGER, shown INTEGER, expires INTEGER);                    -- state: waiting|shown|accepted|declined|expired
CREATE TABLE suggestion_stats (kind TEXT PRIMARY KEY, shown INTEGER, accepted INTEGER, declined INTEGER, streak INTEGER, quiet_until INTEGER);
ALTER TABLE automations ADD COLUMN trust INTEGER DEFAULT 1;                       -- 1 suggest · 2 prepare · 3 do with undo · 4 quiet; not signed
ALTER TABLE automations ADD COLUMN trust_json TEXT;                               -- counters; the ceiling is in the signed flags
CREATE TABLE named_places (label TEXT PRIMARY KEY, kind TEXT, key_hash BLOB);     -- HMAC of a Wi-Fi name; never the name or a location
CREATE TABLE sms_seen (hash BLOB PRIMARY KEY, ts INTEGER);                        -- de-duplication only; no text

-- output and feedback
CREATE TABLE feed_items (id INTEGER PRIMARY KEY, url TEXT UNIQUE, source TEXT, category TEXT, title TEXT, summary TEXT,
  published INTEGER, vec_row INTEGER, base_score REAL, reasons TEXT, shown INTEGER DEFAULT 0, fetched INTEGER);
CREATE TABLE feedback (id INTEGER PRIMARY KEY, target_kind TEXT, target_id INTEGER, action TEXT, ts INTEGER, slot INTEGER);

-- machinery
CREATE TABLE frame_queue (id INTEGER PRIMARY KEY, item_id INTEGER, path TEXT, wrapped_key BLOB, created INTEGER, attempts INTEGER DEFAULT 0);
CREATE TABLE jobs (id INTEGER PRIMARY KEY, kind TEXT, ref_id INTEGER, priority INTEGER, state TEXT, attempts INTEGER DEFAULT 0,
  next_at INTEGER, last_error TEXT, UNIQUE(kind, ref_id));                -- idempotent: one job per (kind, ref)
CREATE TABLE health (day INTEGER, key TEXT, value REAL, PRIMARY KEY(day, key)); -- counters only, no content
```

Retention runs nightly:

| Data | Rule |
|---|---|
| `events` | Deleted after 90 days |
| `feed_items` | Deleted after 14 days unless saved |
| `frame_queue` | Deleted after 24 h, processed or not |
| `feedback` | Deleted after 1 year |
| `items` | Deleted when no events, saves, tree dots or feedback still refer to them |
| `context_lines` (learned) | Re-derived nightly; a line with no evidence left disappears |
| `vault_cards`, `vault_values`, `trees`, `tasks` | Kept until you delete them; withdrawing the purpose's consent deletes them |
| `tree_readings` | 5 per tree |
| `outside_log` | 1 year, kept when a task is deleted |
| `consent_log` | For the life of the install |
| `automations` | Kept until you delete them; withdrawing the Automations consent deletes them with their fires, queue and agent cards |
| `automation_fires` | 1 year, at most 5,000 keys per job (a key older than its trigger can recur is safe to drop) |
| `notify_queue` | Delivered items after 7 days |
| `agent_cards` | At their expiry (a brief after 20 h, a weekly digest after 6 days) |
| `collections` | Kept until you delete them; withdrawing Automations or Saves deletes them |
| `file_index` | Kept until you withdraw Automations, which deletes it (deleting one job leaves it, so the folder is not re-announced) |
| `routine_candidates` | Until accepted, or 180 days without a new occurrence; withdrawing Routines deletes them |
| `suggestions` | At their expiry (3 days for a prepared item, 7 for the rest); answered ones after 30 days |
| `suggestion_stats` | Kept; deleted with Routines |
| `named_places`, `sms_seen` | Until you remove the place or withdraw the purpose; `sms_seen` 90 days |

### 3.2 The capture pipeline

| Stage | Detail |
|---|---|
| Service config | `packageNames = com.instagram.android, com.android.chrome`. Event types: window state and content changed, view scrolled, view text changed. Flags: `flagReportViewIds`, `canRetrieveWindowContent`, `canTakeScreenshot`. `notificationTimeout = 100` |
| Settler | Each new event resets a 500 ms timer. Work starts only when the screen has been still for 500 ms. This drops roughly 95 % of events *(est.)* |
| Adapter | Walks the node tree once (depth ≤ 25, ≤ 400 nodes), recycles nodes, and fills `ScreenRead`. Tries `skip` checks first (DM screen, Incognito, `FLAG_SECURE`, a deny-listed domain) and stops early on a match |
| Dwell | One active `itemKey` at a time. Dwell = time on screen with the screen on and the app in front. It closes on change, screen off or app switch. A "rewatch" is the same Reel key seen again within 10 minutes |
| OCR | Only if `textChars < 40`, or the screen is a Reel without a caption. `takeScreenshot` on the display, cropped to the content area, then ML Kit. At most 1 OCR per 2 s and at most 600 per day |
| Extractor | Rules and a lexicon only: hashtag splitting and transliteration, @handles, the Chrome query from the URL, key phrases (TF-IDF against a shipped background list), language from the script. Ported from the desktop's `engine/lexicon.py` approach |
| Frames | Reel with dwell ≥ 3 s, `textChars < 40`, and under the **daily frame budget**: 1 frame normally, 3 if dwell ≥ 8 s or a rewatch. **At most 150 frames a day.** Frames are 512 px JPEGs, sealed. At night each frame gets vision tags **and** an image vector (EmbeddingGemma 2), and is then destroyed |
| EventWriter | Single writer coroutine. Batches every 2 s or 50 events, one transaction. Upserts `items`, inserts `events`, updates FTS |

**Why the frame budget exists** *(est.)*: a heavy Instagram user sees about 600 Reels a day. With 3 frames each and about 8 s per frame for the vision model, that is about 4 h of computation a night, which is too much. With the budget, the nightly vision work is about 20 minutes.

### 3.3 Queues and events

- **LiveBus:** an in-memory `MutableSharedFlow<LiveEvent>(replay = 0, extraBufferCapacity = 64, DROP_OLDEST)` for the UI and developer screen. It may lose events; nothing important depends on it.
- **EventWriter channel:** `Channel<ObservedEvent>(capacity = 512)`, which drops the oldest events if overwhelmed and counts the drops in `health`.
- **Durable work:** the `jobs` table is the source of truth. WorkManager only provides *when to run*.
  - `NightlyPipeline` is unique periodic work (constraints: charging, device idle, battery not low). Each run is a **slice of at most 9 minutes**, which stays under WorkManager's 10-minute limit without a foreground service. It drains jobs in priority order and checks `isStopped`, thermal headroom and the slice deadline between jobs. If work remains, it enqueues a one-time continuation with the same constraints.
  - **Android 16 runtime quotas** apply to WorkManager for every app, and a foreground service doesn't exempt them. A slice can therefore be stopped early even while charging. Every stop logs `WorkInfo.getStopReason()` to `health`. Opening ERA daily keeps its standby bucket (and quota) high. If the backlog grows for 2 nights, the backlog alert fires. During development only, `am set-standby-bucket` and the compat flags `OVERRIDE_QUOTA_ENFORCEMENT_TO_*` (over adb) remove the quota for testing.
  - Priority: shared cards → vault documents → frames → labels → embeddings → context lines → tree readings → profile rebuild → feed → insights → snapshot → retention.
- **TaskRunner:** not a WorkManager job. It ticks while the app or a task notification is in use and on each due question, retry or reminder (`AlarmManager` exact alarms only for reminders you asked for). A tick never blocks on a model call; model work for tasks runs in the `:ml` process like any other job. On restart it resumes from the database; a `commit` or `pay` step that was in progress is never re-run blindly: you are asked whether it went through.
- **Idempotency:** `UNIQUE(kind, ref_id)` on `jobs`. Every job reads its inputs and writes its outputs in one transaction, so a killed slice either did nothing or did everything.

### 3.4 Caching

| Cache | Where | When it's invalidated |
|---|---|---|
| Vector index | Main-process memory, loaded lazily from sealed files | Appended after embed jobs. Freed under memory pressure (`onTrimMemory`) |
| Feed order | `feed_items.base_score` plus reasons, worked out nightly | Re-ranked on open with the slot factor. Feedback adjusts it in place |
| Profile | In-memory copy of `interests` and `taste_clusters` | After the nightly rebuild or a change to rules or sliders |
| Text model | Stays loaded in `:ml` for 120 s after the last call | Unloaded when idle or under memory pressure |
| Widget snapshot | A sealed file | After the nightly pipeline and after feedback |

### 3.5 Errors and retries

| Failure | Detection | Response |
|---|---|---|
| Accessibility service disabled (by the system, an update or the user) | Checked at app start and by a daily job | Persistent notification "ERA isn't watching", with a deep link to the setting. Counted in `health` |
| Adapter can't parse (an Instagram update) | Adapter returns null or `textChars` = 0 more than 20 times in a row on a known surface | Fall back to OCR for that surface, flag "adapter drift" on the developer screen, and count it |
| `takeScreenshot` error (rate limit or secure window) | Error code in the callback | Rate limit: skip this screen. Secure: mark as skipped and never retry |
| `:ml` process dies or runs out of memory | `DeadObjectException` or binder death | Rebind once. If it happens twice in one slice, end the slice; the job gets `attempts + 1` and backs off 1 h, 6 h, then the next night. After 3 attempts the job becomes `failed_soft` |
| Model output isn't valid JSON or fails grounding | Schema parse or the quote check | Retry once with lower temperature, then `failed_soft` (the card keeps the preview only) |
| Constraints lost mid-slice (unplugged, too hot) | `isStopped`, thermal headroom | Finish the current job's transaction, then exit. The continuation runs later |
| Feed fetch fails | HTTP error or timeout | Try again at the next refresh. One bad source never blocks the others |
| Database corruption | SQLCipher open fails | Open read-only if possible; offer to restore from the last sealed export; never silently wipe |
| Keystore key invalidated (phone lock removed, factory reset) | `KeyPermanentlyInvalidatedException` | The data can't be recovered by design. Explain this, then offer a fresh start or a restore from an export |
| Slice stopped by the system (Android 16 quota, constraints, standby) | `isStopped`; `getStopReason()` | Same as constraints lost: finish the transaction, exit, continue later. The reason is counted in `health` |
| GPU backend fails to start or gives wrong output | Error from llama.cpp or ExecuTorch init; check prompt mismatch at startup | Mark the GPU unusable for this phone and use the CPU from then on |
| A vault card fails the checks | VaultVerifier | No card; the file is recorded in `card_checked` with the reason. A field that fails alone is emptied and the card marked "Check" |
| UPI app returns no result, or the user leaves it | `onActivityResult` missing or `Status` absent | Step state `unknown`: the task asks "Did the payment go through?" and never retries the payment by itself |
| A task step fails | Executor outcome | Retry after 20 s, then 120 s; then a situational question: try again, I'll do it myself, leave it out |
| Vault key invalidated (biometrics changed) | `KeyPermanentlyInvalidatedException` on the vault key | Vault values can't be opened. Cards stay masked; re-add documents or restore from a sealed backup |
| A placeholder reaches a model or log unresolved, or a raw value reaches one | Canary test in CI and a runtime scan of outgoing prompts for vault values | Block the call, count it in `health`, fail the step |

### 3.6 Automations and agents (PLAN.md R8, §8E)

Lives in the `tasks/` module next to the task runner, and shares its rule: models propose, code decides.

```
"every weekday at 9, brief me"
  ─▶ JobParser: rules (time, days, trigger, action) ─▶ text model fills name/message only (`generateJson`, fixed schema)
  ─▶ bound(): rebuild from known values, clamp ─▶ preview in plain words ─▶ Save (BiometricPrompt)
  ─▶ sign: HMAC-SHA256(era.jobs) over canonical JSON of the fixed fields ─▶ automations row
```

**Triggers.**
- **Time:** each enabled, verified job has `next_at`. One `AlarmManager.setWindow()` alarm (10-minute window, no exact-alarm permission) for the earliest `next_at`, plus a 15-minute periodic WorkManager check as a back-up. On wake the scheduler computes the latest due moment, not the next: under 2 h late it runs (the notification says the phone was asleep), later it records `missed`; a moment before the job existed is ignored. A one-off job switches itself off after it fires or is missed. `RECEIVE_BOOT_COMPLETED` re-arms the alarm.
- **Save:** the save pipeline emits `save.ready` after the card is written; matching uses the shared text as well as the card.
- **Wallet:** a WorkManager job every 3 h between 08:00 and 21:00 lists cards whose key date falls in each job's window.
- **New file:** folders come from `ACTION_OPEN_DOCUMENT_TREE` with a persisted read permission (no storage permission). Scanned on charging and on app start: a file is a candidate when its name, size and modified time aren't in the index; files changed in the last 2 minutes (likely still being written), `.tmp`, `.part`, `.crdownload` and hidden files wait for the next scan. The file is never opened by the trigger; only its name is matched. The first scan of a folder with nothing in `file_index` only records what is already there, so picking a full folder doesn't fire once per old file; only files that appear after that count as new.

**Exactly once.** `claim(jobId, key)` is `INSERT OR IGNORE INTO automation_fires` in the same transaction that reads the job; the action runs only when the insert changed a row. Keys: `time:<due minute>`, `save:<id>`, `wallet:<card>:<date>`, `file:<sha1(name|size|mtime)>`.

**Verification.** Every listing and every trigger recomputes the HMAC; a mismatch marks the job "not signed on this phone" and it is skipped. Signing again bounds the job again first and needs BiometricPrompt. Losing `era.jobs` (Keystore reset) leaves every job unsigned until you sign them again; nothing runs in the meantime.

**Notifier.** Two channels. *Rationed:* agents and new-file jobs `submit()` a template plus typed fields to `notify_queue`; an inexact alarm at 09:00, 13:00 and 19:00 delivers up to ten queued items as one notification (at most three deliveries a day; the rest wait). *Immediate:* reminders and your own jobs post at once, capped at 20 a day per save job. Field types are fixed (`date`, `amount`, `count`, `file_label`, `card_label`, `job_name`); a file's or post's text never becomes a field.

**Rule of Two.** `flags = {private_data: action in (brief, agent), outside: false}`; every trigger is untrusted. A job needing all three doesn't act and queues "something needs you". New-file jobs are limited to notify and remind by `bound()` itself.

**Agents.** Each agent is a function `run(now): List<AgentCard>` over the database and a context pack (purpose `digest`, 1,500 characters). The brief gathers typed facts (reminders and Wallet dates for today and tomorrow, saves of the last 36 h, Wallet dates within 14 days), asks the text model for a headline and 2–4 lines from those facts only, and falls back to rule sentences on `{"error": ...}`. The next step is a fixed rule (agenda, else saves, else an invitation to share). Save follow-ups run on `save.ready` with rules first (dated save → reminder offer; recipe → shopping list; place → `geo:` intent). Cards are upserted by key into `agent_cards` and shown on For You by priority until they expire. A card's "open the save" offer opens the save's link (Instagram, YouTube or the browser) until v1 has a screen for a single save; a save with no link points you to the Saves tab.

**Errors.** A model failure falls back to rules; a missed alarm is caught by the periodic check (and counted in `health` as `automation.late`); a folder whose permission was revoked marks its jobs "can't see the folder" and asks you to pick it again.

---

### 3.7 Routines, suggestions and trust (PLAN.md R9, §8F)

Agreed 14 Dec 2026. Same rule as §3.6: models propose, code decides. Mining and the queue live in `tasks/` beside the jobs; the app adds the services Android requires.

```
nightly, charging ─▶ Miner: SQL over saves, cards, tasks, ask.recent, feedback, events
   ─▶ candidates (3+ occurrences, regular gap, one in the last cycle) ─▶ routine_candidates
   ─▶ Suggestion queue (one ranked list, 5 new a day) ─▶ top card on For You and the widget
   ─▶ you tap "Do this for me" ─▶ Jobs.bound ─▶ preview ─▶ BiometricPrompt ─▶ signed job (rung 1 or 2)
   ─▶ fires ─▶ prepare (task to first approval / list / tree / calendar entry) ─▶ your approval ─▶ counters move the rung
```

**Miner (R9.1).** One query per pattern, each returning (pattern key, occurrence times, example ids):
- *Save rhythm:* saves grouped by card kind and by top interest, per ISO week; a candidate when 3 of the last 5 weeks have ≥ 2.
- *Repeated task:* finished tasks grouped by (recipe, card); day-of-month spread ≤ 5 days over 3 months, or the same weekday 3 weeks running.
- *Repeated question:* `ask.recent` entries whose topic words match, 3 within 30 days.
- *Lead time:* the median days between "task started" and the card's date, over 3 tasks.
- *Time of day:* opens of saves or stories falling in one slot (§6 slots) on 3 different days in 14.
Regularity: the standard deviation of the gaps is under half their mean. The candidate's key is a hash of the pattern, so the same routine is offered once; `declined` twice sets `muted_until` 90 days ahead. The miner writes the job it would make as trigger and action JSON; turning it into a job goes through `Jobs.bound` and signing exactly as a typed one does. Names and messages are templates filled with typed fields; the text model may reword the card's sentence in the night shift, checked so that every number in it is in the candidate.

**Prepare (R9.2).** `Action("prepare", what = task | shopping_list | trip_tree | calendar | compare)`. For `task`, the engine calls the runner with `stopAt = FIRST_APPROVAL` and autonomy "ask me first"; the task carries `prepared_by = <job id>` and `expires` three days on. The others build an agent card from saves with code (merged ingredient lines; a tree through `Trees.seeds`; a calendar insert intent; a table of saved products' fields). `Flags.privateData` is true and `outside` stays false: nothing leaves until you tap.

**Trust ladder (R9.3).** `automations.trust` (1–4) and `trust_json` (accepts, approvals without edits, undos). It is runtime state and is **not** part of the signature, but its ceiling is: `Flags` gains `ceiling`, computed in `bound()` from the action (2 for any task whose recipe has a `commit` or `irreversible` step, for `message`, and for anything that deletes; 4 otherwise), and the engine uses `min(trust, ceiling)`. Rung 3 actions must register an undo (remove from the collection, cancel the reminder, delete the made list or tree) that stays valid for 10 minutes; an action with no undo cannot run above rung 2.

**Suggestion queue (R9.10).** `suggestions` holds every card ERA offers on its own: mined routines, save follow-ups, prepared items, moment cards. Score = kind's acceptance rate (Beta(1,1) prior) × freshness × the candidate's strength. The agents' cards of §3.6 stay as they are; follow-ups move into this queue. `suggestion_stats` counts shown, accepted and declined per kind; three declines running set `quiet_until` 30 days ahead. Feedback also goes to the ranker's table, as story feedback does.

**Static embeddings (R9.4).** `EmbeddingTable`: a memory-mapped file of int8 vectors and a word-piece vocabulary. `embed(text)` = tokenise, look up, average, normalise; no `:ml` call. It implements the interface `WordVectors` satisfies today, so Ask, the taste map and tree joins switch by injection. Vectors go in the existing sealed vector files (§3.1, `vec_row`), tagged with the table's id so a table change re-embeds while charging. `models.lock.json` pins the table and its checksum like any model. Image vectors still need EmbeddingGemma 2 (an add-on profile). Chosen 14 Dec 2026: `sentence-transformers/static-similarity-mrl-multilingual-v1` (Apache-2.0), first 256 numbers, int8 with a scale per piece, 105,879 pieces, 28.5 MB (`era-mrl256-v1.emb`, id `embed-mrl256`). Its tokeniser is BERT multilingual uncased; `WordPiece` reproduces it and a test checks it against the reference. Until stored vectors are built, vectors are made on demand and the last 2,000 kept in memory.

**Night shift (R9.5).** One `jobs` queue kind per model task (`card`, `reading`, `brief_words`, `routine_words`, `filler`), drained by one worker under charging + idle: load the text model once, run by priority, unload. Budget in `health`: `model.minutes` and `db.mb_written` per day; yesterday over budget halves tonight's limit. Built (M6C) as `NightShift`: one WorkManager worker (charging, battery not low, idle) for cards, readings and `brief_words`, starting at 40 model minutes and 200 MB written a day (to be tuned in M0). The bytes come from `/proc/self/io`. The brief uses the night's words only while its facts are unchanged; otherwise it uses rules. Second exception, decided 14 Dec 2026: planning a task you have just asked for still calls the model while you wait, because a plan delayed to the night would be no use. A lint test fails the build if a screen composable reaches `generateJson` other than through Ask's reader.

**Watching ladder (R9.6).** §3.2's pipeline is unchanged but built in two parts. M4A: the screenshots folder (a `file` watcher whose action is fixed in code to "read with OCR and make a seen item", not a user job), media sessions, usage stats, the notification listener, the importers. M4B: the accessibility service, screen capture and typed text. Every source writes the same `events` rows, so nothing downstream changes when M4B arrives.

**Moments (R9.7).** `Trigger("moment", signal = charging | unplugged | headphones | car | slot | place)`. Charging uses a WorkManager constraint; Bluetooth uses the connection broadcast; a wired headset and unplugging are seen only while ERA's process is alive, so they are best-effort; the exact receivers are confirmed in M0. `named_places` holds a label and `HMAC(era.jobs, SSID)`; the SSID is read only when the Named Wi-Fi purpose is on and the location permission granted, and never stored in clear. Fire key: `moment:<signal>:<day>:<slot>`, so a moment fires at most once per slot. `bound()` limits a moment job to notify or show a card.

**Autofill (R9.8).** `EraAutofillService` (`BIND_AUTOFILL_SERVICE`). `onFillRequest`: walk the `AssistStructure`, map fields by autofill hints, HTML attributes and labels to Wallet field types (postal address parts, PAN, policy, vehicle, licence, passport numbers, dates). Refuse when the package is on the deny-list or a field is a password, PIN, CVV or OTP type. Return datasets whose presentation is the label only and whose value sits behind `setAuthentication`: an activity that runs BiometricPrompt on the vault key's CryptoObject, opens that one value, returns it, and appends an `outside_log` row (`kind = autofill`, target package, field type, never the value). No save requests are accepted: ERA never learns what you type.

**Bill messages (R9.9).** A receiver for incoming messages, enabled only while the purpose is on. Order of checks: sender is an alphanumeric business header (not a number) → body matches no one-time-code rule → body matches a bill or due rule. Only then is it passed to the Wallet's `RuleReader`; the result is a vault card with `source = message`, kept at "Check" until you confirm it. `sms_seen` holds a keyed hash per message for de-duplication. Messages failing any check are dropped in memory and never written or logged. A canary test feeds a one-time code and a personal message and asserts no row and no log line.

**Health (R9.11).** New `health` keys: `cpu.seconds` (from `Process.getElapsedCpuTime` deltas of both processes), `model.minutes`, `wake.count`, `db.bytes`, `models.bytes`, `suggest.shown/accepted/declined.<kind>`. `scripts/battery.ps1` resets and reads `dumpsys batterystats` over USB for the real share. Step-down rule: two days over the load limit turns off the highest watching rung that is on and queues a notice.

**Errors.** A miner query that fails skips that pattern for the night. A prepared task that can't be planned becomes a suggestion instead. An Autofill request that takes longer than the system allows returns nothing. A revoked permission turns its purpose's switch off in the UI and says why.

---

### 3.8 Tap to scan, ERA's browser, files and photos (PLAN.md R10)

**Schema v5.** `phone_files(uri PK, kind file|photo, folder, name, mime, size, modified, item_id, state new|done|sensitive|failed|gone, tries, indexed)`; `item_vectors(item_id PK, src, v BLOB)`, one float32 vector per item, with `src` = the table id and a hash of the text it was made from, and a trigger that deletes it with its item. Indexed files and photos are `items` with `app` = `files` or `photos`, so full-text search and Ask see them; the orphan sweep leaves those apps alone.

**Scan (R10.1–R10.3).** `ScanService`, an accessibility service whose `packageNames` are set at run time to your list (default Instagram, YouTube, Chrome). Events: window state and content changes from the listed apps only, of which just the package name is looked at; the bubble shows on an event and hides 4 s after the last one (you left the app, or it is still). It draws a `TYPE_ACCESSIBILITY_OVERLAY` bubble (no overlay permission needed) while a listed app is in front. A tap:
1. reads the visible text of the active window (text and content descriptions, never editable or password fields; Chrome's address bar gives the link);
2. calls `takeScreenshot()` at once and then every 1.5 s (Android's floor is 333 ms) for up to 20 s, or until a second tap or a change of app; each frame goes to ML Kit OCR (Latin, Devanagari) and the bitmap is recycled. A secure window returns an error and the scan stops with a note;
3. opens a small sheet in ERA: the guessed title, and a link if the clipboard holds an Instagram, YouTube or web link (read only while ERA's sheet has focus, never kept otherwise);
4. writes a save: `items.app` = the source app, `saves.kind` = `scan`, `events.source` = `scan`, text = screen text + distinct OCR lines (at most 4,000 characters). The card follows as for a share (rules now, the model in the night shift); with "Read links" on, the page reader runs too.

**ERA's browser (R10.4).** `EraBrowserActivity`, a WebView for one saved link: no file access, no JavaScript bridges other than the reader's one-shot read, third-party cookies off. "Read this page" runs a fixed script that returns `og:title`, `og:description`, `<title>`, the meta description and up to 4,000 characters of the main text; the result is checked (length, no script) and merged into the save's `text_alt`, then the card is rewritten. The background reader (`PageReader`) does the same in an unattached WebView on an unmetered network (WorkManager checks this with `ACCESS_NETWORK_STATE`, a normal install-time permission added back on 15 Dec 2026: without it, any network-gated work crashed the app), with a 20 s limit, for saves with a link when "Read links" is on. Every page read is a row in `outside_log` (host only).

**Files and photos (R10.5).** Photos: `MediaStore.Images` with `READ_MEDIA_IMAGES`, or `READ_MEDIA_VISUAL_USER_SELECTED` when you allow only some. Documents: folders you pick (`OpenDocumentTree`, persisted). `IndexWorker` (charging, idle, battery not low) lists new and changed files into `phone_files`, then reads up to 300 a night: images by OCR, PDFs and text files by `DocText`. Before anything is stored, the sensitive rule checks the text: an Aadhaar number (12 digits passing Verhoeff), a PAN, a card number passing Luhn, an IFSC with an account number, or words such as "passport" with a number. A match stores no text, marks the file `sensitive`, and offers "Add to Wallet". Deleted files are marked `gone` and their items removed. Ask's pool takes files and photos when their purposes are on; their sources open the file with a read grant.

**Stored vectors.** With the embedding table, Ask reads `item_vectors` for the pool in one query, makes the missing or stale ones, and writes them back: a pool of 5,000 items costs one read, not 5,000 embeddings.

## 4. Load estimates and scaling

### 4.1 Daily load (heavy user: about 2 h of Instagram and 45 min of Chrome a day) *(est.)*

| Quantity | Per day | 90 days |
|---|---|---|
| Raw accessibility events | ~50,000 | — (not stored) |
| Settled screens processed | ~2,500 | — |
| OCR calls | ≤ 600 | — |
| `events` rows (~300 B each) | ~2,000 | ~180,000 ≈ 55 MB |
| New `items` | ~1,200 | ~60,000 (with deduplication) ≈ 40 MB including FTS |
| Vectors (256 B each) | ~1,400 (items, saves, feed) | ~120,000 ≈ 31 MB |
| Frames queued | ≤ 150 (~60 KB each, ≤ 9 MB) | 0 (24 h limit) |
| Feed articles | ~500 | 14-day window ≈ 7,000 |

### 4.2 Nightly compute *(est., confirmed in M0)*

| Job | Volume | Unit cost | Time |
|---|---|---|---|
| Frame tags | 150 | 8 s | 20 min |
| Cluster labels (per cluster, not per event) | ~40 | 15 s | 10 min |
| Shared cards | ~5 | 30 s | 3 min |
| Vault documents (4B filler, only when new) | ~2 | ~90 s | 3 min |
| Context lines and keywords (rules, no model) | — | — | 1 min |
| Tree readings (changed trees only) | ~2 | ~5 min | 10 min |
| Task steps (decide, check, write) | ~5 | 30 s | 3 min |
| Embeddings | ~1,400 | 80 ms | 2 min |
| Frame image vectors | 150 | ~300 ms | 1 min |
| Profile, taste map, taste model, ranker | — | — | 2 min |
| Feed fetch and rank | 26 sources | — | 2 min |
| **Total** | | | **~60 min**, still well within a night of charging |

### 4.3 Growing the system

There is no server to scale out. Growth means four things:
- **Data growth:** a flat vector search over 150k vectors is fine. Past about 400k, add a coarse prefilter. The desktop uses a sign-bit Hamming prefilter at that size.
- **Weaker phones:** tier B (under 8 GB) disables the vision model and leaves labels to rules. The capability check runs at first start.
- **More apps:** each is one new `AppAdapter` plus a line in the service's package list. The rest of the pipeline doesn't change.
- **More users (if this is ever scaled up):** each install stays independent, so nothing is shared. Scaling becomes a distribution question (Play build, PLAN.md §18), not a backend question.

### 4.4 Redundancy and recovery

- **Backup:** You → Privacy → "Back up to your laptop" writes one encrypted file to `Download/ERA/`; `scripts/backup.ps1` pulls it over USB. Restore with the same passphrase. Design below (PLAN.md R7.3).
- **Surviving restarts:** accessibility and notification services are rebound by the system after a reboot or update. WorkManager survives reboots.
- **Losing the signing key:** losing the signing key means an uninstall and reinstall, which **wipes the app's data**. Back up the keystore before the first real install (§7.2).

#### 4.4.1 Backup and restore over USB (PLAN.md R7.3)

Android backup is off (`allowBackup=false`) and every key is bound to this phone's Keystore, so without this a lost or broken phone loses everything. The backup is made only when you start it, travels only over the USB cable, and is useless without a passphrase that ERA never stores.

**The backup key pair.** Vault values are sealed to the phone's Keystore key, which can't leave the phone and needs a fingerprint for every value it opens. So the vault gets a second, portable key:
1. The first time you set up backups, ERA creates an RSA-3072 key pair in software. Its public half goes into `backup_key`. Its private half is encrypted with a key derived from your passphrase and stored as `private_wrapped`; the plain private key is wiped from memory.
2. From then on, every vault value is sealed twice when it is added: once to the Keystore key (`number_sealed`, `value_sealed`), once to the backup public key (`number_backup`, `value_backup`). Sealing needs only public keys, so the nightly filler still works while you sleep.
3. Values already in the vault before backups were set up are re-sealed once, which needs the fingerprint once per value (the vault key has no time window), with progress shown ("12 of 40"). A vault holds tens of values *(est.)*, so this is a one-time minute.
4. Changing the passphrase needs the old one: the private key is unwrapped in memory and wrapped again. A forgotten passphrase means "Start a new backup key": a new pair, the one-time re-seal of step 3, and old backup files can no longer be restored.

**Passphrase.** Typed twice, at least 12 characters, checked against a short list of common passwords. It is stretched with **Argon2id** (BouncyCastle's pure-Java implementation, so no new native library: m = 64 MiB, t = 3, p = 1, 16-byte random salt per file, tuned to about 1 s on the reference phone *(est.)*). The passphrase and the derived key live only in memory during the backup or restore and are wiped afterwards.

**The file** `era-backup-YYYYMMDD-HHMM.erab`:

| Part | Contents | Protection |
|---|---|---|
| Header (plain JSON) | Magic `ERAB`, format version, app and schema versions, creation time, KDF name and parameters, salt, backup `key_id`, chunk size | Not secret: no personal data, no counts. Bound to the body as the AEAD associated data, so any change to it fails the restore |
| Wrapped backup private key | The `private_wrapped` blob | Its own AES-256-GCM under the passphrase key |
| Body | A stream of entries: the database, the vector files, the consent log and the manifest (entry names, sizes, SHA-256 of each) | AES-256-GCM in 1 MiB chunks. Each chunk's nonce is derived from its index; the associated data carries the header hash, the chunk index and a "last chunk" flag, so reordering, truncation and tampering are all detected |

- **The database** is copied with `sqlcipher_export` into a temporary SQLCipher file keyed with a fresh random key, inside the app's private storage. That file and its key are streamed into the body, then the file is deleted. Plain database contents never touch disk. Vault values travel only in their backup seal; the Keystore-sealed columns are dropped from the copy, since they are useless on another phone.
- **Vector files** are opened in memory and streamed; their per-file keys are device-bound, so they are re-sealed on restore.
- **Not included:** models (`install.ps1` pushes them again), queued Reel frames, caches, intake temp files, Keystore keys, granted permissions and other device settings.
- **Size:** the database plus vectors, roughly 20–60 MB for a year of use *(est.)*. The file is written to `Download/ERA/` through MediaStore, and ERA checks free space first (twice the expected size, since the temporary database copy also needs room).

**Backup flow.**
```
You → Back up ─▶ biometric check ─▶ passphrase (unwraps the backup private key: proves it's right)
  ─▶ WorkManager job (expedited, resumable): sqlcipher_export → stream + encrypt → Download/ERA/*.erab
  ─▶ verify: read the file back, check every tag and the manifest hashes ─▶ backup_log row
laptop: scripts/backup.ps1 ─▶ adb pull Download/ERA/*.erab ─▶ compare SHA-256 ─▶ adb shell rm the phone copy
```

**Restore flow** (setup step "Restore from a backup", on a fresh install):
```
laptop: scripts/restore.ps1 ─▶ adb push file.erab /sdcard/Download/ERA/
phone: pick the file (system picker) ─▶ passphrase ─▶ unwrap the backup private key
  ─▶ decrypt and check EVERY chunk into a private staging area first (nothing is replaced until all tags pass)
  ─▶ create new Keystore keys ─▶ import the database into era.db (new DB key) ─▶ run schema migrations
  ─▶ for each vault value: open with the backup private key in memory ─▶ seal to the new vault public key
     (no fingerprint needed: sealing uses public keys) ─▶ keep the backup seal as it is
  ─▶ re-seal the vector files ─▶ reschedule reminders from the cards ─▶ consent_log entry "restored"
  ─▶ show the consent screen with the restored switches, to confirm (and re-consent if the notice version changed)
```
- A newer app can restore an older backup (migrations run after import). An older app refuses a newer backup with "update ERA first".
- A wrong passphrase fails at the key unwrap, before anything is written. A damaged or truncated file fails at its first bad chunk and leaves the phone untouched.
- The consent log's hash chain is restored whole and extended, so its check (`Consent.verify`) still passes.

**What a backup can't do.** Withdrawing a purpose or erasing data on the phone doesn't reach backups already on your laptop; the export and erasure screens say so, and the backup screen lists the dates of backups recorded in `backup_log`.

**Tests** (PLAN.md R7.4, on the emulator, synthetic data): backup → wipe → restore with every vault value opened and compared; wrong passphrase; one flipped byte in the header, a chunk and the wrapped key; a truncated file; a backup from the previous schema version; not enough free space; the job stopped halfway and resumed.

### 4.5 Monitoring and alerts (on the phone, content-free)

`health` counters, per day:
- Minutes the service was connected, settled screens, OCR calls, frames queued and dropped.
- Events written and dropped, job backlog and failures, `:ml` restarts.
- Nightly run minutes, feed sources that failed.
- Estimated battery: CPU time in ERA processes against the day's total battery drop.

The developer screen charts them. A local notification fires when:
- The service has been disconnected for more than 1 h.
- The backlog is more than 2 nights old.
- The estimated battery is over 5 % for 2 days.
- Adapter drift is detected.

No telemetry is ever sent.

---

## 5. Security model

| Threat | Defence |
|---|---|
| Lost or stolen phone | All data is encrypted with Keystore-wrapped keys. ERA **refuses to run without a secure lock screen**. Sensitive views need a biometric check |
| Someone with your unlocked phone and a USB cable | **Daily use runs a release build (`debuggable=false`)**, so `adb shell run-as` can't read app data. `allowBackup=false`. Debug builds are only for development, on test data |
| Other apps on the phone | App sandbox. The only exported components are the share activity and the system-bound services, which are protected by `BIND_ACCESSIBILITY_SERVICE` and `BIND_NOTIFICATION_LISTENER_SERVICE`. No content providers, no exported broadcast receivers |
| Malicious captions or pages (prompt injection) | Observed text only ever reaches model prompts inside fixed schemas, as quoted data. Nothing observed can trigger an action, a network call or a notification containing its text |
| Data leaving the phone | One `PublicFetcher` with a fixed host allow-list (feed hosts, plus the host of a link you explicitly shared). Any other host is refused and counted. `:ml` has no network code. No analytics or crash SDKs |
| Capturing sensitive things | Incognito, `FLAG_SECURE`, password fields, Instagram DMs and deny-listed domains and apps (banking, UPI, broker and trading, health, government ID) are skipped before anything is extracted |
| Vault values exposed | A separate biometric-bound key; placeholders in every model prompt, task record, log, tree and export; `FLAG_SECURE` on Wallet and approval screens; full numbers on screen for 30 s only |
| A backup file copied or stolen from the laptop | Everything in it is encrypted under a passphrase ERA never stores, stretched with Argon2id (64 MiB per guess); a 12-character minimum and a common-password check. The header holds no personal data and the file name only a date. Tampering or truncation fails the restore before anything is written (§4.4.1) |
| Someone with your unlocked phone making a backup | Making a backup needs a biometric check and the passphrase; the file only goes to `Download/ERA/`, and `backup.ps1` deletes it from the phone once copied |
| Unwanted payments or irreversible actions | Approval card + biometric for every `commit` and `pay` step; the PIN is entered by you in your UPI app; a payment safety check before each handoff; restarts never re-run an irreversible step |
| A malicious page in the in-app browser | The browser is visible, signed out by default, holds no ERA data; code (not the model) fills fields and recognises the final button; page text reaches models only as quoted data |
| A shared tree file with hostile content | Size and version limits, clipping, text only reaches models as data (desktop `tree_share.py` rules) |
| Android restricting accessibility for sideloaded apps | Wallet, trees, tasks, Ask and For You run without it (share-only path) |
| A planted or edited automation job | Jobs are signed with a Keystore HMAC key; an unsigned or changed job never runs; making or re-signing one needs a biometric check (R8.2) |
| A hostile file in a watched folder | The trigger matches its name only and never opens it; a new-file job can only notify or remind, with typed fields, so a file can't put its own words in front of you (R8.5, R8.6) |
| A mined routine that would do more than you meant | It becomes a job only through `bound()`, a plain-words preview and BiometricPrompt; the ceiling for irreversible actions is in the signed flags (R9.1, R9.3) |
| Another app or page tricking Autofill into releasing a value | Label-only presentation, one field per fingerprint, package deny-list, no password, PIN, CVV or OTP fields, every fill in the outside log (R9.8) |
| A one-time code or personal message being read | Business-header senders only, the code rule first, nothing written for a dropped message, canary test (R9.9) |
| Location learned from Wi-Fi names | Only a keyed hash of names you labelled, behind its own switch; no coordinates are requested or stored (R9.7) |

---

## 6. Trade-offs

| Decision | Chosen | Alternative | Why, and what it costs |
|---|---|---|---|
| UI and platform | Native Kotlin + Compose | Flutter / React Native + native modules | The hard parts (accessibility, notification listener, screenshots, Glance widgets, Keystore) are native anyway. Cost: none of the desktop React UI is reused |
| Brain | Kotlin rewrite of the logic | Embedded Python (Chaquopy) | Smaller, faster and debuggable in one language. Cost: porting interests, taste map, taste model and Ask by hand, guided by the heuristics docs |
| Process layout | Main + stateless `:ml` | Single process | The watcher survives model crashes and out-of-memory kills. Cost: AIDL plumbing, and frames passed through `SharedMemory` |
| LLM runtime | llama.cpp (GGUF) **plus** LiteRT-LM | llama.cpp only, LiteRT-LM only, Gemini Nano via AICore | llama.cpp runs any GGUF model (LFM, MiniCPM-V) and is the fastest on CPU in independent tests. LiteRT-LM is Google's production runtime and is needed for EmbeddingGemma 2 and Gemma 4. Cost: two native runtimes to build and keep updated |
| Text model | Qwen3.5-2B, Q4_0 (PLAN R11.1) | LFM2.5-1.2B (fallback), LFM3-1.7B, Qwen3.5-0.8B, Gemma-4-E2B | Laptop comparison through the phone's runtime (scripts/m0/RESULTS-laptop-text.md): the only one to pass the label bar in all three languages, and the most Wallet types right. Cost: 1.2 GB and about half LFM2.5's speed, acceptable because cards run in the night-shift queue |
| Hardware for generation | CPU, plus GPU only on Adreno 7xx/8xx | NPU (QNN/GENIE, NeuroPilot) | Independent studies: no gain in text generation for 1–4B models, and an NPU needs a separate model file per chip. Cost: slower prompt reading than a recent NPU |
| Gemini Nano | Not used | ML Kit GenAI generation | Its generation APIs refuse background calls, and it isn't on every phone. Cost: none for v1 |
| Embeddings | EmbeddingGemma 2 (text + image, shared space) | EmbeddingGemma 300M (text only) | Frames become directly searchable, so visual memory search needs less vision-model work. Cost: Hindi not documented (checked in M0), and a larger file |
| Vector store | Flat int8 + in-memory index | sqlite-vec, ObjectBox HNSW | Simplest and fast enough at ≤ 150k. Cost: rebuild work beyond about 400k vectors |
| Screen reading | Accessibility text → screenshot + OCR → vision model at night | Continuous screen recording | No consent prompt each session, a fraction of the battery. Cost: thin understanding of Reels that have little text until v1.1 audio |
| When enrichment runs | Rules in real time, models only while charging | LLM in real time | Battery and heat. Cost: cards and labels appear the next morning (shares while charging are immediate) |
| How labels are made | LLM labels **clusters** of events | LLM labels each event | About 50× less computation. Cost: rare one-off items get only rule-based topics |
| Long background work | 9-minute WorkManager slices | A foreground service | No persistent notification, no 6-hour `dataSync` limit (Android 15+). Cost: the continuation logic and idempotent jobs |
| Install | USB / adb only | Download link, Play Store | Avoids Play Protect's sideload block for sensitive permissions and the restricted-settings friction, and keeps distribution to your own phone. Cost: every update needs a cable |
| Wallet and memory | One Context Wallet with three layers | Separate Wallet and Memory (desktop) | One small summary for every feature, sensitive values in one sealed place. Cost: a migration of the desktop's two models into one schema |
| Task planning | On-device recipes | Cloud planner (desktop), free planning by the 1.2B model | Nothing leaves the phone and plans are predictable. Cost: only ~15 kinds of job at first; others become checklists |
| Payments | UPI intent handoff | Automating the UPI app; agentic UPI | The only route open to a personal app that never touches the PIN. Cost: one extra screen per payment |
| Web actions | Visible in-app WebView | Driving Chrome through accessibility | Code controls the fields and the final button; no accessibility in other apps. Cost: you sign in to sites again inside ERA |
| Vault reader | 4B filler overnight | 1.2B in real time | The desktop showed small models invent identity cards. Cost: new cards are read overnight unless charging |
| Backup of vault values | A second seal per value to a software key pair under your passphrase | Open every value with the fingerprint at backup time; give the vault key a time window so a backup can open values in bulk | Backups need one fingerprint, not one per value, and the vault key stays per-use. Cost: a second sealed copy of each value, a one-time re-seal of values added before backups were set up, and a passphrase whose loss makes old backups unreadable |
| Time automations | Inexact alarm (10-minute window) + WorkManager back-up | Exact alarms (`SCHEDULE_EXACT_ALARM`) | No special permission and kinder to the battery; a brief at 09:04 is fine. Cost: up to 10 minutes late; reminders you set keep their exact alarm |
| Meaning vectors | Static embedding table (lookup, ~30 MB) | EmbeddingGemma 2 through LiteRT-LM as the default | No runtime, instant, small. Cost: weaker than a real encoder on long or subtle text, and no image vectors; EmbeddingGemma stays as an add-on |
| Models installed | One text model by default, add-ons in tiers | Text + vision + 4B filler + embedder always | Fits a phone with little storage. Cost: vault cards stay at "Check" and reel frames give OCR text only until an add-on is pushed |
| Finding routines | SQL counts with fixed thresholds | Sequence mining or a model reading your history | Explainable ("you did this 3 times"), cheap, testable. Cost: misses routines that aren't regular |
| Filling forms | Android Autofill service | Accessibility taps into other apps | The official, stable API, and it never drives another app. Cost: one Autofill service at a time, so it may displace a password manager |
| Bill capture | Incoming-message receiver, business senders only | Notification listener on the messages app | Event-driven and filterable by sender before anything is read. Cost: a sensitive permission, behind its own purpose |
| Watching order | Cheap sources first, screen reader last | All 8 sources in one milestone | Value in the first week and a fallback if accessibility is restricted. Cost: dwell time and "only looked at" arrive later |

---

## 7. Build, install and update (USB only)

### 7.1 One-time phone setup
1. Settings → About phone → tap *Build number* 7 times → Developer options.
2. Developer options → **USB debugging** on. Wireless debugging stays off.
3. Connect the phone, accept the computer's RSA fingerprint on the phone, and confirm with `adb devices`.
4. Make sure the phone has a secure lock screen (PIN, pattern or password). ERA requires it.

### 7.2 Signing, done once and backed up
- Create a **release keystore** for ERA (`era-release.jks`) outside the repo, e.g. in `%USERPROFILE%\.era\`. Keep it out of git; `signing.properties` is git-ignored.
- **Back up the keystore and its passwords** (an encrypted copy plus a password manager). Losing them means the next install needs an uninstall, which wipes all ERA data on the phone.
- Two build types:

| Build | App ID | Debuggable | Data |
|---|---|---|---|
| debug | `app.era.android.debug` | yes | Development only, test data |
| release | `app.era.android` | no | Daily use |

  Both can be installed side by side.

### 7.3 Install and update
A script, `scripts/install.ps1`, is built in M1. It:
1. Runs `./gradlew assembleRelease`.
2. Runs `adb install -r app-release.apk`. `-r` keeps the data; the signature must match.
3. Pushes models over USB if needed (§7.4).
4. Prints the setup checklist (enable Accessibility, notification access, usage access).

Notes:
- Installing with adb goes through Android's normal package installer. It should avoid both the Play Protect block on sideloaded sensitive permissions and the "restricted settings" lock. **Confirm on the reference phone in M0.**
- If Play Protect offers to scan the app, let it scan. Don't turn off *Verify apps over USB*.

### 7.4 Getting models onto the phone (USB, no in-app download)
- Models (~5 GB, including the ~2.5 GB vault reader) are downloaded once to the laptop, with checksums from `models.lock.json` in the repo.
- They are pushed to the app's own external folder:
```powershell
adb push models\lfm3-1.7b-q4.gguf /sdcard/Android/data/app.era.android/files/models/
```
- At next start, the app checks each file's SHA-256 against `models.lock.json` (bundled in the APK). It then moves the file into internal storage (`files/models/`) and deletes the external copy.
- If a model file is missing or doesn't match, the features that need it show "model missing — connect USB and run install.ps1".

Because of this, the app needs **no network access for models**. Network is used only for the public feeds and for previews of links you share.

### 7.5 Getting data off the phone
- Backup (§4.4.1) to `Download/ERA/`, then `scripts/backup.ps1`, which runs `adb pull`, checks the SHA-256 and deletes the phone copy. `scripts/restore.ps1` pushes a backup back for "Restore from a backup".
- Golden-test snapshots from the developer screen also go to `Download/ERA/snapshots/` for `adb pull`. They're recorded deliberately, on screens you choose, and saved unencrypted because they become test fixtures. **Never record DMs or personal pages.**

### 7.6 Native build requirements
- **16 KB page alignment.** Every native library (llama.cpp JNI, LiteRT-LM, SQLCipher, ONNX Runtime, ExecuTorch if used) is built with 16 KB ELF alignment: NDK r28+ default, or `-Wl,-z,max-page-size=16384`. Otherwise Android 15/16 phones with 16 KB pages run the app in a compatibility mode and show the user a warning dialog. The install script checks the APK's alignment (`zipalign -c -P 16`).
- ABI `arm64-v8a` only.
- llama.cpp is built with the CPU backend always, and the OpenCL backend for Adreno.

---

## 8. Assumptions

1. The reference phone runs Android 12–16 with 8–12 GB RAM. llama.cpp builds for arm64-v8a and runs Qwen3.5-2B Q4_0 on CPU at ≥ 5 tok/s (a card in about a minute in the night queue). If not, LFM2.5-1.2B (about 2× faster) is the fallback.
2. Instagram and Chrome expose enough of their screen structure to accessibility for captions, handles and URLs. Reels may not, which is why OCR exists.
3. `takeScreenshot` is available (API 30+), and Instagram's Reels and feed are not `FLAG_SECURE`.
4. adb installs aren't blocked by Play Protect's fraud protection and don't trigger restricted settings.
5. The phone charges for ≥ 1 h a night while idle.
6. SQLCipher for Android ships with FTS5 enabled.
7. At least one of EmbeddingGemma 2 and EmbeddingGemma 300M retrieves Hindi and Hinglish well enough (top-5 ≥ 70 %).
8. Android 16 job quotas still leave about 60 minutes of nightly work for an app you open daily.
9. A `upi://pay` intent from a sideloaded app opens at least one installed UPI app with the fields filled in, and the app returns a result. Some UPI apps limit or refuse intents from unknown payers or for person-to-person payments; M0 records which apps accept it.
10. *(Dropped with the Wallet filler, PLAN R11.2.)*
11. The Keystore supports an RSA-OAEP key pair whose private key is bound to a biometric check, with public-key sealing available in the background.
12. A static embedding table with a licence that allows this use reaches top-5 ≥ 60 % on the synthetic library in English, Hindi and Hinglish (checked on the laptop before M6C).
13. An adb-installed app can be chosen as the Autofill service, and can be granted the message and location permissions without Play's restricted-permission block.
14. Bluetooth connection broadcasts reach a manifest receiver on the reference phone; charger state is available as a WorkManager constraint.

Each one is tested in M0 or M1. If one fails, the fallback is noted in the trade-off table (§6) or the risks in PLAN.md §17.

---

## 9. What to revisit as it grows

| When | Revisit |
|---|---|
| M0 benchmarks are in | Which of the 3 text models, 3 vision models and 2 OCR engines won; llama.cpp vs LiteRT-LM for the text model; whether a reranker fits; the frame budget; the OCR thresholds; ExecuTorch if the phone has a Mali GPU |
| Moving to a ≥ 4B model, or prompt reading is the bottleneck | NPU paths (Qualcomm GENIE/QNN, LiteRT NPU, MediaTek), which do win at 7B |
| ML Kit GenAI Embeddings leaves alpha with Hindi | Using the system-provided EmbeddingGemma 2 instead of shipping our own |
| Instagram breaks the adapter more than monthly | Lean more on OCR + vision, and less on parsing the screen structure |
| More than 400k vectors | Add a prefilter or an HNSW index |
| v1.1 audio | MediaProjection audio capture under a foreground service with consent each session, plus a speech-to-text job in `:ml` |
| Laptop pairing (open decision) | Turn `IMlService` into a transport-agnostic interface so jobs can be served by the laptop brain over a tailnet |
| Play build (open decision) | A product flavour without the accessibility reader. Interests come only from shares, media sessions, notifications and imports |
| Second user | Distribution method (Play, or a verified sideload) and a separate signing identity; data stays per-device; the DPDP review (PLAN.md §8D) |
| Recipes cover less than 70 % of the tasks you start | A larger on-device planner (4B overnight), or the optional placeholder cloud (PLAN.md §18) |
| Agentic UPI opens to personal apps | Replace the handoff for small, pre-approved bills with a Reserve Pay mandate, keeping per-payment limits |
| Android restricts accessibility for sideloaded apps | Ship the share-only path as the default |
