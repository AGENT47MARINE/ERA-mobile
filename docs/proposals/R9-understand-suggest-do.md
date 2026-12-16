# R9: from "ERA knows things" to "ERA notices, suggests and does"

| | |
|---|---|
| Status | **Agreed 14 December 2026: all 11 proposals accepted.** Now PLAN.md decisions R9.1–R9.11 and §8F, and SYSTEM-DESIGN.md §3.7. Where this file and PLAN.md differ, PLAN.md wins |
| Written | 14 December 2026, after M6A |
| Aim | Close the loop: whatever you do, ERA understands it, suggests the next thing, and takes over the repeats, on a real phone with little storage and a normal battery |

Each proposal's **Decision** line shows what was agreed and where it went. New ideas go under "Your ideas" and become R10.

---

## 1. Where the product stands

What is built (unit-tested, never run on a phone): saves and cards, the Wallet and vault, trees, Action tasks with a UPI handoff, the For You feed and taste profile, Ask, automations and five helpers.

Three gaps keep it from being something a person uses every day:

1. **You have to do the teaching.** ERA learns only from what you share to it. Automations exist, but you must think of them and type them. Nothing watches for a repeat and offers to take it over.
2. **Understanding is word-matching.** Meaning search, tastes and tree joins use word vectors built from your own text, because no embedding model runs on the phone (`MlService.embed` returns nothing).
3. **Feasibility is unproven.** Nothing has run on the device. The planned way to see what you do (the screen reader, M4) is the heaviest and most fragile source, and it is planned as one large milestone.

The proposals below are ordered so that each one works with what exists and makes the next one cheaper.

---

## 2. Proposals

### P1. Routine mining: ERA proposes the automation, you tap yes

**What you get.** A card: "You've paid Tata Power around the 5th for three months. Want ERA to prepare it each month?" One tap makes the job. This is the centre of the product idea: understand, then suggest, then do.

**How.** A nightly pass counts repeats in data ERA already has, with plain SQL and no model:

| Repeat found in | Becomes |
|---|---|
| Tasks finished 2+ times with the same recipe and card, at a similar day of month | A monthly job that prepares the task |
| Saves of one kind or topic arriving in a steady rhythm | "File these into a collection" or a weekly digest of them |
| The same Ask question 3+ times | A pinned answer card or a widget line |
| Wallet dates you always act on N days ahead | A reminder at your own lead time, not a fixed 30 days |
| Feed stories you open at one time of day | The brief at that time |

A candidate needs at least 3 occurrences, a regular gap, and one within the last cycle. It is turned into a job by the existing parser path (`Jobs.bound`, signing, fingerprint to save), so a mined job can do nothing a typed job can't. Declining a suggestion twice mutes that pattern.

**Cost on the phone.** A few SQL queries a night while charging. No new permission.

**Needs.** A `routine_candidates` table; one new helper card kind.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.1.

---

### P2. "Prepare it for me": automations that start a task and stop at your approval

**What you get.** The monthly bill job doesn't just remind you. At 9 am the task is already planned, the amount read from the newest bill, and one notification says "Electricity bill ₹1,240 is ready: approve to open your UPI app."

**How.** A new automation action, `prepare_task`, which creates an Action task from a recipe and a Wallet card and runs it only up to its first approval. The runner already stops there; payments always ask. The Rule of Two still holds because the job itself never acts outside the phone: your approval does.

**Why it matters.** Today a job can notify, remind, brief or file. None of those removes work. This is the first one that does.

**Risk.** A job that prepares tasks nobody approves creates clutter: unapproved prepared tasks expire after 3 days.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.2.

---

### P3. A trust ladder per routine

**What you get.** ERA earns autonomy one routine at a time instead of through one global setting.

| Rung | ERA does | Moves up after | Moves down when |
|---|---|---|---|
| 1 Suggest | Shows a card | You accept 2 times | |
| 2 Prepare | Has it ready, asks once | 3 approvals with no edits | You edit or decline |
| 3 Do, with undo | Does it, tells you, undo for 10 minutes | You say "just do it" | You undo once |
| 4 Quiet | Does it, listed in the evening digest | Never on its own | Any undo |

Payments, messages to other people and deletions never pass rung 2. That is fixed in code, like the UPI rule.

**How.** A `trust` column on the job and a counter updated from approvals; the runner's existing levels (ask first, balanced, hands off) map onto rungs 1–3.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.3.

---

### P4. Real meaning on a small phone: static embeddings

**What you get.** "That reel about cheap beach stays" finds the save that says "budget huts in Palolem". Tastes and tree joins get sharper too.

