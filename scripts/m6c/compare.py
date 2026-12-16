"""M6C: compare static embedding tables on the synthetic library (PLAN R9.4, SYSTEM-DESIGN assumption 12).

Usage:  python -I compare.py <library.json> <models dir>
<models dir> holds potion/ (minishlab/potion-multilingual-128M) and mrl/ (sentence-transformers/
static-similarity-mrl-multilingual-v1), as downloaded. Prints hit@5 and MRR per language for each variant,
including the int8 and vocabulary-trimmed forms that would ship on the phone. Laptop only; never ships.
"""
import json, math, re, sys, unicodedata
from pathlib import Path

import numpy as np
from safetensors.numpy import load_file
from tokenizers import Tokenizer

sys.stdout.reconfigure(encoding="utf-8")

lib = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
models = Path(sys.argv[2])
keys = list(lib["items"])
docs = [t + ". " + b for t, b in lib["items"].values()]


# ---- baseline: the app's word vectors today (Latin words only, idf fitted on the library) ----
WORD = re.compile(r"[A-Za-z][A-Za-z0-9+#&'-]*")
STOP = set("a an the and or of in on at to for with by from is are be it its this that your you my me i how what where "
           "when ki ka ke se mein hai".split())

def words(t):
    out = []
    for w in WORD.findall(t.lower()):
        if w in STOP or len(w) < 2: continue
        out.append(w[:-1] if w.endswith("s") and len(w) > 3 else w)
    return out

df = {}
for d in docs:
    for w in set(words(d)): df[w] = df.get(w, 0) + 1
N = len(docs)

def tfidf(t):
    v = {}
    for w in words(t): v[w] = v.get(w, 0) + 1
    v = {w: (1 + math.log(c)) * (math.log((N + 1) / (df.get(w, 0) + 1)) + 1) for w, c in v.items()}
    n = math.sqrt(sum(x * x for x in v.values())) or 1
    return {w: x / n for w, x in v.items()}

def baseline_rank(q):
    qv = tfidf(q)
    s = [sum(qv.get(w, 0) * x for w, x in tfidf(d).items()) for d in docs]
    return list(np.argsort(-np.array(s), kind="stable"))


# ---- static tables ----
class Table:
    def __init__(self, name, tok, emb, dims=None, int8=False, keep=None):
        self.name, self.tok = name, tok
        e = emb[:, :dims] if dims else emb
        self.keep = keep
        if int8:   # per-row symmetric int8, as the phone file would store it
            scale = np.abs(e).max(axis=1, keepdims=True) / 127.0
            scale[scale == 0] = 1
            e = np.round(e / scale).astype(np.int8).astype(np.float32) * scale
        self.e = e

    def embed(self, t):
        ids = self.tok.encode(t, add_special_tokens=False).ids
        if self.keep is not None: ids = [i for i in ids if self.keep[i]]
        if not ids: return np.zeros(self.e.shape[1], dtype=np.float32)
        v = self.e[ids].mean(axis=0)
        return v / (np.linalg.norm(v) or 1)

    def rank(self, q, D):
        return list(np.argsort(-(D @ self.embed(q)), kind="stable"))


def latin_devanagari(tok):
    """True for word pieces made only of Latin, Devanagari, digits, punctuation and the piece markers."""
    keep = np.zeros(tok.get_vocab_size(), dtype=bool)
    for piece, i in tok.get_vocab().items():
        ok = True
        for ch in piece.replace("▁", "").replace("##", ""):
            o = ord(ch)
            if o < 0x250 or 0x900 <= o <= 0x97F or 0x1E00 <= o <= 0x1EFF or unicodedata.category(ch)[0] in "PNZ":
                continue
            ok = False
            break
        keep[i] = ok
    return keep


tables = []
p_tok = Tokenizer.from_file(str(models / "potion/tokenizer.json"))
p_st = load_file(str(models / "potion/model.safetensors"))
print("potion tensors:", {k: v.shape for k, v in p_st.items()})
p_emb = p_st["embeddings"].astype(np.float32)
if "weights" in p_st:   # newer Model2Vec files carry a per-token weight
    p_emb = p_emb * p_st["weights"].astype(np.float32)[:, None]
