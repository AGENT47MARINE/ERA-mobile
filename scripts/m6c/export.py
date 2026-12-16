"""M6C: writes the phone's embedding table (SYSTEM-DESIGN §3.7, "Static embeddings") and the parity goldens.

Usage:  python -I export.py <mrl dir> <out .emb file> <goldens.json>
<mrl dir> is the downloaded sentence-transformers/static-similarity-mrl-multilingual-v1 (revision b68f4122).
Keeps the first 256 numbers per word piece (the table was trained for this cut) and stores them as int8 with one
float scale per piece. Layout, little-endian:
  "ERAE", int32 version=1, int32 pieces, int32 dims, int32 unk id, int32 max chars per word
  pieces x (uint16 byte length, UTF-8 bytes), zero padding to a multiple of 4
  pieces x float32 scale
  pieces x dims int8
The goldens hold texts with this tokeniser's ids and the vector the int8 table gives, for EmbeddingTableTest.
"""
import json, struct, sys
from pathlib import Path

import numpy as np
from safetensors.numpy import load_file
from tokenizers import Tokenizer

sys.stdout.reconfigure(encoding="utf-8")
src, out, gold = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
DIMS = 256

tok = Tokenizer.from_file(str(src / "0_StaticEmbedding/tokenizer.json"))
emb = load_file(str(src / "0_StaticEmbedding/model.safetensors"))["embedding.weight"].astype(np.float32)[:, :DIMS]
vocab = tok.get_vocab()
n = emb.shape[0]
assert len(vocab) == n, (len(vocab), n)
pieces = [None] * n
for p, i in vocab.items(): pieces[i] = p
assert all(p is not None for p in pieces)

scale = np.abs(emb).max(axis=1) / 127.0
scale[scale == 0] = 1.0
q = np.clip(np.round(emb / scale[:, None]), -127, 127).astype(np.int8)

out.parent.mkdir(parents=True, exist_ok=True)
with open(out, "wb") as f:
    f.write(b"ERAE")
    f.write(struct.pack("<5i", 1, n, DIMS, vocab["[UNK]"], 100))
    for p in pieces:
        b = p.encode("utf-8")
        f.write(struct.pack("<H", len(b)))
        f.write(b)
    f.write(b"\0" * (-f.tell() % 4))
    f.write(scale.astype("<f4").tobytes())
    f.write(q.tobytes())
print(f"wrote {out} ({out.stat().st_size:,} bytes, {n:,} pieces x {DIMS})")

deq = q.astype(np.float32) * scale[:, None]
texts = [
    "Palolem beach huts are cheap in March",
    "cheap beach stays",
    "पालोलेम बीच के पास 1500 रुपये में कमरे मिलते हैं।",
    "सस्ते बीच वाले कमरे",
    "Ghar ka loan jaldi kaise chukaye",
    "Café crème, naïve résumé — ÉLAN!",
    "e-mail: hello@example.com (₹2,000/night) #goa",
    "  tabs\tand\nnewlines  ",
    "日本語のテキスト mixed with English",
    "supercalifragilisticexpialidocious",
    "🙂 emoji only 🙂",
    "",
]
rows = []
for t in texts:
    ids = tok.encode(t, add_special_tokens=False).ids
    v = deq[ids].mean(axis=0) if ids else np.zeros(DIMS, dtype=np.float32)
    nv = float(np.linalg.norm(v))
    v = v / nv if nv else v
    rows.append({"text": t, "ids": ids, "vec": [round(float(x), 6) for x in v]})
gold.parent.mkdir(parents=True, exist_ok=True)
gold.write_text(json.dumps({"table": out.name, "dims": DIMS, "cases": rows}, ensure_ascii=False, indent=1), encoding="utf-8")
print(f"wrote {gold} ({len(rows)} cases)")
