# Text model comparison on the laptop (15 Dec 2026)

Four candidates for the phone's text model, run through **the phone's own generate code** (`models/src/main/cpp/era_llm.cpp`, rebuilt for Windows: same chat template, same JSON-schema grammar, greedy decoding) on 4 CPU threads. Graded with the app's own checks (`SaveCards.fromModel`, `Verifier.finalize`) by `wallet/src/test/.../ModelBenchTest.kt`. Only made-up data: 30 captions (10 English, 10 Hindi, 10 Hinglish) and the laptop's 64 synthetic Wallet documents (10 Hindi, 12 look-alikes).

Files (outside OneDrive): `%USERPROFILE%\era-models-eval\` — `models\manifest.txt` (repo, revision, SHA-256), `bench\` (runner, captions, prompts, replies, grades).

| Model (Q4_0) | Size | Licence | Save cards made | Kind right (en / hi / hinglish) | Card fields right | Wallet field precision / recall / Hindi recall | Wallet type right | Look-alike cards | Write speed, 4 laptop threads | One card |
|---|---|---|---|---|---|---|---|---|---|---|
| LFM2.5-1.2B-Instruct | 696 MB | LFM 1.0 | 30 / 30 | 7 / 7 / 8 (22) | 20 / 38 | 0.78 / 0.58 / **0.10** | 30 / 52 | 0 | 31 tok/s | 12 s |
| LFM3-1.7B | 1,050 MB | LFM 1.0 | 29 / 30 | 7 / 8 / 7 (22) | 20 / 37 | 0.80 / 0.57 / 0.72 | 25 / 52 | 0 | 19 tok/s | 26 s |
| Qwen3.5-0.8B | 507 MB | Apache-2.0 | 26 / 30 | 5 / 4 / 2 (11) | 18 / 34 | 0.53 / 0.31 / 0.44 | 22 / 52 | 2 | 19 tok/s | 24 s |
| **Qwen3.5-2B** | 1,215 MB | Apache-2.0 | **30 / 30** | **8 / 8 / 8 (24)** | **25 / 38** | 0.77 / **0.70** / 0.62 | **43 / 52** | 2 | 14 tok/s | 33 s |

Save-card columns are with a 900-token reply limit. At the app's current 450 tokens, 10–14 of 30 replies were cut off for every model except LFM2.5 (cards made: 29, 16, 18, 20), because the schema makes the model write all nine fields with a quote even when they are empty.

## Reading

- **Captions:** Qwen3.5-2B is the only model that passes the plan's label bar (≥ 75 %): 24 / 30, the same in all three languages. LFM2.5 is fast but finds almost nothing in Hindi.
- **Wallet:** no model reaches the filler bar (field precision ≥ 90 %, every look-alike rejected). The rules reader stays the Wallet's reader, with every card at "Check" (R6.5); a model may only suggest.
- **Speed:** a phone core is roughly 2–3× slower than this laptop's, so Qwen3.5-2B would write about 5–7 tok/s, a card in about a minute. That misses the 8 tok/s live bar, but cards already run in the night-shift queue; only a written Ask answer is live (it falls back to code when slow). To be confirmed on the phone (M0).
- **LFM3** repeats itself under greedy decoding (its card recommends a repeat penalty the phone does not use).

## App issues found

1. The 450-token save-card limit cuts off replies; raise it or make empty fields cheaper to write.
2. `SaveCards.ground` accepted "₹3,500" as a city: it checks the words are in the caption, not that they fit the field.
3. Models write wrong years (2023, 2024) for dates without a year; the date check keeps only dates written in the text, so these are dropped, but the field is then missing.
