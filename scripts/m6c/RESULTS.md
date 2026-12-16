# M6C embedding-table comparison (14 Dec 2026)

Run: `python -I compare.py library.json <models dir>`. It uses a laptop venv at `%USERPROFILE%\era-m6c` (huggingface_hub, tokenizers, safetensors, numpy). The tables were downloaded there, outside OneDrive. Nothing here ships.

**Data:** 50 synthetic saves (40 English, 5 Hindi, 5 Hinglish) and 37 questions (14 English, 11 Hindi, 12 Hinglish). Most questions share no words with the save they should find.

**Hit@5:** a question counts as a hit when one of its right saves is in the top five. The bar (SYSTEM-DESIGN assumption 12) is 60 % or more in each language.

## Candidates

| Table | Licence | Revision | sha256 of the downloaded file |
|---|---|---|---|
| `minishlab/potion-multilingual-128M` | MIT | 73908c34… | 14b5eb39cb4ce5666da8ad1f3dc6be4346e9b2d601c073302fa0a31bf7943397 |
| `sentence-transformers/static-similarity-mrl-multilingual-v1` | Apache-2.0 | b68f4122… | 8245ab78ee71dded845a82d2270fcb9e785b29dad0e1619f69d5390c47d9ba00 |

## Results

| Variant | Phone size | en | hi | hl | MRR en / hi / hl |
|---|---|---|---|---|---|
| Word vectors (today) | 0 | 64 % | 18 % | 83 % | 0.50 / 0.18 / 0.63 |
| potion 256 int8, trimmed to Latin + Devanagari | 73.8 MB | 100 % | 91 % | 83 % | 0.91 / 0.83 / 0.65 |
| potion 128 (PCA) int8, trimmed | ~37 MB | 100 % | 91 % | 75 % | 0.79 / 0.83 / 0.72 |
| **mrl 256 int8** | **27.1 MB** | **100 %** | **91 %** | **92 %** | **0.85 / 0.74 / 0.80** |
| mrl 128 int8 | 13.6 MB | 93 % | 73 % | 92 % | 0.86 / 0.54 / 0.71 |
| any table + word vectors, plain RRF (k=60) | | 86 % | 55–64 % | 75–83 % | worse than the table alone |
| any table + word vectors ×0.3, k=10 | | same hit@5 as the table alone | | | slightly lower MRR |

Notes:
- int8 storage costs nothing measurable. Trimming potion to Latin and Devanagari pieces is lossless for these languages, but it still leaves 284k pieces.
- mrl's tokeniser lowercases and strips accents, which drops some Hindi vowel signs (सस्ते → स ##सत). It still scored 91 % in Hindi. potion keeps Hindi intact and ranks it higher (MRR 0.83).
- mrl's model card says it was trained for similarity rather than search. On this set it searched well anyway.
- The set is small: one question is about 8 points in a language. The gap between the two tables in Hinglish is a single question.
- Plain RRF with word vectors pulls good table results down. Word matching should be a light helper, not an equal vote.

## Decision (14 Dec 2026)

Pinned: **mrl 256 int8**.
- Written by `export.py` to `%LOCALAPPDATA%\ERA-models\era-mrl256-v1.emb`: 28,506,336 bytes, sha256 33cd0424f2feac02e55c3500d08dfcc7b2bca50b27e6e9aab362b193fe29194f.
- In `models.lock.json` as `embed-mrl256`; `install.ps1` pushes it.
- `EmbeddingTableTest` checks the Kotlin tokeniser and vectors against `trees/src/test/resources/embed-goldens.json`, made by the reference tokeniser.