**How.** Instead of running an embedding model through llama.cpp, ship a **static embedding table**: one vector per word piece, averaged per text. It is a lookup, written in plain Kotlin, with no model runtime, no GPU and no warm-up. Tables of this kind are about 8–30 MB and embed thousands of texts a second on a phone CPU. It drops into the place `WordVectors` holds today in Ask, the taste map and trees.

**Cost.** About 30 MB of storage, pushed over USB like the other models. Vectors for 5,000 items at 256 dimensions stored as bytes are about 1.3 MB.

**To check before agreeing.** Which table (multilingual matters for Hinglish), its licence, and its measured quality on our own synthetic library against the current word vectors. I would run that comparison on the laptop first.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.4.

---

### P5. One small model, working the night shift

**What you get.** A phone that stays fast and cool. Everything you wait for is instant; anything that needs the text model is finished by morning.

**How.** Make the rule explicit and enforce it in one place:

- **While you wait (under 300 ms):** rules, FTS, static embeddings. No model call on the screen path except a written Ask answer, which already falls back to code.
- **Night shift (charging, idle):** one queue for model cards, tree readings, the brief's wording, routine mining, the ranker. One model loaded once, jobs run back to back, then unloaded.
- **One model:** a single text model of about 1 GB at 4-bit, for every job. No second model for vision or reranking in v1.

A daily budget (minutes of model time, megabytes written) is recorded in `health`; when yesterday went over, tonight's queue is cut.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.5.

---

### P6. A cheaper ladder for seeing what you do (reshapes M4)

**What you get.** ERA starts learning from your day in the first week, not after the hardest milestone.

**How.** Split M4 into rungs, cheapest and most reliable first. Each rung is its own consent switch (they already exist) and is useful alone:

| Rung | Source | Cost | Gives |
|---|---|---|---|
| a | Share sheet (built) | None | What you chose to keep |
| b | Screenshots folder, through the folder trigger built in M6A, read on-device with OCR | Low; runs when charging | What you thought worth capturing, from any app |
| c | Media session: what's playing | Very low; event-driven | Music and video taste, time of day |
| d | App usage totals | Very low; one query a day | Routines by time slot, for P1 and P7 |
| e | Notification topics from the allowed apps | Low | What you follow |
| f | Your Instagram and Google exports | One-off import | History on day one |
| g | Screen reader for Instagram and Chrome | Highest: battery, breakage when apps update | Dwell time and what you only looked at |

Rungs a–f need no accessibility service. Rung g stays in the plan but comes last and is judged on what it adds over a–f.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.6.

---

### P7. Moments: the right card at the right time, without watching

**What you get.** The shopping list when you reach the market. The brief when you unplug in the morning. Tonight's saved video when headphones connect in the evening.

**How.** A fifth trigger type built only from signals Android hands out cheaply, with no location tracking: charger connected or removed, headphones or car Bluetooth connected, a Wi-Fi network you named ("home", "office") joined or left, time slot. A moment trigger can only surface a card or notify; it is as limited as the new-file trigger.

**Risk.** Named Wi-Fi needs the location permission on Android. If that is too much, drop Wi-Fi and keep the rest.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.7.

---

### P8. Fill forms from the Wallet (Android Autofill)

**What you get.** In any app or website, tapping an address, PAN, policy number or vehicle number field offers "Fill from ERA". This is the most frequent repetitive task on a phone, and ERA already holds the data.

**How.** ERA registers as an Autofill service, the official Android way to fill fields, with no accessibility service. A suggestion shows only the field's label ("Car insurance policy number"); the value is released after a fingerprint, one field at a time, through the existing vault open path. Banking, UPI and password fields are never offered: ERA holds no passwords, PINs, CVVs or OTPs.

**Risk.** It is a sensitive surface. It needs its own consent purpose, its own entry in the outside log for every fill, and a deny-list of apps.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.8.

---

### P9. Bills that arrive by SMS go straight into the Wallet

**What you get.** "Your electricity bill of ₹1,240 is due on 5 Jan" turns into a Wallet date without you sharing anything. With P1 and P2, the bill is then prepared for approval on its own.

**How.** Read only transactional senders (the coded sender IDs banks and billers use), never personal chats, and keep only biller, amount and due date, which the existing rule reader already extracts from documents.

**This changes a current promise.** The notice says messaging apps are never read. This would need a new consent purpose, a new line in the notice, and your explicit yes. OTP messages are dropped before anything is parsed. I am listing it because it is the highest-value source for the bills use case in India, not because it should be assumed.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.9.

