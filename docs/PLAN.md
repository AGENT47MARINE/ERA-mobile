# ERA for Android — Planning Document

| | |
|---|---|
| Status | **Final, with R9 agreed on 14 Dec 2026.** Built and unit-tested: M1, M2, M3, M5, M6, M6A, M6B, M6C. Nothing has run on a phone yet (M0 is still to do) |
| System design | [SYSTEM-DESIGN.md](SYSTEM-DESIGN.md): processes, data flows, contracts, schema, load, trade-offs |
| Install | **USB only** (adb). See SYSTEM-DESIGN.md §7 |
| Design | [DESIGN-SYSTEM.md](DESIGN-SYSTEM.md): the **Mono sunset** look, **locked 15 Dec 2026** (colours, type, square shapes, racing-style bar, light and dark). Every screen follows it |
| Research update | 7 Dec 2026: models, runtimes and Android platform changes from a fact-checked review (decisions R5.1–R5.12, sources in §20) |
| Scope update | 10 Dec 2026: the **Context Wallet**, **Action tasks** (with UPI payments) and **Context trees** are now in v1 and built first, with DPDP consent designed in (decisions R6.1–R6.12, §8A–§8D) |
| Additions | 11 Dec 2026: four additions to M1 after the first emulator run: **locked PDFs**, **list answers in Ask**, **encrypted backup over USB** and **emulator UI tests** (decisions R7.1–R7.4) |
| Automations | 13 Dec 2026: **automations and on-phone agents** move from v2 into v1, built as M6A, so the phone matches the laptop (decisions R8.1–R8.6, §8E) |
| Routines | 14 Dec 2026: **notice, suggest, do**: routine mining, prepared tasks, a trust ladder, static embeddings, a one-model night shift, a cheaper watching ladder, moments, Autofill, bill messages, one suggestion at a time, a health panel (decisions R9.1–R9.11, §8F). Saved-things follow-up is the first use case |
| Date | 10 December 2026 (additions 11, 13 and 14 December 2026) |
| Builder | One developer, for personal use first |
| Based on | `ERA-MISC` (desktop ERA, the Windows proof of concept) and `Era-Architecture-Guide.docx` |
| Decided through | Three rounds of design questions; every recommendation was accepted |

---

## In one paragraph

ERA is a private personal AI that lives entirely on your Android phone and learns what you care about from what you already do. As you scroll Instagram or browse Chrome, it quietly notes what you look at, how long you stay, and what you search for, save or share. It reads only the words and images on screen, through Android's accessibility features. Overnight, while the phone charges, small AI models running on the phone turn those moments into a picture of your interests in English and Hindi. ERA then uses that picture to give you a feed of articles and reminders of things you saw that actually fit you, home-screen widgets, and a search bar that can find "that reel about the café in Goa from last week". A **Context Wallet** keeps a compressed, encrypted summary of who you are and what you are doing, next to a sealed vault of your documents and numbers (PAN, Aadhaar, policies, bills). **Context trees** join scattered things you saved or watched into one topic with a reading of what they add up to. **Action tasks** turn a sentence into done work: reminders, calendar entries, filled-in forms and bill payments that you approve with your fingerprint and finish with your own UPI PIN. Nothing personal ever leaves the phone. Raw screenshots are deleted within a day, every source can be paused, and you can see, edit or delete everything ERA has learned.

## 1. What this is

ERA on the desktop is a local-first personal AI for a Windows laptop. You **share** things to it (a reel, a link, a screenshot). Small models on the laptop **learn** from them and build a model of your taste. ERA then **acts**: it ranks a For You feed, answers questions over everything you kept, and runs automations. Nothing personal leaves the machine except through a placeholder gate.

ERA for Android brings the same idea to the phone, with one deliberate change. **It watches what you consume, instead of waiting for you to share it.** It sees what you look at in Instagram and Chrome, how long you stay, and what you search for and save. It turns that into an interest profile that stays on the phone, and uses the profile to personalise a feed, your saves, an Ask bar and home-screen widgets.

### 1.1 The rule we are knowingly reversing

