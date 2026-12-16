# M0 evaluation data: your own, kept off git

M0 judges the models on **your** real content, because Hindi and Hinglish quality is the thing no published benchmark tells us. Everything in this folder except these READMEs and the `*.example.tsv` files is git-ignored.

| File / folder | What to put there | How many |
|---|---|---|
| `captions.tsv` | `id<TAB>caption`. Real Instagram captions you copy by hand: a mix of English, Hindi (Devanagari) and Hinglish | 20 |
| `frames/` | Screenshots of Reels (JPEG or PNG), ideally some with Hindi text on screen | 30 |
| `items.tsv` | `id<TAB>text`. Things you'd want to find again: captions, page titles, notes, mixed languages | 30 |
| `queries.tsv` | `query<TAB>expected_item_id<TAB>lang` (`en`, `hi` or `hinglish`). How you'd actually ask for each item, e.g. `goa wala cafe reel` | 30 |
| `ocr/` | Screenshots of Instagram and Chrome screens, with a matching `<name>.txt` that has 3 key phrases from that screen, one per line | 30 |

Start from the examples:

```powershell
Copy-Item captions.example.tsv captions.tsv
```
```powershell
Copy-Item items.example.tsv items.tsv
```
```powershell
Copy-Item queries.example.tsv queries.tsv
```

After a run, open `m0-results\<phone>\<model>\labels.csv` (text) or `tags.csv` (vision) and fill the `correct (y/n)` column. `eval.py report` turns those into the accuracy numbers in PLAN.md §7.