---

### P10. One suggestion at a time, and ERA learns which ones you want

**What you get.** No pile of cards. One "next thing" on the widget and at the top of For You, and it gets better.

**How.** Every suggestion (a mined routine, a follow-up, a prepared task, a moment card) goes through one ranked queue with a daily cap. Accept, decline and ignore are recorded per kind; a kind declined three times in a row goes quiet for a month. The ranker and feedback tables from M5 already do this for stories.

**Decision:** Yes (14 Dec 2026). PLAN.md R9.10.

---

### P11. A feasibility panel: ERA measures itself

**What you get.** Proof it is practical, on your own phone: You → Health shows yesterday's battery share, storage used, model minutes, how many suggestions you accepted.

**How.** The `health` table already counts events. Add database and model sizes, per-kind acceptance, and ERA's own load: processor seconds, model minutes and wake-ups. If that load passes a limit two days running, ERA steps down a rung on P6 by itself and says so.

**Correction (14 Dec 2026).** Android doesn't let an ordinary app read its own battery share, so the panel shows the load figures above. The true battery percentage is read over USB by a laptop script (`adb shell dumpsys batterystats`).

**Decision:** Yes (14 Dec 2026). PLAN.md R9.11.

---

## 2A. First use case: saved things don't get forgotten (chosen 14 Dec 2026)

The repeat ERA takes over first: you save something, then never come back to it. What P1, P2 and P10 mean for saves:

| You keep doing this | ERA offers (P1) | ERA has ready (P2) |
|---|---|---|
| Saving recipes | "File recipes into Dinner ideas" and a weekend shopping list | One merged shopping list from this week's recipes, on Saturday morning |
| Saving places or stays in one city | "Make this a trip tree" | The tree, with a map link per place and a day-by-day draft |
| Saving events and things with deadlines | A reminder at your usual lead time | A calendar entry ready to add, one tap |
| Saving courses and how-tos | A weekly learning slot at the time you usually open them | The oldest unopened one, on top, at that time |
| Saving products | "Tell me when I've saved 3 of a kind" | A side-by-side comparison of the ones you saved |

Built already and reused: the save follow-up helper (reminder, shopping list, Open in Maps), collections, trees from saves, resurfacing, the calendar and maps handoffs in Action tasks. New work: the nightly repeat counter over saves, the suggestion card with one-tap "make it a job", the merged outputs in the right-hand column, and the single ranked queue (P10).

How we will know it works: of the follow-ups shown in a week, how many you act on (target to agree), and how many saves older than 30 days were opened again.

**Decided in PLAN.md §15:** suggest and prepare are built together for saves, in milestone M6B.

---

## 3. Suggested order

| Step | Proposals | Why here |
|---|---|---|
| 0 | Put the current build on the phone (M0 checks) | Every number below is a guess until then |
| 1 | P1, P2, P10 | The whole "notice, suggest, do" loop, using only data ERA already has |
| 2 | P4, P5 | Makes understanding good and keeps the phone cool |
| 3 | P6 rungs b–f, P11 | Adds what you do, cheapest first, with a meter |
| 4 | P3, P7 | Autonomy and timing, once there are routines to apply them to |
| 5 | P8 | Largest new surface; worth its own milestone |
| 6 | P9, P6 rung g | The two that most need a privacy decision or carry most risk |

## 4. What I would not do

- A bigger or second model. Storage is the tightest limit, and rules already do most of the work.
- Automating other apps through accessibility taps. It breaks with every app update and is the riskiest thing an assistant can do unattended.
- Any cloud step. It would undo the one promise that makes people let ERA see this much.

## 5. Open questions for you

1. ~~Which single everyday repeat should ERA take over first?~~ **Answered 14 Dec 2026: saved-things follow-up.** See section 2A.
2. Is reading transactional SMS (P9) acceptable at all?
3. Is the location permission acceptable for named Wi-Fi (P7)?
4. How much storage can ERA have in total: 1 GB, 2 GB?

## 6. Your ideas

*(add here)*

## 7. Decisions log

| Date | Proposal | Decision | Notes |
|---|---|---|---|
| 14 Dec 2026 | P1–P11 | Yes to all | Written into PLAN.md as R9.1–R9.11. P9 (bill SMS) and P7 (named Wi-Fi) each stay behind their own switch, off by default |
| 14 Dec 2026 | First repeat to take over | Saved-things follow-up | Bills come second. P1, P2 and P10 are shaped around saves first (section 2A) |