The desktop product records a team decision: data comes in only by sharing, and other apps are never scraped or tampered with (`docs/product/pages_1.py:98`, `pages_2.py:245`, and "never scrape" in the roadmap's risk table). Its unbuilt phone plan (`pages_2.py:201–257`) was share-sheet-first and Play Store-first.

This plan **reverses that rule for a personal, sideloaded build.** Passive observation is the point of this version. To keep trust despite the change, the plan makes four commitments:

- Everything stays on the phone. There is no cloud in v1.
- Raw screen content is never stored. Only what is extracted from it is kept.
- Every way of watching has its own pause switch, plus a readable "what ERA saw today" log.
- Content observed on screen is **data, never instructions**. This is the desktop's prompt-injection rule, kept unchanged.

A Play Store build that follows the original rule is a recorded open decision (§18), not part of v1.

---

## 2. Decisions

| # | Topic | Decision |
|---|---|---|
| R1.1 | Audience and distribution | Personal use. **Installed over USB only** (adb, from Android Studio or `scripts/install.ps1`). No download links, no Play Store, no wireless debugging. Scale up only if it succeeds (§16) |
| R1.2 | Relationship to the desktop | **Standalone.** The phone runs its own brain. No laptop and no cloud dependency |
| R1.3 | Devices | **Base requirement (15 Dec 2026): 8 GB RAM and 256 GB storage**, mid-range or better. minSdk 31 (Android 12), targetSdk 36. Your phone is the reference device. Memory, not storage, is the limit: all models stay stored on the phone (pushed once over USB) and are loaded into memory one at a time |
| R1.4 | Ways of watching | All eight: share sheet, media sessions, notification listener, usage stats, data-export imports, accessibility reader, screen capture, typed-text capture |
| R1.5 | v1 platforms | **Instagram and Chrome** |
| R1.6 | Where the result shows | In the ERA app (For You, Saves, Ask, You) and in home-screen widgets |
| R1.7 | What carries over | ERA's ideas and designs, rebuilt for the phone (§3) |
| R1.8 | Privacy | ERA's rules stay, plus the passive-watching rules in §10 |
| R1.10 | Languages | English and Hindi (including Hinglish in roman script) |
| R1.11 | Share-only rule | Reversed for this build (§1.1) |
| R2.1 | Stack | Kotlin + Jetpack Compose, widgets in Glance. The brain's **logic** is rewritten in Kotlin. No embedded Python |
| R2.2 | Models | llama.cpp (JNI, GGUF) for the text and vision models, LiteRT-LM for embeddings, ML Kit text recognition v2 for OCR. The specific models were updated by R5.1–R5.7 (§7) |
| R2.3 | Reading screens | Accessibility text first, then accessibility screenshot + OCR, then the vision model on frames, run only while charging |
| R2.4 | Reel audio | Not in v1. Planned for v1.1 after measurement |
| R2.5 | Keyboard | No custom keyboard in v1. Typed searches come from accessibility text-change events |
| R2.6 | Signal weights | §6.2 |
| R2.7 | Feed content | Resurfaced items from your own past, public articles from a fixed feed list, weekly insights |
| R2.8 | Network | No cloud model calls. Only the fixed public feeds, public previews of links you share, and pages an Action task opens in ERA's in-app browser, which you can see. **Models arrive over USB**, not by download |
| R2.9 | v1 modules | §3 |
| R2.10 | Imports | Instagram "Download your information" and Google Takeout Chrome history at setup, with a monthly reminder to re-import |
| R2.11 | Cold start | Imports, an optional interest picker, and a 7-day "learning" badge |
| R2.12 | Battery | Real-time watching ≤ 3–5 % per day. Model work only while charging, screen off and cool |
| R3.1 | Storage | SQLCipher with FTS5. Key in Android Keystore (StrongBox if present). Vectors in sealed int8 files |
| R3.2 | Data model and retention | §9 |
| R3.3 | Screens | Bottom bar updated by R6.12. Plus setup, widgets and a developer screen |
| R3.4 | Hindi | English app text. Bilingual content: Devanagari plus a romanised copy, transliterated hashtags |
| R3.5 | Personalisation extras | v1: time-of-day profiles, combining apps, "because you…", on-phone ranker, visual memory search, resurfacing, plus (R6) spotting intent, life-admin radar, payment safety check, consent centre. v2: subscription finder, Family Wallet, creator map, loops and fatigue, wellbeing. Later: mood, personal LoRA |
| R3.6 | Feedback | Keep · Not for me · More like this · Open, on every card |
| R3.7 | Build order | M0–M7 (§15), reordered by R6.1 |
| R3.8 | Success bar | §16 |
| R3.9 | Location | `ERA/ERA-Android/`, its own git repo. This file is `docs/PLAN.md` |
| R3.10 | Open decisions | §18 |
| R4.1 | Processes | Two processes: the main one (UI, watching, store, brain) and a stateless `:ml` one (llama.cpp, embeddings) that holds no data and has no network code |
| R4.2 | Install and signing | Release build (not debuggable) for daily use, debug build only for development. One release keystore, backed up before the first real install |
| R4.3 | Model delivery | `adb push` to the app's external folder, SHA-256 checked against `models.lock.json`, then moved inside the app |
| R4.4 | Frame budget | At most 150 Reel frames a day (1 frame normally, 3 for long views or rewatches), so the nightly vision work stays around 20 min |
| R4.5 | Background work | WorkManager slices of at most 9 minutes over an idempotent `jobs` table. No foreground service |
| R5.1 | Text model | Default **LFM2.5-1.2B-Instruct** (Q4_0). In M0 it's tested against LFM3-1.7B and Gemma-4-E2B, mainly for Hindi quality. *Replaced by R11.1: Qwen3.5-2B* |
| R5.2 | Where text generation runs | llama.cpp on the **CPU** is the main path. No NPU in v1 |
| R5.3 | GPU use | llama.cpp's GPU (OpenCL) path only on Adreno 7xx/8xx, detected at startup, with CPU fallback. **ExecuTorch's GPU (Vulkan) path is added only if the reference phone has a Mali GPU** |
| R5.4 | Second runtime | **LiteRT-LM** added alongside llama.cpp, behind the same `IMlService` interface. It runs the embeddings, and Gemma-4-E2B if that wins M0 |
| R5.5 | Embeddings | **EmbeddingGemma 2**: the 440M text+image model (388 MB) if Hindi search passes M0, otherwise the 270M text-only one (165 MB). Fallback: EmbeddingGemma 300M |
| R5.6 | Vision model | **MiniCPM-V 4.7-1B** (newer, released Oct 2026) is the main candidate, replacing MiniCPM-V 4.6 (1.3B), which moves to tier 2. Tested in M0 against Qwen3.5-0.8B VL and LFM2.5-VL-1.6B |
| R5.7 | OCR | Keep ML Kit. PaddleOCR PP-OCRv5 Devanagari is tested against it in M0 |
| R5.8 | Android 16 job quotas | The nightly pipeline expects to be stopped mid-run and logs `getStopReason()`. During development, the adb compat flags and standby bucket can relax the quota |
| R5.9 | 16 KB pages | All native libraries are built 16 KB-aligned (M1) |
| R5.10 | Gemini Nano (ML Kit GenAI) | Not used for generation (foreground only). Its background Embeddings API is an open decision |
| R5.11 | Reel audio | Still v1.1. Small Hindi speech-to-text models aren't ready |
| R5.12 | AppFunctions | Not in v1. It can't read other apps. Exposing ERA's own actions is an open decision |
| R6.1 | v1 scope and order | The **Context Wallet**, **Action tasks** (including payments) and **Context trees** are in v1 and are built **before** the watching layer (M1–M3, §15). This replaces the earlier "Wallet and action tasks not planned; Context trees in v2" |
| R6.2 | Context Wallet | Wallet and Memory merge into **one encrypted capsule with three layers**: profile, compressed context (with keywords and evidence links), and a sensitive vault (§8A) |
| R6.3 | Placeholders on the phone | Every model, and every layer except the vault, sees a sensitive value only as a placeholder such as `⟦PAN_1⟧`. Code puts the real value in at the last step, after a biometric check. The on-device model never sees your numbers |
| R6.4 | Wallet input | Share sheet, ML Kit Document Scanner (camera) and the system file and photo pickers. **No DigiLocker API** (it needs registration as an organisation); DigiLocker PDFs come in by sharing |
| R6.5 | Wallet accuracy | Every card starts as **"Check"** until you confirm it, until a ~4B filler model passes M0 on the phone. The deterministic checks (quote in document, Verhoeff for Aadhaar, PAN format, date-of-birth rule) always run |
| R6.6 | Task planning | **On-device task recipes**: about 15 fixed templates ("pay a bill", "renew a policy", "plan an outing"…) whose blanks the text model fills and code checks. No cloud planner |
| R6.7 | Task execution | Only Android intents (calendar, alarm, maps, share, dial) and ERA's **own in-app browser** for web forms. Messages are drafts that you send. ERA **never** drives other apps through accessibility |
| R6.8 | Payments | **UPI intent handoff** (`upi://pay` with payee, amount and note) to your own UPI app, where **you enter the UPI PIN**. ERA asks for a biometric check and runs a payment safety check before every handoff. ERA never sees, stores or types a PIN, CVV or OTP, and the accessibility service is never active in banking or UPI apps |
| R6.9 | Context trees | The desktop tree engine, ported: evidence-based joins, verified readings, playbooks. Dots come from saves, notes, feed stories, Context Wallet lines (never vault values) and, from M4, watched items. Trees can form on their own. Readings run while charging |
| R6.10 | DPDP | Designed as if the DPDP Act applies to every user: itemised consent per purpose in English and Hindi, a consent log, one-tap withdrawal with deletion, export and erasure, a grievance contact, 18+ only. Legal review before anyone else installs ERA (§8D) |
| R6.11 | Fallback without accessibility | A **share-only path** (no accessibility reader) must keep the Context Wallet, Tasks, Trees, Ask and For You working, in case Android restricts accessibility for sideloaded apps (§17) |
| R6.12 | Navigation | Bottom bar **For You · Ask · Wallet · Trees · Tasks**. Saves sit inside For You; the You screen is behind the profile icon (§12) |
| R7.1 | Locked PDFs | Password-protected PDFs (bank statements, e-Aadhaar, e-policies, many bills) are read after you type the password once. It is used in memory and never stored or logged. On Android 15+ `PdfRenderer` opens them directly; on older versions ERA asks you to share an unlocked copy (§8A) |
| R7.2 | List answers in Ask | Ask answers list questions from the Wallet ("what expires this year?", "all my IDs", "bills due this month") with a list built by code from card fields, soonest first, numbers masked. No model (§8) |
| R7.3 | Backup | **Encrypted backup to your laptop over USB**, restored the same way. The file is locked with a passphrase you type and ERA never stores. Vault values stay sealed inside it, so a backup can be made without opening each one (§10) |
| R7.4 | Emulator tests | Instrumented tests (Compose UI and SQLCipher) run on the Android emulator with `gradlew connectedDebugAndroidTest`, using synthetic data only. They are run before every install. Added after the first emulator run found two crashes the JVM tests could not see (§15) |
| R8.1 | Automations from plain words | "Every weekday at 9, brief me", typed in Ask or in Tasks → Automations, becomes a job: a trigger and an action, with your words kept beside them. Rules read the time, days and action first; the text model fills only a name or a message the rules can't read, and where they disagree on structure the rules win. You see the job in plain words and tap Save (§8E) |
| R8.2 | Bounded and signed jobs | Every field is rebuilt from known values and clamped. The job's fixed fields are signed with a Keystore HMAC key (`era.jobs`); a job changed outside the app shows "not signed on this phone" and never runs. Saving a job needs your fingerprint or PIN (§8E) |
| R8.3 | Triggers and when they fire | Four triggers: a time, a save, a Wallet date, a new file in a folder you picked. (R9.7 adds a fifth, moments, and R9.2 a sixth action, prepare.) Time jobs use an inexact alarm (within about 10 minutes, no special permission) with WorkManager as a back-up; up to two hours late they still run, later they are recorded as missed. No market trigger: it needs live prices, which v1 doesn't fetch (§8E) |
| R8.4 | Exactly once | Every fire has a key claimed in a table before anything runs, so a restart or a late wake-up never runs it twice (§8E) |
| R8.5 | Rationed interruptions | What ERA notices on its own goes out at most three times a day (09:00, 13:00, 19:00), built from typed fields, never from a file's text. What you asked for arrives at once; one save job notifies at most 20 times a day (§8E) |
| R8.6 | Rule of Two and agents | A job may combine at most two of: untrusted input, reading your other private data, acting outside the phone; a new-file job can only notify or remind. Five on-phone agents (morning brief, evening and weekly digests, save follow-ups, Wallet watch, learning queue) write cards and never pay, book, send or delete. The laptop's markets, news, niche, spot-finder and opportunity agents, research from an automation and the tool-maker are not planned: they need the laptop's cloud digest or cloud model (§8E) |
| R9.1 | Routine mining | A nightly SQL pass finds what you repeat (saves of a kind, finished tasks, repeated questions, your lead time on Wallet dates) and offers the job as a one-tap card. It becomes a job only through the bounded, signed, fingerprint path of R8.2. Saved-things follow-up first, bills second (§8F) |
| R9.2 | Prepare it for me | A new job action, prepare: an Action task run to its first approval, or a ready list, tree, calendar entry or comparison from your saves. Unopened prepared items expire after 3 days (§8F) |
| R9.3 | Trust ladder | Autonomy per routine: suggest, prepare, do with undo, quiet. Payments, messages, deletions and anything irreversible never pass "prepare" (§8F) |
| R9.4 | Static embeddings first | Meaning search, tastes and tree joins use a static embedding table (a lookup, about 30 MB, no model runtime) in place of word vectors. Which table is chosen by a laptop comparison on the synthetic library, with Hinglish. EmbeddingGemma 2 stays as an optional add-on and is still what image vectors need (§7) |
| R9.5 | One model, night shift | The default install is one text model and the embedding table. Nothing you wait for calls a model except a written Ask answer and planning a task you just asked for (kept, 14 Dec 2026); all other model work runs in one queue while charging, inside a daily budget. The 4B filler, the vision model and EmbeddingGemma become optional add-ons pushed over USB when storage allows (§7) |
| R9.6 | Watching ladder | M4 is split. First the cheap sources (screenshots folder, media sessions, app usage, notification topics, exports), each useful alone; the accessibility reader, screen capture and typed text come last and are judged on what they add (§5.1, §15) |
| R9.7 | Moments | A fifth trigger from cheap signals: charger, headphones or car Bluetooth, time slot, optionally a named Wi-Fi network (own switch, needs the location permission). A moment can only show a card or notify (§8F) |
| R9.8 | Fill from the Wallet | ERA as the Android Autofill service for addresses and document numbers: label shown, value released per field after a fingerprint, every fill logged. Never passwords, PINs, CVVs, OTPs or deny-listed apps. No accessibility is used (§8F) |
| R9.9 | Bills from messages | Bill and due-date messages from business senders become Wallet dates. Personal messages are never read, one-time codes are dropped first, the text is not stored. Its own purpose, off by default; the notice changes from "messaging apps are never read" to "personal messages are never read" when it ships (§8F) |
| R9.10 | One suggestion at a time | One ranked queue for every kind of suggestion, the top one shown, at most 5 new a day, a kind declined three times running goes quiet for 30 days (§8F) |
| R9.11 | ERA measures itself | You → Health shows storage, model minutes, wake-ups, processor time and acceptance per kind; true battery share comes from a USB script. Over the limit two days running, ERA steps down a watching rung (§8F) |
| R10.1 | Tap to scan replaces background reading | 14 Dec 2026. ERA reads a screen only when you tap. Sources 6–8 (the always-on accessibility reader, background screen capture, typed searches) are dropped; one accessibility service now does three things only: shows the bubble, takes screenshots when you tap, and reads the visible text of that screen. Share, the screenshots folder, media, notifications and app usage stay (§5.1) |
| R10.2 | The bubble shows only in chosen apps | A small "Scan with ERA" bubble appears while Instagram, YouTube or Chrome is in front (you can edit the list) and nowhere else. Secure screens (passwords, payments) cannot be captured and are skipped |
| R10.3 | A whole reel = frames + caption | After a tap ERA takes a screenshot about every 1.5 s while the reel plays (up to 20 s, tap again to stop), reads each with on-phone OCR (Latin and Devanagari) and drops the picture at once. The caption and link come from the screen's text, a link you copied, and ERA's browser. No speech capture and no video download |
| R10.4 | ERA's own browser | A browser inside ERA opens a saved link so you can look at the reel or page, and reads its title, description and main text into the save (purpose "Read links", off by default). It is the link's own site you visit, the same as opening it yourself; it is logged |
| R10.5 | Files and photos on the phone (moved from v2) | Photos through Android's photo permission (you may allow only some) and documents in folders you pick. Text is read by OCR and the document reader while charging, at most 300 files a night. ID cards, bank papers and card numbers are kept out of the index and offered to the Wallet. Two purposes, both off by default |
| R10.6 | Cloud on hold | The cloud partner is postponed, not dropped: once the phone app is complete, heavy jobs it cannot do may be offloaded through a placeholder gate like the laptop's. Nothing in v1 depends on it |
| R11.1 | Text model chosen (15 Dec 2026) | **Qwen3.5-2B**, Q4_0 (Apache-2.0, 1.2 GB) replaces LFM2.5-1.2B as the default. In a laptop comparison through the phone's own runtime it was the only candidate to pass the label bar in English, Hindi and Hinglish (24 / 30); LFM2.5 found 10 % of Hindi Wallet fields. LFM2.5-1.2B stays the fallback if the phone is too slow (`scripts/m0/RESULTS-laptop-text.md`) |
| R11.2 | No Wallet filler model for now | No candidate reached the filler bar (90 % field precision, no look-alike cards); the best was 80 %. The rules reader fills the Wallet and every card stays at "Check" until you confirm it (R6.5). Qwen3.5-4B (2.6 GB) is dropped: it alone exceeded the storage budget |

---

## 3. Scope

### v1 (this plan)
| Module | What it does | Desktop source it learns from |
|---|---|---|
| **Watching layer** | Captures events from the sources in §5, each with a pause switch; screens are read only when you tap the scan bubble (R10.1) | new; desktop is share-only |
| **Tap to scan** | A bubble in chosen apps; a tap captures the screen and a playing reel as frames, reads them with OCR, and makes a save (R10.1–R10.3) | new |
| **ERA's browser** | Opens a saved link inside ERA and reads the page into the save (R10.4) | the laptop's browser (`app/src/screens/Browse.tsx`), much reduced |
| **Files and photos** | Indexes your photos and the folders you pick, so Ask can find a photo or a document (R10.5) | `engine/catalog.py`, `known_folders.py`, `reader.py` (the idea, not the code) |
| **Seen log** | "What ERA saw today": every item, why it counted, and a delete button | new |
| **Saves** | Share sheet → a card with quoted evidence (any field without a supporting quote is dropped) | `engine/saves.py` (`ground()`), `docs/heuristics/saves.md` |
| **Interests** | The 35 broad public categories, weighted, with a 30-day half-life | `context/interests.py`, `context/taxonomy.py` |
| **Taste map** | Clusters of what you engage with, named in your own words, decaying over 4, 45 and 365 days | `context/tastemap.py`, `docs/heuristics/taste.md` |
| **Taste model** | Learns how much you'd like an item from "chose A over B" signals, in milliseconds | `engine/taste.py` |
| **For You** | Public articles plus your resurfaced past, ranked on the phone | `cloud/actionai_cloud/world.py` (feed list), tastemap ranking |
| **Ask** | One question bar over saves and everything ERA has seen | `harness/brain.py`, `askall.py`, `docs/heuristics/ask.md`, `retrieval.md` |
| **Context Wallet** | One encrypted capsule: profile, compressed context with keywords, and a sealed vault of documents and numbers (§8A) | `engine/cards.py` (Wallet), `context/store.py` + `docs/techniques/memory-and-context.md` (Memory, context packs) |
| **Context trees** | Join scattered items into one aim, with branches, links and a verified reading (§8B) | `context/tree.py`, `tree_share.py`, `tree_playbooks.json`, `docs/techniques/context-trees.md` |
| **Action tasks** | A sentence becomes a run of steps: reminders, calendar, drafts, in-app web forms and UPI payments you approve (§8C) | `tasks/` (runner, questions, executors, journal), `docs/techniques/action-tasks.md` |
| **Automations and agents** | Standing instructions in plain words ("every weekday at 9, brief me"): a time, save, Wallet-date or new-file trigger and an action; five on-phone agents write cards (§8E) | `harness/automations.py`, `autosched.py`, `agents.py`, `notifier.py`, `docs/techniques/agents-and-automations.md` |
| **Routines and suggestions** | ERA notices repeats and offers to take them over; prepares tasks and lists; a trust ladder; moments; Autofill from the Wallet; bills from messages; one suggestion at a time; a health panel (§8F) | New on the phone. The laptop has no counterpart |
| **Consent centre** | DPDP consent per purpose, consent log, withdrawal, export, erasure (§8D) | `routes/data_rights.py` (export and forget) |
| **You** | Interests, sources, privacy, consent (memory now lives in the Context Wallet) | `context/store.py`, `docs/heuristics/memory.md` |
| **Widgets** | "Next for you" and "Your taste" | `ops/widgets/EraWidgets` (the idea, not the C#) |

### Later
- **v2:** the Family Wallet and subscription finder (§11), the booking helper agent, plus the other v2 extras in §11. (Automations moved into v1 on 13 Dec 2026, R8.)
- **On hold (R10.6):** the cloud partner (privacy protocol, ledgers, a cloud task planner), to offload heavy jobs once the phone app is complete.
- **Not planned:** a full general-purpose browser (ERA's browser opens saved links only, R10.4), and automating other apps through accessibility. Payments go only through the UPI handoff (R6.8). Also the laptop agents and automation parts that need its cloud: markets, news radar, niche finds, spot finder, opportunity scout, research from an automation, and the tool-maker (R8.6).

---

## 4. Platform constraints

These shape the design. Each one should be confirmed on the reference phone during M0.

| Constraint | Effect on ERA |
|---|---|
| Instagram has no public API that exposes your viewing. Chrome history has had no third-party API since Android 6 | Live watching has to read the screen. History comes from data exports |
| Google Play restricts AccessibilityService to genuine accessibility tools | Sideload only (R1.1). The Play build is an open decision |
| **Play Protect fraud protection (India)** can block apps installed from a browser, chat app or file manager when they request Accessibility or the notification listener | **Install over USB with adb only** (decision R1.1), which goes through the normal package installer. Confirm in M0 |
| **Restricted settings** (Android 13+) can stop sideloaded apps enabling Accessibility or the notification listener | adb installs shouldn't trigger it. If a toggle is greyed out anyway: App info → ⋮ → "Allow restricted settings" |
| Google's developer-verification rules for sideloaded apps (announced 2025, rolling out from 2026) | adb installs were the stated exemption. Check again only if ERA is ever installed on someone else's phone |
| `AccessibilityService.takeScreenshot()` needs API 30+ and `canTakeScreenshot`. The system rate-limits it. Windows marked `FLAG_SECURE` return an error | Take screenshots only when the screen has settled and the text is thin. Skip secure windows silently |
| MediaProjection (screen recording) asks for consent **every session** on Android 14+ and needs a `mediaProjection` foreground service | Screen capture is the fallback path and the base for v1.1 audio, not the main path |
| Foreground-service types (Android 14+), Doze and app standby | Real-time capture lives in the accessibility service, which the system binds. Everything heavy runs in WorkManager with constraints |
| Instagram's view IDs are obfuscated and its layouts change often | Instagram parsing goes in a versioned **app adapter**, tested against recorded screen snapshots (§5.4) |
| Thermals on 8 GB phones without a usable NPU | Model work happens only while charging and cool. Read the phone's thermal headroom (`getThermalHeadroom`) before each batch |
| **NPCI and the UPI apps asked Google (Nov 2026) to restrict accessibility, device-admin and overlay permissions for apps installed outside verified stores**, because malware uses them to steal UPI PINs | A sideloaded app that reads screens could be restricted, and one that also hands off payments looks like what they want to block. ERA keeps the accessibility service out of banking and UPI apps, never automates other apps, and keeps a share-only fallback (R6.11) |
| UPI payments | A third-party app can only *start* a UPI payment with an intent; the PIN is always entered in the UPI app. Agentic UPI (Reserve Pay, UPI Circle) is open only through partners such as Razorpay in pilots, not to a sideloaded personal app |

---

## 5. The watching layer

### 5.1 Sources

| # | Source | Android mechanism | What we keep | Default |
|---|---|---|---|---|
| 1 | Share sheet | `ACTION_SEND` intent filter (text, URL, image, video) | A save, the strongest signal | On |
| 2 | Media sessions | `MediaSessionManager.getActiveSessions` via the notification listener | Title, artist or channel, app, duration listened | On |
| 3 | Notifications | `NotificationListenerService` with an **app allow-list** (Instagram, Chrome, plus music apps) | Topics and handles from allow-listed apps only. Personal messages and messaging apps are never read (bill messages from business senders are source 10, a separate switch) | On |
| 4 | Usage stats | `UsageStatsManager` (`PACKAGE_USAGE_STATS`) | Sessions per app, for timing, time-of-day profiles and wellbeing | On |
| 5 | Data exports | Instagram "Download your information" (JSON), Google Takeout Chrome history | Past viewing, likes and saves, with timestamps | At setup, then monthly |
| 6 | Tap to scan (R10.1–R10.3) | `AccessibilityService` limited by `packageNames` to the chosen apps (Instagram, YouTube, Chrome by default): an accessibility overlay bubble; on a tap, `takeScreenshot()` every ~1.5 s for up to 20 s and the visible text of that window | A save: the screen's text (captions, handle, title, address bar) and the OCR text of the frames. Pictures are dropped at once. Password fields are never exposed to accessibility | Off |
| ~~7~~ | ~~Screen capture in the background~~ | Dropped (R10.1) | | |
| ~~8~~ | ~~Typed text~~ | Dropped (R10.1) | | |
| 9 | Screenshots folder (R9.6) | A folder you pick with the system folder picker, scanned like the new-file trigger; each new screenshot is read by OCR while charging | The text and a save-like item; the image is not copied | Off |
| 10 | Bill messages (R9.9) | Incoming messages from business senders only; one-time codes dropped first | Biller, amount, due date, masked account tail, as a Wallet card. Never the text | Off |

**Order of building (R9.6, R10.1).** 1 (built) and 6, tap to scan (built 14 Dec 2026), then 9, 2, 4, 3 and 5, then 10. Sections 5.2 and 5.4 describe the always-on reader that R10.1 dropped; its app adapters live on in the scan's text reading.

### 5.2 The real-time path, cheap and always on

```
accessibility event (scroll, content changed, window changed)
  → debounce until the screen has been still for 500 ms
  → app adapter decides which part of the app this is (Instagram: Reels, Feed, Explore, Search, Profile; Chrome: page, search results)
  → item identity = handle + caption hash, or the canonical URL
  → dwell timer: how long that item has been the main thing on screen with the screen on
  → if the screen's text has fewer than ~40 meaningful characters → takeScreenshot → ML Kit OCR (Latin + Devanagari)
  → extract: topics, handles, hashtags (split and transliterated), 2–3 key phrases, language
  → write one event row; raw text is dropped from memory immediately
  → for Reels with dwell ≥ 3 s and little text: 1 frame (3 if dwell ≥ 8 s or rewatched) → seal → frame_queue,
    at most 150 frames a day (SYSTEM-DESIGN.md §3.2)
```

Budget per event: about 50 ms of CPU, with no model calls apart from OCR. The service does nothing while the screen is off.

### 5.3 The deferred path, while charging

WorkManager jobs, constrained to *charging + device idle + battery not low*, and stopped if the thermal headroom check fails:

1. **Frames:** the vision model tags the queued Reel frames, and EmbeddingGemma 2 gives each frame an image vector in the same space as text. Then the frames and their keys are destroyed.
2. **Enrich:** the text model (Qwen3.5-2B) writes short topic labels for clusters of the day's events, using strict JSON output. Every label must quote words from the extracted data.
3. **Embed:** EmbeddingGemma vectors for new items, saves and feed articles.
4. **Learn:** recompute interests, recluster the taste map, retrain the taste model and the ranker.
5. **Feed:** fetch the public feeds, embed, rank and cache.
6. **Clean up:** apply retention (§9).

Unfinished work carries over to the next charge and never runs on battery. This is the phone version of the desktop's background scheduler (`harness/governor.py`, `docs/heuristics/scheduling.md`).

### 5.4 App adapters

Each app gets one adapter (`InstagramAdapter`, `ChromeAdapter`) with a version number. Each adapter:
- Recognises which part of the app is showing from text, content descriptions and the shape of the screen. It never relies on obfuscated view IDs alone.
- Turns screen content into `{surface, item_id, handle, caption, hashtags, url, title, is_ad}`.
- Labels ads as ads, which count as weak signals.
- Has **golden tests**: screen snapshots recorded with the developer screen and replayed in unit tests. When Instagram updates and a test breaks, we know at once.

Chrome: read the URL from the URL bar. Read the page title and headings from the web content's accessibility tree. Recognise search result pages (Google and others) and pull out the query. Never record Incognito tabs (check the window title and the Incognito indicator).

---

## 6. From signals to interests

### 6.1 The event

```
event(id, ts, app, surface, kind, item_id, dwell_ms, weight, topics[], handles[], lang, source)
kind ∈ {shared, saved, liked, commented, searched, viewed, rewatched, skipped, listened, notified, imported}
```

### 6.2 Weights (starting values, tuned in M7)

| Signal | Weight |
|---|---|
| Explicit share to ERA | 1.0 |
| Save or like | 0.7 |
| Comment | 0.6 |
| Searched for | 0.6 |
| Rewatched, or stayed ≥ 8 s | 0.4 |
| Stayed 3–8 s | 0.15 |
| Skipped in under 1.5 s | −0.05 |
| "Not for me" on a card | −0.6 |
| "More like this" on a card | +0.8 |
| Imported history | 0.5 × the matching live weight, with time decay from its original date |
| Ads | × 0.3 |

### 6.3 Where signals go

- **Interests:** each event adds weight × relevance to at most 3 of the 35 categories, with a 30-day half-life. Rules you write ("less cricket") take a category off the map (`context/interests.py`).
- **Taste map:** event vectors, centred against a public background, are clustered and decayed over 4, 45 and 365 days. Clusters are named from your own words, and never phrased as something you dislike (`context/tastemap.py`).
- **Taste model:** pairs like "kept A over B" and "stayed on A, skipped B" retrain its weights in milliseconds (`engine/taste.py`).
- **Combining apps:** the same entity (creator, brand, place, topic) seen in both Instagram and Chrome within 7 days gets × 1.5.
- **Time-of-day profiles:** interest weights are also stored per (weekday/weekend × 4 parts of the day). The feed blends 70 % overall profile with 30 % profile for the current time slot.

---

## 7. Models

Updated by the research review of 7 Dec 2026 (§20).

| Job | Default | Tested against it in M0 | Runtime | Memory (approx.) |
|---|---|---|---|---|
| Text: labels, save cards, Ask answers, tree readings | **Qwen3.5-2B**, Q4_0, 1.2 GB (R11.1, chosen on the laptop 15 Dec 2026) | Fallback: LFM2.5-1.2B-Instruct (faster, weak in Hindi). Compared and rejected: LFM3-1.7B, Qwen3.5-0.8B | llama.cpp via JNI on the **CPU**. OpenCL GPU only on Adreno 7xx/8xx | ~1.5 GB RAM; about 14 tok/s on 4 laptop threads, so about 5–7 tok/s expected on a phone (to confirm in M0) |
| Vision: Reel frames, shared images | **MiniCPM-V 4.7-1B**, GGUF, the small-text detail mode (replaces 4.6) | Qwen3.5-0.8B VL, LFM2.5-VL-1.6B | llama.cpp | ~1.5–2 GB RAM |
| Vault filler | **None for now** (R11.2): no candidate reached the bar below; the rules reader fills the Wallet and every card stays at "Check" (R6.5) | Qwen3.5-4B dropped (2.6 GB, over the storage budget) | — | — |
| Document capture | **ML Kit Document Scanner** (camera, auto crop and deskew), PDF text layer through PdfRenderer/PDFBox | — | Bundled / Play services | small |
| Embeddings (text **and** images) | **EmbeddingGemma 2**, 440M text+image (388 MB). 768-d cut to 256-d, int8 | EmbeddingGemma 2 270M text-only (165 MB). Fallback: EmbeddingGemma 300M | LiteRT-LM | ~0.2–0.4 GB RAM |
| OCR | ML Kit Text Recognition v2, Latin + Devanagari | PaddleOCR PP-OCRv5 Devanagari mobile (7.5 MB recogniser + detector, ONNX) | Bundled, offline | small |
| Reranker | None in v1. Retrieval uses reciprocal rank fusion. Add a small reranker only if M0 shows room | — | — | — |

**Runtimes:**
- **llama.cpp** runs the text and vision models (GGUF). **LiteRT-LM** runs the embeddings, and Gemma-4-E2B if it wins M0. Both sit behind `IMlService`.
- **No NPU in v1.** For 1–4B models, independent 2026 studies found the CPU generates text as fast as the NPU or faster; the NPU only helps prompt reading.
- **GPU:** llama.cpp's OpenCL path runs only on Adreno 7xx/8xx. If the reference phone has a Mali GPU (Dimensity or Tensor), add ExecuTorch's Vulkan path for reading prompts, which was about 8× faster there.
- **Gemini Nano is not used:** its generation APIs refuse background calls.

**Install profiles (R9.4, R9.5).** With 256 GB as the base (R1.3) storage is no longer the limit; memory is, so models are loaded one at a time. The tiers below stay so ERA works at every tier, but every add-on may be pushed:

| Profile | Holds | Works | Waits for the add-on |
|---|---|---|---|
| **Small (default)** | The text model (Qwen3.5-2B, ~1.2 GB) and a static embedding table (~30 MB) | Everything in v1: cards, Ask, trees, tasks, routines, the brief | Vault cards stay at "Check" until you confirm them (R6.5); reel frames give OCR text only |
| + Vision and image vectors | MiniCPM-V and EmbeddingGemma 2 | Reel frames understood and searchable by picture | — |

A static embedding table is one vector per word piece, averaged per text: a lookup in plain Kotlin, with no runtime to load. It replaces the word vectors built from your own text. The table is chosen on the laptop by measuring retrieval on the synthetic library (English, Hindi, Hinglish) against the current word vectors, and its licence is checked before it is pinned in `models.lock.json`.

**The night shift.** While you wait: rules, full-text search and the embedding lookup, with one exception, a written Ask answer, which falls back to code. Everything else that needs the text model (cards, readings, the brief's wording, mined routines' names) is one queue, run back to back while charging with the model loaded once. `health` records model minutes and megabytes written per day; a night after a day over budget runs a shorter queue.

**Image vectors:** EmbeddingGemma 2 puts screenshots and text in one shared space. Each queued Reel frame and each shared image gets an image vector, so visual memory search can match a frame directly. The vision model's tags still supply the words used for full-text search and labels.

Rules carried over from the desktop: models propose and code decides. Output is strict JSON with thinking turned off. Every extracted fact must quote its source. At most one generative model is loaded at a time on the phone.

### M0 pass thresholds (on the reference phone)
- Text model: ≥ 8 tok/s generation, ≤ 2.5 GB peak RAM, a 200-token card in ≤ 30 s. Also **Hindi/Hinglish quality**: on 20 real captions, a human-judged label is correct for ≥ 75 % of them. Pick the best of the three text candidates.
- Vision: ≤ 8 s per frame while charging. On 30 real Reel frames, the tags are right for ≥ 70 % of them, and Devanagari text in frames is readable. Pick the best of the three vision candidates.
- Embeddings: ≤ 80 ms per text item, ≤ 300 ms per image *(est.)*. On 30 of your own items with Hindi, Hinglish and English queries, the right item is in the top 5 for ≥ 70 %. If EmbeddingGemma 2 misses this, fall back as in the table.
- OCR: readable output on 30 real Hinglish and Devanagari Instagram screenshots; the 3 key phrases right on ≥ 80 % of them. ML Kit and PaddleOCR are compared on the same set.
- Runtime: llama.cpp on CPU vs GPU, and LiteRT-LM, for the winning text model. Record which GPU the phone has (Adreno or Mali).
- Accessibility service: ≤ 3 % battery over a normal day, with no visible jank in Instagram.
- **Vault filler:** on the desktop's 64 synthetic documents (`engine/wallet_eval.py`, English and Hindi), field precision ≥ 90 % and every look-alike rejected, ≤ 90 s per document while charging, peak RAM fits with 500 MB to spare. If Qwen3.5-4B fails on the phone, keep LFM2.5-1.2B with every card at "Check".
- **UPI handoff:** a `upi://pay` intent with a test payee and ₹1 opens your UPI app with the fields filled in, and the result (success, failure, cancelled) comes back to the bench app. You enter the PIN; nothing else is automated.
- **Tree reading:** one 14-dot synthetic tree reads in ≤ 10 minutes while charging with the default text model.

If any of these fails, change the model choice before M1.

---

## 8. Ask

Ask ports the desktop pipeline (`harness/brain.py` `ask()`, `docs/heuristics/ask.md`):

1. **Understand:** rules first, then the text model, to get the intent, search terms, time range, app and kind ("reel", "page").
2. **Gather:** BM25 over FTS5 (with the romanised Hindi column), vector search over items, saves and seen events, and the query's text vector against the stored Reel frame **image** vectors (EmbeddingGemma 2's shared space). All three are merged by reciprocal rank fusion (k = 60).
3. **Choose:** a clear match is shown as the answer. A weaker match is shown as "closest".
4. **Answer and ground:** the model writes an answer only from the retrieved text. Any quote must exist in the source.

**Visual memory search** is the headline use: "that reel about the Goa café last week" → time filter + app filter + topic search over seen events → the item with its handle, when you saw it, and an "Open in Instagram" deep link where a URL is known.

Ask also answers from the Context Wallet ("when does my car insurance expire?") with a sentence built by code from the card's fields, as on the desktop. A number is shown masked, and in full only after a biometric check, for 30 seconds.

**List answers (R7.2).** Questions about many cards get a list, also built by code:
- **By date:** "what expires this month / this year / before March", "what's due this week". Expired cards are listed apart, under "already expired".
- **By kind or section:** "all my IDs", "my insurance policies", "my bills".
- **Each line:** title, issuer, the date that matters and how far away it is, the masked number, and "Check" if you haven't confirmed the card. Soonest first; at most 10 lines, then "and N more" linking to the Wallet section.
- Rejected cards are never listed. Hindi and Hinglish phrasings ("is saal kya expire ho raha hai") use the same rules.

---

## 8A. Context Wallet

The Context Wallet is ERA's compressed, encrypted record of you. It replaces the desktop's separate Wallet and Memory with one capsule in three layers, so every feature reads the same small summary and sensitive values sit in one sealed place.

```
┌──────────────────── CONTEXT WALLET (encrypted, on the phone) ────────────────────┐
│ LAYER 1 · PROFILE          35 interest scores · time-of-day profile      ~1 KB   │
│ LAYER 2 · CONTEXT          compressed lines, ~2–3k tokens in all                  │
│   about me · goals · routines · people/brands/places · keywords · active trees    │
│   every line → evidence ids (the saves, events, cards and trees it came from)     │
│ LAYER 3 · SENSITIVE VAULT  second key, biometric check for every use              │
│   ID numbers, policy and account numbers, addresses, dates of birth, UPI handles  │
│   → layers 1–2 and every model see only ⟦PAN_1⟧, the type and the dates           │
└──────────────────────────────────────────────────────────────────────────────────┘
```

### Layer 1: profile
The interest scores (§6.3) and time-of-day profiles. Used by For You and the widgets.

### Layer 2: compressed context
- **Families of lines**, as in the desktop memory: about me, taste, people and brands, places, goals, routines, rules. Plus three new ones: **keywords**, **active trees** and **commitments** (dates that matter, taken from vault cards without their numbers, e.g. "Car insurance renews by 13 Dec").
- **Compression.** Lines are re-derived every night from kept evidence (events, saves, cards, trees, your feedback), never appended to a log. Each family is capped (e.g. at most 24 brands, 16 creators, 8 goals, 40 keywords), lines decay with time and duplicates merge. The desktop memory stayed at about a hundred lines on histories of 300 to 5,000 saves; the target here is the same.
- **Keywords** are chosen by rules, not a model: terms frequent for you and rare in the public background (TF-IDF), plus named entities (creators, brands, places, companies). Hindi keywords keep Devanagari plus a romanised copy.
- **Your words win.** A line you write or edit is locked; a line you delete is never learned again (desktop rules, `memory-and-context.md`).
- **Context packs.** Ask, Trees and Tasks each get a pack: rules first, then what the purpose needs, then lines close to the request, within a token budget. Each use is logged by line id only.
- **Export (optional):** a ~1,500-character summary of layer 2 to paste into another AI app. Layer 3 never leaves.

### Layer 3: sensitive vault
- **Cards** for important documents: the desktop's 24 card types (Aadhaar, PAN, passport, driving licence, voter ID, insurance, health insurance, bank account, tax, rent agreement, property, vehicle, warranty, offer letter, education, payslip, visa, ticket, loan, subscription…). Each card holds type, holder, issuer, number, dates, amount, the quote each field was read from, and its source files.
- **Other sensitive values**: addresses, dates of birth, UPI handles you pay to, account numbers.
- **Input** (R6.4): share a PDF or photo, scan with the camera (ML Kit Document Scanner crops and straightens), or pick files and photos. Nothing is read from storage without you choosing it.
- **Locked PDFs** (R7.1): when a PDF needs a password, ERA asks for it once ("This PDF is locked. Type its password; ERA uses it only to read this file"), with a hint for common patterns (for example e-Aadhaar: the first four letters of the name in capitals and the birth year). The password is held in memory while the file is read, then cleared; it is never stored, logged or given to a model. A wrong password can be retried or skipped. On Android 14 and older, where `PdfRenderer` can't open locked files, ERA asks you to share an unlocked copy instead.
- **Reading a document**, as on the desktop (`techniques/wallet.md`):
  1. Cheap signals pick candidates (words, valid identifiers).
  2. Text comes from the PDF's own text layer, or from OCR / a document-reading model for photos and scans.
  3. The text model proposes each field **quote first, then value**, under a strict JSON schema.
  4. Code keeps a field only if the quote is in the document and the value is in the quote; checks Aadhaar's Verhoeff digit, PAN and passport formats; and never takes a labelled date of birth as an issue or expiry date.
  5. The card is `review` ("Check") until you confirm it (R6.5).
- **Masking:** numbers show as `••••••234F` everywhere. The full number needs a biometric check and shows for 30 seconds.
- **Whose card:** cards compare the holder with your name, so "my passport" answers with yours in a family's papers.
- **Dates:** expiry and due dates within 90 days rank first; one tap sets a reminder 30 days before; they feed the commitments family in layer 2 and the life-admin radar (§11).
- **Keys:** the vault has its own Keystore key pair, separate from the database key. Values are sealed with the public key (so the nightly reader can add cards while you sleep) and opened only with the private key, which needs a biometric check (`setUserAuthenticationRequired(true)`). Deleting the vault deletes the keys. Details in SYSTEM-DESIGN.md §2.4.

### Placeholders (R6.3)
A task that needs your PAN on a form works with `⟦PAN_1⟧` all the way through: the recipe, the model's output and the approval card show the placeholder and the masked value. At the last step, after a biometric check, code swaps in the real value into the in-app browser's field. The same rule applies to addresses, account numbers and dates of birth. This is the desktop's placeholder idea, applied inside the phone.

---

## 8B. Context trees

People save things in pieces. A context tree joins the pieces that belong to one aim and says what they add up to. This is the desktop engine (`techniques/context-trees.md`), ported to Kotlin.

- **A tree** is an aim in your words and up to 60 **dots**: saves, your notes, public feed stories, Context Wallet lines (never vault values) and, from M4, items you watched.
- **Joins by evidence, not by a model.** Two dots are joined when their vectors are unusually close *compared with your own library* (a z-score against the reference set of everything you saved or watched, with the smaller of the two sides kept). Groups of close dots become **branches**; inside a branch each dot links to its nearest two; at most three links cross branches. Thresholds start at the desktop values (`OUT_Z` 2.5, `LINK_IN` 1.5, `BRIDGE_Z` 4.5, `FIT_MIN` 3.75, `GROW_MIN` 4.25) and are retuned in M2.
- **Narrow model jobs.** The text model writes a gist and a checked quote for each dot, names links (builds on, same thread, backs it up, another angle, puts it to use), and writes the **reading**: pattern, trend, next steps and open questions. One of twelve public **playbooks** (startup, research, skill, purchase, career, money, routine…) guides it.
- **Every sentence is checked** by code: it must rest on a dot or a Context Wallet line, and state no name or number found nowhere in the tree. Sentences that fail are set aside.
- **On the phone:**
  - Readings run **while charging** (the desktop took 90–135 s on a laptop GPU; a phone CPU will take minutes). Until then the tree shows a plain reading built from the counts.
  - **Trees form on their own**: a burst of related saves or watched items ("You're researching X", §11) is offered as a new tree, and a tree can be set to grow on its own.
  - Trees are stored **encrypted** in SQLCipher (on the desktop they were not).
- **Tree → task:** a read tree can be handed to an Action task as its goal and grounding ("turn my Goa trip tree into a plan").
- **Sharing** goes through the Android share sheet as text, Markdown, a picture or a `.actiontree` file sealed with a passphrase, with the desktop's three switches (notes, private dots, sentences about you) and a preview of what stays behind. ERA sends nothing itself.

---

## 8C. Action tasks

An Action task is a job given in one sentence ("pay the electricity bill before it's due", "renew my car insurance", "plan the Goa trip from my tree"). ERA plans it, does the steps it can, asks only what changes the plan, and stops for your approval before anything that cannot be undone. This ports the desktop's runner, questions, approvals and outside log (`techniques/action-tasks.md`), without the cloud.

### Planning: task recipes (R6.6)
The desktop asked a large cloud model for a plan. On the phone, a 1.2B model cannot plan reliably, so ERA ships about 15 **recipes**: fixed step graphs for common jobs, such as pay a bill, renew a policy, book an appointment, plan an outing, compare and buy, follow up on research, set up a routine, prepare documents for an application. The text model picks the recipe and fills its blanks from the goal and the context pack; code checks every blank (types, dates that exist, amounts within your limit). A goal no recipe fits becomes a checklist document plus reminders.

### Steps and how they run (R6.7)

| Step kind | Effect | On Android |
|---|---|---|
| `decide`, `check` | none | Text model with the context pack, on the phone |
| `write` | reversible | A document saved in ERA (Markdown/PDF) |
| `remind`, `schedule` | reversible | ERA's notification; calendar insert and alarm intents |
| `research` | none | Public pages fetched through the in-app browser, signed out; or the fixed feeds |
| `operate` | commit | ERA's **in-app browser** (a WebView you can watch): code fills fields, recognises the final button and stops for approval |
| `message` | commit | A **draft** opened in WhatsApp, SMS or mail; you tap Send |
| `pay` | pay | **UPI intent handoff** (R6.8); you finish in your UPI app |

### Approvals
- The desktop's three levels: **ask first**, **balanced** (default) and **hands off**. A `commit` step asks unless hands off; a `pay` step **always** asks.
- Every approval card shows what will happen in plain lines. Saying yes needs a **biometric check**.
- After a restart, a step that was in the middle of something irreversible is never run again blindly: ERA asks whether it went through.

### Payments (R6.8)
1. **Payment safety check** before the handoff (§11): first payment to this payee, an amount unusual for you, a payee that doesn't match the bill's issuer, urgency words in a request you shared ("pay within 10 minutes", "account will be blocked").
2. **Approval card** with payee, amount and note, then a biometric check.
3. ERA launches `upi://pay?pa=…&pn=…&am=…&tn=…&cu=INR`; Android shows your UPI apps; you pick one and **enter your PIN there**.
4. The UPI app's result (success, failure, cancelled) comes back to the task and is written to the outside log. ERA marks the bill's card as paid only on success.

ERA never sees, stores or types a UPI PIN, card CVV, OTP or net-banking password. Card payments on websites happen in the in-app browser with **you** typing the card details; ERA stops before the pay button as on the desktop.

### Outside log
Every page visited, form filled, draft opened and payment handed off is an entry in a hash-chained log, sealed on the phone, readable on the task and in the consent centre. Each task has its own key; deleting a task destroys the key first. Entries in the log are kept as the record of what was done.

---

## 8D. DPDP compliance

**Status of the law (10 Dec 2026).** The DPDP Rules were notified on 13 November 2025. Consent-manager rules apply from November 2026. The core duties of a data fiduciary (notice, consent, security safeguards, breach handling, erasure, children's data) apply from **13 May 2027**. While ERA is used only by its builder, the Act excludes processing by an individual "for any personal or domestic purpose" (section 3(c)(i)). ERA is still designed as if the Act applies to every user, so scaling up needs no redesign (R6.10).

| DPDP need | How ERA meets it |
|---|---|
| Notice | A plain notice at setup and in the consent centre, in **English and Hindi**: what each purpose collects, why, how long it is kept, and how to withdraw |
| Consent per purpose | Separate switches: watching (each of the 10 sources), Context Wallet, vault, Action tasks, payments, Context trees, automations, feed, and from R9: routines, moments, named Wi-Fi, Autofill, bill messages. Nothing runs before its switch is on |
| Consent record | A local, append-only, hash-chained **consent log**: what you agreed to, when, and which notice version |
| Withdrawal | As easy as giving: one tap turns a purpose off **and deletes its data** (with a short undo window) |
| Rights | Export (Markdown/JSON; vault values masked unless asked for, behind a biometric check), erase per item or everything, correct any Context Wallet line, a grievance contact |
| Security safeguards | SQLCipher, Keystore keys (StrongBox if present), a separate vault key, biometric gates, retention limits, content-free logs |
| Children | 18+ only at setup. Under-18 use would need verifiable parental consent and is not supported |
| Third parties' data | Documents of family members in the vault, and other people's posts on screen, are kept for your personal use only and never shared by ERA |

This is a design, not legal advice. Have a lawyer review it before anyone other than the builder installs ERA.

---

## 8E. Automations and agents

Added 13 Dec 2026 (R8.1–R8.6). Learns from the laptop's `docs/techniques/agents-and-automations.md`; built as **M6A**, after full Ask, because the brief and the follow-ups need saves, the Wallet, trees and the text model in place.

### Jobs
A job is a trigger and an action, with your own words kept beside it.

| Trigger | Fires |
|---|---|
| Time (every day, weekday, week, month, or once, at a time) | At that local time, within about 10 minutes. Up to two hours late it still runs and says the phone was asleep; later it is recorded as missed. A monthly job set for the 31st fires on the last day of shorter months |
| Save (kinds, interests, words, collection, sources) | Seconds after a save is read, once per matching save. Words are matched against what was shared, not only the card |
| Wallet date (within N days, words) | Once per card and date, checked every few hours between 08:00 and 21:00 |
| New file (a folder you picked with the system folder picker, match words) | Once per version of a matching file; folders are scanned when the phone is charging and when ERA opens. Files already in the folder when it is first scanned are only noted, not announced |

| Action | Does |
|---|---|
| Notify | A notification with your message |
| Remind | A reminder relative to the save's or card's date, or some days later |
| Brief | Makes the morning brief now and notifies |
| Run an agent | Runs one of the agents below and notifies with its first card's title |
| File into a collection | Puts the save into a collection of saves (save triggers only) |

A new-file trigger allows only Notify and Remind: a file from outside is the least trusted input, so the most it can cause is a message or a reminder.

### From words to a signed job
Rules read the trigger, time, days and action; the text model fills only a name or a message; where they disagree on structure, the rules win. Every field is rebuilt from known values: names 60 characters, messages 200, up to six match words of 40 characters, days 0–365, a one-off date at most a day in the past and two years ahead. The fixed fields (request, name, trigger, action, creation time, Rule of Two flags) are signed with HMAC-SHA256 under the Keystore key `era.jobs`; pausing a job or recording a fire doesn't need the key. A job whose signed fields changed is listed as "not signed on this phone" and skipped by every trigger until you review and sign it again. Making, signing or switching a job back on needs your fingerprint or PIN. "Run now" carries out the action once as a test, with the newest thing the job would have reacted to.

### Exactly once
Each fire has a key: `time:<due minute>`, `save:<save id>`, `wallet:<card id>:<date>`, `file:<hash of name, size and modified time>`. The key is claimed in `automation_fires` before the action runs; a second claim of the same key does nothing, after a restart too.

### Notifications
- **Rationed:** what ERA notices on its own (the brief's one-line summary, Wallet watch, a new-file job) waits and goes out at 09:00, 13:00 and 19:00, at most three a day; one item shows as itself, more as "n updates". Each item is a template and typed fields (date, amount, count, file label…); nothing from a file's or post's text is ever shown as a sentence.
- **At once:** reminders you set and the jobs you made. One save job notifies at most 20 times a day; further fires still run and are kept in its history.

### Rule of Two
A job may combine at most two of: untrusted input (every trigger counts), reading your other private data (Brief, Run an agent), acting outside the phone. The flags are part of the signature. A job that would need all three doesn't act: it queues a notice that something needs you.

### Agents on the phone
| Agent | Runs | Writes |
|---|---|---|
| Morning brief | 07:15, caught up until 11:00 | Today's reminders and Wallet dates, saves of the last day and a half, one next step chosen by a fixed rule. Written by the text model from those facts only (headline ≤ 10 words, 2–4 lines); plain sentences by rules when no model is pushed |
| Evening and weekly digest | 19:30; Sundays 18:00 | The day's or week's saves, Wallet dates and context changes |
| Save follow-ups | Seconds after a save is read | One next step: a reminder for a dated save, a shopping list for a recipe, "Open in Maps" for a place |
| Wallet watch | 08:00, until 21:00 | Expiries and dues in the next 60 days |
| Learning queue | Saturdays 10:00 | Learning saves of the last 45 days, with a nudge |

Each writes a card on For You with a key (for example `brief:<date>`, so a second brief replaces the first) and an expiry. None of them pays, books, sends a message or deletes anything; carrying something out is an Action task (§8C) with its own approvals.

### Consent
A new purpose, **Automations**, off by default like every purpose. Withdrawing it stops every job and deletes the jobs, their fire history, queued notifications and agent cards.

---

## 8F. Routines, suggestions and trust

Added 14 Dec 2026 (R9.1–R9.11), from `docs/proposals/R9-understand-suggest-do.md`. This closes the loop the product is for: ERA notices what you repeat, suggests the next thing, and takes the repeat over with your say-so. It is built on what exists: jobs and their signing (§8E), Action tasks and approvals (§8C), the helpers' cards, the ranker and feedback (§11).

### First use case: saved things don't get forgotten
Chosen 14 Dec 2026. Bills come second.

| You keep doing this | ERA offers | ERA has ready |
|---|---|---|
| Saving recipes | "File recipes into Dinner ideas" and a weekend shopping list | One merged shopping list from the week's recipes, Saturday morning |
| Saving places or stays in one city | "Make this a trip tree" | The tree, a map link per place, a day-by-day draft |
| Saving events and things with deadlines | A reminder at your usual lead time | A calendar entry, one tap to add |
| Saving courses and how-tos | A weekly learning slot at the time you usually open them | The oldest unopened one on top at that time |
| Saving products | "Tell me when I've saved 3 of a kind" | A side-by-side comparison of the ones you saved |

### Routine mining (R9.1)
A nightly pass, while charging, counts repeats with SQL and no model.

| Repeat | Found in | Suggested job |
|---|---|---|
| Saves of one kind or topic in a steady rhythm | `saves`, `cards` | File into a collection, a weekly list, a tree |
| A task finished 3+ times with the same recipe and card near the same day of the month | `tasks` | A monthly job that prepares the task (R9.2) |
| The same Ask question 3+ times | `ask.recent` | A pinned answer card |
| Wallet dates you act on N days ahead | `tasks`, `vault_cards` | A reminder at your own lead time |
| Stories or saves you open at one time of day | `events`, `feedback` | The brief or learning slot at that time |

A candidate needs 3 occurrences, a regular gap (the spread of gaps is under half their average), and one occurrence inside the last cycle. It becomes a job only through the existing path: bounded, shown in plain words, saved with your fingerprint, signed. A mined job can do nothing a typed job can't. Declining a pattern twice mutes it for 90 days.

### Prepare it for me (R9.2)
A sixth job action, **prepare**. It makes the thing and stops:
- **Prepare a task:** creates an Action task from a recipe and a Wallet card, and runs it to its first approval. Payments always stop there (R6.8).
- **Prepare from saves:** the merged shopping list, the trip tree draft, the calendar entry, the comparison. These are cards with one button.

A prepared item nobody opens expires after 3 days. The Rule of Two holds: the job reads your data and prepares; only your approval acts outside the phone.

### Trust ladder (R9.3)
Each routine earns autonomy on its own.

| Rung | ERA does | Up after | Down when |
|---|---|---|---|
| 1 Suggest | Shows a card | 2 accepts | — |
| 2 Prepare | Has it ready, asks once | 3 approvals with no edits | You edit or decline |
| 3 Do, with undo | Does it, tells you, undo for 10 minutes | You choose "just do it" | One undo |
| 4 Quiet | Does it, listed in the evening digest | Never on its own | Any undo |

Fixed in code: payments, messages to other people, deletions and anything that can't be undone never pass rung 2. Rungs 3 and 4 are only for things ERA can undo itself (filing, a reminder, a list, a tree).

### Moments (R9.7)
A fifth trigger type, built from signals Android hands out without tracking you: the charger, headphones or car Bluetooth connecting, a time slot, and optionally a Wi-Fi network you named. A moment can only show a card or notify, like the new-file trigger. Named Wi-Fi needs the location permission, so it is its own switch, off by default; ERA keeps only a keyed hash of the network name and never a location.

### Fill from the Wallet (R9.8)
ERA can be the phone's Autofill service, the official Android way to fill fields. In another app or a web page, a field for an address, PAN, policy or vehicle number offers "Fill from ERA" with the field's label only. The value is released one field at a time after your fingerprint, through the vault's existing open path, and each fill is written to the outside log. Never offered: password, PIN, CVV and OTP fields (ERA holds none of these), and any app on the banking, UPI and broker deny-list.

Android allows one Autofill service at a time, so choosing ERA can displace a password manager's. M0 checks this on the phone; if it does, the fallback is "copy with fingerprint" from the Wallet card and a quick-settings tile.

### Bills from messages (R9.9)
Bill and due-date messages from billers and banks go into the Wallet without you sharing them.
- Only senders with a registered business header (letters, never a phone number). Personal conversations are never read.
- Messages with a one-time code are dropped by a rule before anything else looks at them.
- Kept: biller, amount, due date, and a masked account tail, read by the Wallet's rule reader. The message text is not stored.
- Its own purpose, **Bill messages**, off by default, with its own line in the notice. This narrows an earlier promise ("messaging apps are never read") to "personal messages are never read", and the notice version goes up when it ships.

### One suggestion at a time (R9.10)
Mined routines, follow-ups, prepared items and moment cards share one ranked queue. For You and the widget show the top one; the rest wait. At most 5 new suggestions a day. Accept, decline and ignore are counted per kind; three declines in a row quiet that kind for 30 days. Each suggestion says why ("you saved 4 recipes this week").

### ERA measures itself (R9.11)
You → Health: storage used (database, models), model minutes, wake-ups, processor seconds, suggestions shown and accepted per kind. Android does not let an app read its own battery share, so the true figure comes from a laptop script over USB (`scripts/battery.ps1`). If load passes its limit two days running, ERA steps down one rung of the watching ladder (§5.1) and tells you.

### Consent
New purposes, each off by default: **Routines** (mining and suggestions; needs Automations), **Screenshots folder**, **Moments**, **Named Wi-Fi** (needs Moments), **Autofill** (needs Vault), **Bill messages** (needs Vault). Withdrawing one deletes what it made.

---

## 9. Data model and retention

Everything lives in one SQLCipher database (`era.db`, WAL mode, FTS5) plus sealed vector files.

| Table | Key columns | Kept for |
|---|---|---|
| `events` | id, ts, app, surface, kind, item_id, dwell_ms, weight, topics, handles, lang, source | 90 days |
| `items` | id, app, url/handle, title, card_text, text_alt (romanised), first_seen, last_seen, times_seen | Until you delete it |
| `items_fts` | title, card_text, text_alt | With `items` |
| `saves`, `cards` | Explicit shares and their grounded cards | Until you delete them |
| `interests` | category, score, by_slot (time-of-day), updated | Decays |
| `taste_clusters` | id, name, centroid ref, weights over 4 / 45 / 365 days | Decays |
| `taste_model` | prototype weights, ranker weights | Overwritten on retrain |
| `context_lines` | Context Wallet layer 2: id, family (about, taste, people, places, goals, routines, rules, keywords, trees, commitments), text, text_alt, origin (`learned`/`yours`), locked, weight, evidence ids, updated. Plus history for undo and tombstones for deleted lines | Learned lines re-derived nightly; yours until you delete them |
| `vault_cards` | Context Wallet layer 3: id, key, type, section, title, holder, issuer, **number (sealed with the vault key)**, number_masked, dates, amount, status (`auto`/`review`/`accepted`/`rejected`), confidence, evidence (masked quotes), sources, mine | Until you delete them |
| `vault_values` | Other sensitive values: placeholder (`⟦PAN_1⟧`…), kind, value sealed with the vault key, masked form | Until you delete them |
| `card_checked`, `card_labels` | Files already read for the vault; your accept/reject verdicts | With the vault |
| `trees`, `tree_dots`, `tree_links`, `tree_readings` | Context trees, as on the desktop (`context/tree.py` schema) | Until you delete them; 5 readings per tree |
| `tasks`, `task_steps`, `task_questions`, `task_approvals` | Action tasks: goal, recipe, autonomy, state, steps, questions and answers, approvals | Until you delete them (the task key is destroyed first) |
| `outside_log` | Hash-chained entries of everything a task did outside ERA (page, form, draft, calendar, UPI handoff and its result) | 1 year; kept when a task is deleted |
| `consent_log` | Hash-chained: purpose, granted/withdrawn, notice version, ts | For the life of the install |
| `feed_items` | url, source, title, summary, vector ref, score, shown, feedback | 14 days |
| `frame_queue` | sealed blob ref, wrapped key, item_id, created | 24 h at most, or until processed |
| `feedback` | item_id, action, ts | 1 year |

The old `memory` table becomes `context_lines`. Files: `vectors/{items,saves,feed,dots}-256.i8` are sealed with AES-GCM. Scanned documents are kept as sealed files under the vault key only if you choose "keep the original"; otherwise only the card is kept. Raw screen text and screenshots are **never** written to disk. The only exception is the sealed Reel frames in the queue.

---

## 10. Security and privacy

- **Keys:** the database key is wrapped by an Android Keystore key (StrongBox if the phone has one) that unlocks with the phone. Each queued frame has its own key, so deleting the key destroys the frame.
- **Vault key:** a second Keystore key pair seals vault numbers and values; opening one needs a biometric-strong check (`setUserAuthenticationRequired(true)`). Without your fingerprint (or device credential) they cannot be decrypted, even by ERA itself. Each task also has its own key, destroyed when the task is deleted.
- **Biometric prompt** (`BiometricPrompt`, the phone's equivalent of Windows Hello): needed to open the raw Seen log, show a full vault number, fill a vault value into a form, approve a `commit` or `pay` step, export data, or delete everything.
- **Placeholders inside the phone:** models, Ask, Trees and task plans see vault values only as `⟦PAN_1⟧`-style placeholders and masked forms (R6.3).
- **Payments:** ERA never sees, stores or types a UPI PIN, CVV, OTP or banking password; it only starts a `upi://pay` intent after your approval (R6.8). `FLAG_SECURE` is set on the Wallet and approval screens so they stay out of screenshots and the recents view.
- **No network for personal data.** The app's network code goes through one `PublicFetcher` that only allows the fixed feed list, fetching a link you explicitly shared, and pages an Action task opens in the in-app browser (visible to you, signed out unless you sign in yourself). Models come over USB, so there is no download traffic. Any other host is refused and counted, mirroring the desktop's single outbound gate.
- **Logs carry no content:** only error types, code locations, counts and timings.
- **Prompt injection:** captions and pages are data. Model prompts wrap observed text in fixed schemas, and nothing observed can trigger an action. Notifications never quote a post's text (`harness/injection.py`).
- **Trust controls:**
  - A pause switch for each source, plus a quick-settings tile "Pause watching for 1 h".
  - The Seen log, where deleting an item removes its events and triggers a recompute.
  - "Delete everything", which removes the keys.
- **Sealing screen:** lists every store with its key and runs a self-test, as on the desktop.
- **Backup over USB** (R7.3): because backup to Google is off and everything lives on the phone, losing the phone would lose the vault. You → Privacy → "Back up to your laptop":
  1. You type a backup passphrase (at least 12 characters, twice). ERA never stores it; a lost passphrase means a lost backup, and the screen says so.
  2. ERA writes one file, `era-backup-<date>.erab`, to `Download/ERA/`: the database contents and the context lines, encrypted with AES-256-GCM under a key derived from the passphrase with Argon2id (as SYSTEM-DESIGN.md §4.4 already chose). Models are not included (`install.ps1` pushes them again).
  3. Vault values are included **still sealed**: each one is also sealed, when it is added, to a separate backup public key whose private half is kept only encrypted under the passphrase. So making a backup needs one biometric check, not one per value, and nothing in the vault is opened to make it. Values added before backups were set up are re-sealed once (one fingerprint each). Details in SYSTEM-DESIGN.md §4.4.1.
  4. `scripts/backup.ps1` pulls the file over adb to the laptop and deletes it from the phone.
  5. Restore: `scripts/restore.ps1` pushes the file back; in setup, "Restore from a backup" asks for the passphrase, then re-seals every vault value under the new phone's vault key.
  A backup runs only when you start it. Withdrawing a purpose doesn't reach into backups already on your laptop, and the export and erasure text (§8D) says so.
- **Things never captured:** Incognito tabs, `FLAG_SECURE` windows, password fields, apps outside the allow-list, Instagram DMs (that part of the app is detected and skipped), and **banking, UPI, broker and trading apps and sites** (package and domain deny-list; the accessibility service ignores their windows entirely).
- **Consent:** every purpose has its own switch and a hash-chained consent log (§8D).

---

## 11. Personalisation features

### v1
1. **Time-of-day profiles:** For You reorders by weekday or weekend and the part of the day (§6.3).
2. **Combining apps:** creators, brands, places and topics are linked across Instagram and Chrome. Seeing the same thing in both boosts it.
3. **"Because you…" on every card:** the top 1–2 reasons (e.g. "you watched 4 reels on #swingtrading"), plus one tap to boost or mute and a slider per topic on the You screen.
4. **On-phone ranker:** a small model (logistic regression or a tiny MLP over taste-model features, interest score, time-slot fit, freshness and source) trained nightly on your feedback. It switches on after ≥ 50 feedback events and is promoted only if it beats the baseline on your held-out feedback. That promotion gate follows the desktop's L2a rule (`training/l2a.py`).
5. **Visual memory search** (§8).
6. **Resurfacing:** old saves and strongly engaged items come back at spaced intervals (1, 3, 7 and 21 days), at most 2 per day in For You.
7. **Spotting intent** (moved up from v2, because trees need it): a burst of related saves, searches and pages becomes a "You're researching X" card, offered as a new Context tree.
8. **Life-admin radar:** joins the modules. A vault date that is coming up meets what you are browsing (car insurance expiring in 30 days while you look at car prices) and becomes a proposed "compare and renew" tree and task.
9. **Payment safety check** before every UPI handoff: first payment to this payee, an amount unusual for you, a payee that doesn't match the bill, urgency words in a shared request (§8C).
10. **Consent centre** as a visible feature: "what ERA may do, and when you said yes" (§8D).

### v2
11. **Subscription finder:** recurring payments from bills and receipts in the vault, with a "cancel" task for each.
12. **Family Wallet:** cards grouped by holder; share one card with a family member offline as a sealed QR code.
13. **Creator map:** who you actually engage with, as opposed to who you follow.
14. **Scroll loops and fatigue:** detect long single-topic loops and mix in niche finds; notice when an interest is fading.
15. **Wellbeing:** time per *topic*, not just per app, with optional gentle nudges.

### Later
16. Mood from what you listen to (genre and energy).
17. A personal LoRA adapter trained overnight.

### For You ranking (v1 baseline)
```
score = 0.75 · taste_map_percentile + 0.25 · interest_score      (desktop split)
      × slot_factor                                               (time-of-day fit, 0.8–1.2)
      + novelty bonus for niche finds
then the learned ranker reorders the top 50 once it has been promoted.
```

**Sources:** the fixed public feed list in `cloud/actionai_cloud/world.py` (BBC, The Hindu, ET, Mint, Indian Express and others by category). In v1 it is fetched directly by the phone, then extended with Hindi outlets. The list is the same for everyone, so fetching it reveals nothing about you.

---

## 12. Screens and widgets

**Look:** every screen uses the locked Mono sunset design in [DESIGN-SYSTEM.md](DESIGN-SYSTEM.md).

**Bottom bar (R6.12):**
- **For You:** the "Seen today" strip at the top, then the ranked feed (articles, resurfaced items, life-admin radar, weekly insight). Every card has Keep · Not for me · More like this · Open, plus its "because" line. A **Saves** tab at the top lists cards by kind (place, food, event, product, how-to, idea…), with search.
- **Ask:** the question bar, recent questions, and answers showing their sources and the steps taken.
- **Wallet:**
  - **Coming up:** the six soonest expiry and due dates, each with "Remind me" and "Start a task".
  - **Cards** by section (Identity, Money and insurance, Health, Home, Work and study, Tickets, Commitments), masked, with "Check" tags; opening one shows each field with the words it was read from, Show (biometric, 30 s), Right / Wrong / Undo.
  - **Add:** scan, share or pick a file.
  - **Your context:** the layer-2 lines by family (editable, lockable, deletable) and your keywords.
- **Trees:** all trees with a small drawing and status; "Forming on their own" seeds; one tree's map, reading with citations, branches, unjoined dots, add and share panels.
- **Tasks:** a box "What should I take care of?", recipes to start from, tasks under way with their "what happens next" line, open questions and approval cards (biometric to approve), and each task's outside log. **Automations** (R8): your jobs in plain words with their next run, last result and history, Pause, Run now and Delete, and "not signed on this phone" for any job that changed outside the app.
- **You** (profile icon, top right): interests (sliders, mute) and taste map; sources (eight switches with status); **consent centre**; privacy and sealing, Seen log (biometric), import data, export, back up to your laptop and restore (R7.3), delete everything.

**Setup:**
1. Welcome and the plain DPDP notice (English and Hindi), 18+ confirmation.
2. Consent per purpose: Context Wallet, vault, trees, tasks, payments, automations, feed, and each watching source. Each can be left off.
3. Turn on the permissions the chosen purposes need, with an explanation and the restricted-settings guide.
4. Import Instagram and Chrome history (if watching is on).
5. Optionally pick 5–10 interests (English or Hindi) and add your first documents to the vault.
6. Check the models pushed over USB (checksums). If any are missing, show "connect USB and run install.ps1".
7. Requires a secure lock screen and an enrolled biometric before anything is stored.

**Widgets (Glance):** "Next for you" (one card, tap to open) and "Your taste" (top 3 clusters with this week's trend).

**Developer screen (hidden, tap the version number 7 times):**
- A live stream of events.
- The adapter's view of the current screen.
- Recording snapshots for golden tests.
- Queue depth.
- Battery and thermal readings.

---

## 13. Hindi and English

- App text: English in v1.
- Stored text keeps the original script plus `text_alt`, a romanised copy, so "khana" finds "खाना" and the reverse. Port the romanisation from the desktop catalog (`engine/catalog.py`, `docs/heuristics/retrieval.md`).
- Hashtags are split (#gharkakhana → ghar ka khana) and transliterated.
- Topic labels use the language of the content. Categories carry English and Hindi names.
- Embeddings: EmbeddingGemma 2's Hindi support isn't documented. M0 checks Hindi and Hinglish retrieval on 30 of your own items. If it fails, use EmbeddingGemma 300M, which was trained on 100+ languages.
- Neither the vision candidates nor PaddleOCR document Hindi quality. M0 tests all of them on real Devanagari screens.

---

## 14. Project layout (Gradle modules)

```
ERA-Android/
  app/            Compose UI, navigation, setup; androidTest/ holds the emulator tests (R7.4)
  observe/        AccessibilityService, NotificationListener, UsageStats, MediaSession, screen capture, app adapters
  brain/          events → interests, taste map, taste model, ranker, cards, Ask
  wallet/         Context Wallet: context lines and packs, keywords, vault cards (candidates, fill, verify, mask), placeholders
  trees/          Context trees: dots, evidence joins, branches, links, signals, playbooks, reading and its checks, sharing
  tasks/          Action tasks: recipes, runner, questions, approvals, executors, in-app browser operator, UPI handoff, outside log; automations and agents (R8): jobs, signing, fire ledger, triggers, notifier
  consent/        Consent notice, per-purpose switches, consent log, withdrawal and erasure, export
  models/         llama.cpp JNI bridge, embedding runtime, ML Kit OCR and Document Scanner, models arriving over USB (checksum check, move inside the app)
  store/          SQLCipher database, FTS, vector files, Keystore (database, vault and task keys), sealing, retention
  feed/           PublicFetcher, RSS parsing, the fixed source list
  imports/        Instagram export and Google Takeout parsers
  work/           WorkManager jobs, charging/idle/thermal checks
  widgets/        Glance widgets
  scripts/        install.ps1 (build → emulator tests → adb install -r → push models → setup checklist), backup.ps1 and restore.ps1 (R7.3), test-emulator.ps1 (R7.4)
  models.lock.json  model file names, sizes, SHA-256
  docs/PLAN.md    this file
  docs/SYSTEM-DESIGN.md  processes, flows, contracts, schema, load, trade-offs
```

**Imports** need **new parsers.** The desktop `engine/exports.py` reads only Instagram *saved* posts and YouTube Watch-later/playlists. Android also needs:
- Instagram's liked posts, viewed posts and watched videos (from the export's activity and ads/topics folders).
- Instagram's own inferred topics, as a cold-start hint.
- Chrome's `BrowserHistory.json` from Takeout.

Keep the desktop's defensive approach: match key names loosely and walk the structure, because export formats drift.

---

## 15. Build order

| Milestone | Contents | Done when |
|---|---|---|
| **M0 — Day-0 tests** (week 1–2) | Phone USB setup. Throwaway benchmark app installed with adb. It runs the comparisons in §7:<br>• Text: Qwen3.5-2B (chosen on the laptop, R11.1) confirmed on the phone, LFM2.5-1.2B as the fallback, on llama.cpp CPU vs GPU vs LiteRT-LM.<br>• Vision: MiniCPM-V 4.7-1B vs Qwen3.5-0.8B VL (tier 2: MiniCPM-V 4.6, LFM2.5-VL-1.6B).<br>• EmbeddingGemma 2 Hindi retrieval.<br>• ML Kit vs PaddleOCR on Hindi screenshots.<br>• **Added by R6:** the vault filler (Qwen3.5-4B) on the desktop's synthetic documents, a UPI intent handoff test, and one synthetic tree reading (M0.md, M0c).<br>One model at a time on the phone (lean M0, M0.md).<br>Also a prototype accessibility service with a battery log and `takeScreenshot` on Instagram, a test of a long WorkManager job on Android 16 (record `getStopReason()`), and noting whether the GPU is Adreno or Mali. Check the assumptions in SYSTEM-DESIGN.md §8 (adb install isn't blocked, accessibility toggle not restricted, Reels not `FLAG_SECURE`) | All the thresholds in §7 pass and the assumptions hold, or the models or approach are changed |
| **M1 — Skeleton, saves and Context Wallet** | Release keystore (backed up), debug and release builds, all native libraries (llama.cpp, LiteRT-LM, SQLCipher, ONNX Runtime) built **16 KB page-aligned**, `scripts/install.ps1`, `models.lock.json` with USB model push and checksum check, Gradle modules, the `:ml` process with AIDL, SQLCipher with FTS5 (confirm FTS5 is in the build), database and vault Keystore keys, consent screens and consent log, share sheet → save → grounded card. **Context Wallet:** scan/share/pick → vault card with quotes and deterministic checks, masking, biometric Show, verdicts, Coming up and reminders; context lines with keywords and editing; placeholders; Wallet answers in Ask.<br>**Added 11 Dec 2026 (R7.1–R7.4):** locked PDFs; list answers in Ask; encrypted backup and restore over USB; emulator UI tests:<br>• Emulator: AVD on Android 16 (x86_64 image, which runs the arm64-only build through its translation layer), started by `scripts/test-emulator.ps1`.<br>• Scenarios: setup and consent; a synthetic PDF shared to the Wallet becomes a "Check" card; Show after an emulated fingerprint; Right, Undo, reminder; Your context add, edit, private, delete and Undo; a list answer in Ask; backup then restore on a wiped emulator.<br>• Instrumented store tests: queries with and without arguments, two connections at once (the two crashes found on 11 Dec), and erasure on withdrawal | A shared reel link becomes a card with quotes, and a scanned policy becomes a checked vault card; "When does my car insurance expire?" is answered from it; all stored encrypted on a release build installed over USB. Also: a locked synthetic PDF becomes a card after its password; "what expires this year?" lists the right cards; a backup restores on a wiped emulator with every vault value intact; the emulator tests pass |
| **M2 — Context trees** | Port of the tree engine: dots from saves, notes, feed stories and context lines; evidence joins against your library; branches and links; gists and quotes; signals; playbooks; reading with sentence checks, run while charging; plain reading as fallback; suggestions and grow-on-its-own; sharing with the three switches | 10+ scattered saves on one topic become a tree whose reading cites them, with no sentence that rests on nothing |
| **M3 — Action tasks** | Recipes, runner (survives restarts), questions (context first, then ask or assume), approvals with biometric, executors (remind, schedule, write, draft message, in-app browser operate), UPI handoff with the payment safety check, outside log, tree → task | "Pay the electricity bill before it's due" goes from the vault card to a reminder and a payment ready in your UPI app; the UPI result is logged; "Plan the Goa trip from my tree" produces a document and calendar entries |
| **M4A — Cheap watching and health** (R9.6, R9.11) | Screenshots folder with OCR, media sessions, app usage, notification topics, Instagram export and Takeout Chrome parsers, the Seen log, pause switches, You → Health, `scripts/battery.ps1`; watched items become tree dots and context evidence | A day of normal use fills the Seen log from these sources with no accessibility service; ERA's load stays inside its budget; your real exports load |
| **M4B — Tap to scan** (R10.1–R10.3) | The accessibility service limited to chosen apps, the bubble, frames every 1.5 s with OCR, the screen's text, the copied link, a save of kind "scan", the purpose and notice | A tap on a playing reel makes a save holding its caption and on-screen text; no picture is kept; nothing happens in apps not on the list |
| **M4C — ERA's browser** (R10.4) | A browser screen for a saved link; a page reader (title, description, main text, Instagram and YouTube captions) that updates the save; the "Read links" purpose; the outside log | Opening a saved reel in ERA's browser adds its caption to the save |
| **M9 — Files and photos** (R10.5) | Photo and folder access, an index table, OCR and the document reader while charging (300 a night), the sensitive-document rule, stored meaning vectors, Ask over files and photos, open the file | Ask finds a photo by the text in it and a PDF by its contents; a photo of an ID card is not indexed and is offered to the Wallet |
| **M5 — Personalisation** | Interests, taste map, taste model, time-of-day profiles, combining apps, feed fetch and ranking, For You, "because" lines, feedback, spotting intent → trees, life-admin radar, widgets | The feed visibly reflects your week; the widgets update |
| **M6 — Ask, You and consent centre** | Full Ask pipeline over everything, visual memory search, You screen, consent centre with withdrawal and erasure, export, ranker training and promotion gate, resurfacing | "That reel about X last week" works on your real data; withdrawing a purpose deletes its data |
| **M6A — Automations and agents** (R8) | Job parser (rules, then the text model for names and messages), bounding, signing with `era.jobs`, the fire ledger, time/save/Wallet/new-file triggers (inexact alarms + WorkManager), the rationed notifier, Rule of Two, the five agents and their cards, Tasks → Automations, "brief me…" in Ask, the Automations consent purpose | "Every weekday at 9, brief me" makes a signed job that fires once at 09:00 for a week and survives a restart without firing twice; a job edited outside the app never runs; a new-file job can't do more than notify or remind |
| **M6B — Notice, suggest, prepare** (R9.1, R9.2, R9.10) | The nightly repeat counter, routine candidates, the suggestion queue and its card, one-tap "make it a job", the prepare action (task to first approval; shopping list, trip tree, calendar entry, comparison from saves), per-kind acceptance. Saves first, then bills | Three weeks of synthetic saves produce the right suggestions and none for noise; an accepted one becomes a signed job; a prepared bill task waits at its approval |
| **M6C — Meaning and the night shift** (R9.4, R9.5) | Laptop comparison of embedding tables, the lookup in Kotlin, item vectors, Ask, tastes and trees switched to it; the single model queue and its budget; install profiles | "Cheap beach stays" finds "budget huts in Palolem" in the tests; no screen path calls the model except a written Ask answer |
| **M6D — Trust and moments** (R9.3, R9.7) | The ladder per job with its counters and undo, the fixed ceiling for irreversible actions, the moment trigger and named places | A filed-into-collection routine climbs to "do, with undo" and drops on an undo; a payment routine cannot pass "prepare" in a test that tries |
| **M6E — Fill from the Wallet** (R9.8) | The Autofill service, field recognition by hints and labels, per-field fingerprint release, the deny-list, outside-log entries, the copy-with-fingerprint fallback | A test form is filled with an address and a policy number after one fingerprint each; a password field and a UPI app get nothing |
| **M6F — Bills from messages** (R9.9) | Business-sender filter, the one-time-code rule, the rule reader on bill text, Wallet cards with source "message", the new purpose and notice version | Synthetic bill messages become Wallet dates; a message with a code and one from a phone number leave no trace |
| **M7 — Two weeks of use** | Daily use, tuning the weights in §6.2 and the tree thresholds, fixing adapters | Measured against §16 |

**Order from here (14 Dec 2026).** Built so far: M1, M2, M3, M5, M6, M6A, M6B, M6C, and from R10 M4B (tap to scan), M4C (ERA's browser) and M9 (files and photos), which pass their unit tests but have not yet run on a phone. Next: put the build on the phone (the M0 checks, then the R10 checks: the bubble, a scan, a page read, a folder and photos indexed), then M4A, M6D, M6E and M6F, then M7.

---

## 16. How we judge success (after two weeks of daily use)

| Measure | Target |
|---|---|
| Top-10 For You items you'd keep | ≥ 60 % |
| Interest profile lines you agree with | ≥ 80 % |
| "What was that thing I saw" questions answered correctly (keep a list of 30) | ≥ 70 % |
| Battery used by ERA per day | ≤ 5 % |
| Accessibility service crashes or disconnections | 0 in a week |
| Vault card fields you mark Right (from your verdicts) | ≥ 95 % of fields shown without "Check" |
| Tree reading sentences you agree rest on the dots shown | ≥ 80 % |
| Tasks that reach their outcome with ≤ 2 questions asked | ≥ 70 % |
| Payments or irreversible steps done without your approval | 0 |
| Vault values found in any model prompt, log or export without your request | 0 (checked by a canary test) |
| Follow-ups and suggestions shown that you act on | ≥ 30 % |
| Saves older than 30 days opened again in the two weeks | ≥ 10 |
| Suggestions you call wrong or annoying | ≤ 1 a day |
| Actions past "prepare" on a payment, message or deletion | 0 |
| One-time codes or personal messages stored anywhere | 0 (checked by a canary test) |
| Storage used by all models and data | ≤ 5 GB (R1.3) |
| Peak RAM of ERA's model process | ≤ 3 GB, one model loaded at a time |

If these hold, open the scale-up decisions in §18.

---

## 17. Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| An Instagram update breaks the adapter | High, repeatedly | Versioned adapter, golden tests, the developer screen for re-recording, and screenshot + OCR as a fallback |
| Battery or heat from the accessibility service | Medium | Debounce, idle while the screen is off, OCR only when text is thin, all models deferred to charging |
| Play Protect or restricted settings blocks the install | Low (USB-only) | adb install only, checked in M0; the restricted-settings workaround is in setup |
| Android 16 job quotas stop the nightly pipeline before it finishes | Medium | Idempotent jobs, `getStopReason()` logging, opening ERA daily keeps its standby bucket high, the backlog alert. During development, the adb compat flags relax the quota |
| Vendor benchmark numbers don't hold on a mid-range phone | Medium | Every model choice is confirmed by M0 on your phone, with two fallback candidates each |
| Losing the release signing key | Low, but severe (it wipes data) | Back up the keystore before the first real install; sealed backups pulled over USB (SYSTEM-DESIGN.md §4.4) |
| The text model is too slow or too weak in Hindi on the phone | Medium | Measured in M0 with fallbacks ready; most real-time work uses no model |
| Reels with little text and spoken content are understood poorly | Medium | Vision model on frames; v1.1 audio decision driven by M7 numbers |
| Feeling watched, a trust problem even for yourself | Medium | Seen log, pause switches, the quick-settings pause, "because" lines, no network for personal data |
| Export formats change | Medium | Loose parsers; the desktop already handles this the same way |
| Something sensitive gets captured (bank or health pages in Chrome) | Medium | A domain deny-list (banking, health, government ID, broker and trading sites) skipped at capture, plus Incognito and `FLAG_SECURE` skipping |
| **Android restricts accessibility for sideloaded apps** (NPCI and UPI apps asked Google for this in Nov 2026) | Medium | Wallet, trees and tasks are built first and don't need accessibility; the share-only fallback keeps them working (R6.11); no accessibility in banking/UPI apps |
| A wrong field in a vault card (wrong date, wrong number) | Medium | Quote-then-value with code checks, "Check" until confirmed, ~4B filler tested in M0, a reminder never relies on an unconfirmed date without saying so |
| A wrong payment (wrong payee or amount) | Low, but severe | Approval card with biometric, payment safety check, the PIN is always entered by you in your UPI app, a paid mark only on a success result |
| Vault values leak into a prompt, a log or an export | Low, but severe | Placeholders everywhere outside the vault, a separate biometric-bound key, a canary test in CI that plants a fake PAN and searches every prompt, log and export for it |
| Losing the phone with the vault on it | Low | Vault key needs your biometric; sealed USB backups; "delete everything" removes the keys |
| Tree readings are slow on a phone CPU | High | Readings run while charging; plain reading from the counts until then |
| The 1.2B model misfills task recipes | Medium | Code checks every blank; anything it can't fill becomes a one-tap question |
| Suggestions feel like nagging | Medium | One at a time, 5 new a day, a declined kind goes quiet, every card says why |
| A mined routine is a coincidence | Medium | Three occurrences with a regular gap, shown as a suggestion only, never made into a job without you |
| Autofill displaces your password manager | Medium | Checked in M0; fallback is copy-with-fingerprint and a quick-settings tile |
| A one-time code or a personal message is read | Low, but severe | Business senders only, the code rule runs first, the text is never stored, a canary test, the purpose is off by default |
| A static embedding table is weak on Hinglish | Medium | Chosen by measurement on our own library; word vectors stay as the fallback; EmbeddingGemma is the add-on |
| The sideload rules for the message or location permissions change | Medium | Each is its own switch; everything else works without them; checked in M0 |

---

## 18. Open decisions (not decided now)

| Decision | What triggers it |
|---|---|
| **Play Store build** following the share-only rule (sharing, media sessions, notification allow-list, imports; no accessibility reader) | §16 met and you want other users |
| **Reel audio** (MediaProjection with audio capture + Hindi speech model) | M7 shows that Reels with little text are a major gap |
| **A full ERA keyboard** (English, Hindi, Hinglish) | Typed-text capture from accessibility proves valuable *and* insufficient |
| **Laptop pairing** (heavy reading offloaded, taste map synced) | The phone's model quality caps the results |
| **Optional cloud** using the desktop's placeholder protocol | A feature needs a large model (research, planning) |
| **More platforms** (YouTube, Spotify, Reddit, X) | v1 is stable; the YouTube adapter comes first |
| File and photo indexing, Family Wallet, subscription finder, booking helper | v2 planning |
| **Agentic UPI** (Reserve Pay / UPI Circle / NPCI's agent protocol) | It opens to apps outside partner pilots, with limits that fit personal use |
| **DigiLocker pull** | A route opens for individuals' own apps without organisation registration |
| **NPU acceleration** (Qualcomm or MediaTek) | Moving to a ≥ 4B model, or prompt reading becoming the bottleneck. Newer Hexagon builds showed large prompt-reading gains |
| **ML Kit GenAI Embeddings API** (EmbeddingGemma 2 through Gemini Nano's system service, works in the background) | It leaves alpha, supports Hindi, and your phone is on its device list |
| **AppFunctions** (Android 16+): expose ERA's own actions to Gemini | You want to ask Gemini to query ERA. Not useful for reading other apps |
| **Second research pass** on screen-understanding models, rerankers, LoRA fine-tuning on the phone, Private Compute Core, other vector indexes | M0 leaves one of these as the bottleneck |

---

## 19. Reading list from the desktop repo

1. `docs/overview.md`, `docs/architecture/README.md`: the product and its shape.
2. `docs/heuristics/taste.md`, `memory.md`, `saves.md`, `ask.md`, `retrieval.md`, `scheduling.md`: the reasons behind the thresholds this plan reuses.
3. `brain/actionai/context/interests.py`, `taxonomy.py`, `tastemap.py`, `engine/taste.py`: the interest and taste models to port.
4. `brain/actionai/engine/saves.py` (`ground()`): grounded cards.
5. `brain/actionai/harness/brain.py` (`ask()`), `askall.py`: Ask.
6. `brain/actionai/engine/exports.py`: the approach to parsing exports.
7. `brain/actionai/harness/injection.py`: why observed content stays data.
8. `docs/techniques/wallet.md`, `brain/actionai/engine/cards.py`, `privacy/identifiers.py`: the vault's reading, checks, masking and "whose card".
9. `docs/techniques/memory-and-context.md`, `context/store.py`: context lines, caps and context packs.
10. `docs/techniques/context-trees.md`, `context/tree.py`, `tree_share.py`, `tree_playbooks.json`: the tree engine.
11. `docs/techniques/action-tasks.md`, `tasks/runner.py`, `questions.py`, `executors.py`, `journal.py`: the task runner, approvals and outside log.
12. `docs/product/pages_2.py:201–257`: the original phone plan this document supersedes.

---

## 20. Research basis (7 Dec 2026)

A fact-checked review searched five areas: small models, Android runtimes, OCR and speech, embeddings, and personalisation and the Android platform. It drew on 21 sources and checked 25 claims, each by three independent votes. 23 claims held and 2 were refuted. Most speed figures come from the vendors and were measured on flagship phones, so M0 re-measures everything on the reference phone.

| Decision | Main evidence |
|---|---|
| R5.1 LFM2.5-1.2B | S25 Ultra CPU, llama.cpp Q4_0: 70 vs 40 tok/s generation and 719 vs 1,306 MB against Qwen3-1.7B. IFEval 86 vs 74 (vendor figures). [Liquid AI blog](https://www.liquid.ai/blog/introducing-lfm2-5-the-next-generation-of-on-device-ai), [model card](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct) |
| R5.2 CPU over NPU | For 1–4B models, the NPU gives about 1.05–1.2× end to end on generation. Qwen2.5-1.5B: 55.7 tok/s on CPU vs 23–33 on NPU. [arXiv 2605.27435](https://arxiv.org/html/2605.27435), [arXiv 2607.05475](https://arxiv.org/pdf/2607.05475) |
| R5.3 GPU rules | OpenCL verified on Adreno 750/810/830/840; 6xx likely unsupported. [llama.cpp OpenCL docs](https://raw.githubusercontent.com/ggml-org/llama.cpp/HEAD/docs/backend/OPENCL.md). ExecuTorch Vulkan on Mali: 591–602 vs 75–76 tok/s for reading prompts. [arXiv 2605.08195](https://arxiv.org/pdf/2605.08195) |
| R5.4 LiteRT-LM | Google's production runtime. Gemma-4-E2B on an S26 Ultra: 47 tok/s generation on CPU and 52 on GPU. [LiteRT-LM](https://developers.google.com/edge/litert-lm/overview), [Google blog](https://developers.googleblog.com/en/litert-the-universal-framework-for-on-device-ai/) |
| R5.5 EmbeddingGemma 2 | Text, images, video frames and audio in one space. 270M / 440M / 740M variants; ~191 MB RAM for text only. [Google blog](https://developers.googleblog.com/en/google-ai-edge-with-embeddinggemma-2/) |
| R5.6 MiniCPM-V 4.6 | 1.3B (SigLIP2 + Qwen3.5-0.8B), Apache-2.0, GGUF in ~2 GB, 4× token mode for small text. This claim was not fact-checked. [NYU Shanghai](https://rits.shanghai.nyu.edu/ai/minicpm-v-4-6-a-1-3b-multimodal-model-built-for-phones/) |
| R5.7 PaddleOCR | PP-OCRv5 Devanagari mobile recogniser, 7.5 MB. Its published accuracy figures conflict. [PaddleOCR](https://www.paddleocr.ai/v3.7.0/en/version3.x/algorithm/PP-OCRv5/PP-OCRv5_multi_languages.html) |
| R5.8–R5.9 Android 16 | Job runtime quotas now apply to all apps, including WorkManager, and a foreground service no longer exempts them. There's a 16 KB page-size compatibility mode for native code that isn't aligned. [Android 16 changes](https://developer.android.com/about/versions/16/behavior-changes-all) |
| R5.10 Gemini Nano | Generation APIs are foreground-only (`BACKGROUND_USE_BLOCKED`). The Embeddings API is alpha and limited to certain devices. [ML Kit GenAI](https://developers.google.com/ml-kit/genai) |
| R5.11 Hindi speech-to-text | Shruti (55M) rates itself FAIL for Hindi. indic-lekhan (25.8M) outputs only Hindi script. [Shruti](https://huggingface.co/udgamlabs/Shruti-ONNX), [indic-lekhan](https://huggingface.co/Henil1/indic-lekhan) |
| R5.12 AppFunctions | Calling other apps' functions needs a permission reserved for system assistants. [AppFunctions](https://developer.android.com/ai/appfunctions) |

**Not covered by the review** (current choices stand by default): screen-understanding models, rerankers, LoRA fine-tuning on the phone, Private Compute Core, other vector indexes and embedding models.

### Sources for the scope update (10 Dec 2026)

These were single searches, mostly news and law-firm commentary, not a fact-checked review. Check the primary documents before relying on the dates.

| Decision | Main evidence |
|---|---|
| R6.10 DPDP timeline | Rules notified 13 Nov 2025; consent-manager rules from Nov 2026; most fiduciary duties from 13 May 2027. [Mondaq / AZB](https://webiis08.mondaq.com/india/data-protection/1706878/indias-digital-personal-data-protection-act-phased-rollout-and-key-compliance-milestones), [Legal500 / Saga Legal](https://www.legal500.com/firms/237811-saga-legal/c-india/news-and-developments/the-privacy-timer-starts-now-analysing-the-dpdp-rules-and-its-18-month-countdown) |
| R6.11 Accessibility risk | NPCI and UPI apps asked Google to restrict accessibility, device-admin and overlay permissions for apps from outside verified stores. [Business Today, 17 Nov 2026](https://www.businesstoday.in/technology/story/npci-upi-apps-seek-googles-intervention-to-curb-cyber-fraud-report-567919-2026-11-17) |
| R6.8 Payments | Agentic UPI exists only as partner pilots (Razorpay with NPCI on Reserve Pay / UPI Circle); a broader agent protocol was reported but not confirmed as launched. [Business Today](https://www.businesstoday.in/amp/tech-today/news/story/razorpay-npci-openai-launch-pilot-for-agentic-payments-where-ai-powered-shopping-meets-upi-497545-2025-10-09), [Inc42](https://inc42.com/buzz/npci-to-launch-agentic-payments-on-upi-report/) |
| R6.4 No DigiLocker API | Integration starts with registration on API Setu as an organisation. [DigiLocker onboarding FAQ](https://www.digilocker.gov.in/assets/FAQ%20DL%20EL_onboarding.pdf) |
| Market comparison | Pixel Magic Cue, Galaxy Now Nudge / Now Brief, Nothing Essential Space. [9to5Google](https://9to5google.com/2026/02/25/samsung-galaxy-now-nudge-works-like-magic-cue/), [Android Central](https://www.androidcentral.com/apps-software/nothing-essential-space-ai-hub-what-pixel-screenshots-should-have-been) |