p_keep = latin_devanagari(p_tok)
tables += [Table("potion 256 fp32", p_tok, p_emb),
           Table("potion 256 int8", p_tok, p_emb, int8=True),
           Table("potion 256 int8 trimmed", p_tok, p_emb, int8=True, keep=p_keep)]
# fewer dimensions for potion (it was not trained for truncation, so project onto its top principal axes)
_k = p_emb[p_keep]
_mu = _k.mean(axis=0)
_, _, _vt = np.linalg.svd((_k[::8] - _mu), full_matrices=False)
p_pca = (p_emb - _mu) @ _vt[:128].T
tables += [Table("potion 128 pca int8 trimmed", p_tok, p_pca.astype(np.float32), int8=True, keep=p_keep)]

m_tok = Tokenizer.from_file(str(models / "mrl/0_StaticEmbedding/tokenizer.json"))
m_st = load_file(str(models / "mrl/0_StaticEmbedding/model.safetensors"))
print("mrl tensors:", {k: v.shape for k, v in m_st.items()})
m_emb = next(iter(m_st.values())).astype(np.float32)
tables += [Table("mrl 1024 fp32", m_tok, m_emb),
           Table("mrl 256 fp32", m_tok, m_emb, dims=256),
           Table("mrl 256 int8", m_tok, m_emb, dims=256, int8=True),
           Table("mrl 128 int8", m_tok, m_emb, dims=128, int8=True)]

print(f"\npotion vocab {p_emb.shape[0]:,}, kept by trim {int(p_keep.sum()):,} "
      f"-> {int(p_keep.sum()) * 256 / 1e6:.1f} MB int8 (+{int(p_keep.sum()) * 4 / 1e6:.1f} MB scales)")
print(f"mrl vocab {m_emb.shape[0]:,} -> {m_emb.shape[0] * 256 / 1e6:.1f} MB int8 at 256 dims\n")

for t in ["Palolem beach huts are cheap", "पालोलेम बीच के पास सस्ते कमरे", "sasta beach wala hotel"]:
    print("tokens", repr(t), "| potion:", p_tok.encode(t, add_special_tokens=False).tokens,
          "| mrl:", m_tok.encode(t, add_special_tokens=False).tokens)
print()


def score(rank_fn):
    out = {}
    for lang, qs in lib["queries"].items():
        hits, rr = 0, 0.0
        for q, rel in qs:
            r = [keys[i] for i in rank_fn(q)]
            pos = min(r.index(x) for x in rel)
            hits += pos < 5
            rr += 1 / (pos + 1)
        out[lang] = (hits / len(qs), rr / len(qs))
    return out


def rrf(*ranks, k=60, w=None):
    s = {}
    for n, r in enumerate(ranks):
        for p, i in enumerate(r): s[i] = s.get(i, 0) + (w[n] if w else 1) / (k + p + 1)
    return sorted(s, key=lambda i: -s[i])


rows = [("word vectors (today)", score(baseline_rank))]
for t in tables:
    D = np.stack([t.embed(d) for d in docs])
    rows.append((t.name, score(lambda q, t=t, D=D: t.rank(q, D))))
    rows.append((t.name + " + words (RRF)", score(lambda q, t=t, D=D: rrf(t.rank(q, D), baseline_rank(q)))))
    rows.append((t.name + " + words x0.3, k=10", score(lambda q, t=t, D=D: rrf(t.rank(q, D), baseline_rank(q), k=10, w=[1, 0.3]))))

print(f"{'variant':38} {'en hit@5':>9} {'hi hit@5':>9} {'hl hit@5':>9}   {'en MRR':>6} {'hi MRR':>6} {'hl MRR':>6}")
for name, s in rows:
    print(f"{name:38} " + " ".join(f"{s[l][0]:9.0%}" for l in ("en", "hi", "hl")) + "   "
          + " ".join(f"{s[l][1]:6.2f}" for l in ("en", "hi", "hl")))
