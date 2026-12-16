"""M0c: the tests added by the scope update (PLAN.md R6, §7 "M0 pass thresholds"), run against llama-server on the
phone (reached over USB through `adb forward`, port 8090), using the DESKTOP's own code so the prompts, checks and
grading are exactly the ones measured on the laptop.

  vault filler  python m0c.py wallet     --model qwen3.5-4b --out <dir> [--limit 32]
  tree, step 1  python m0c.py tree-embed --out <dir> --corpus eval/tree/corpus.json      (embedding model loaded)
  tree, step 2  python m0c.py tree-read  --model lfm2.5-1.2b --out <dir> --vectors <dir>/vectors.json \
                                         --corpus eval/tree/corpus.json                  (text model loaded)

Normally called by phone-bench.ps1 -Stage wallet / -Stage tree. Everything here is made up: the desktop's 64 synthetic
wallet documents (invented names, numbers and dates) and the invented tree in eval/tree/corpus.json. No real document
or save is read. Needs the desktop repo (ERA-MISC, or $env:ERA_DESKTOP) and its Python packages (httpx, numpy).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import statistics
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

SERVER = "http://127.0.0.1:8090"
HERE = Path(__file__).resolve().parent
DESKTOP = Path(os.environ.get("ERA_DESKTOP") or HERE.parents[2] / "ERA-MISC")

# PLAN.md §7, M0 pass thresholds added on 10 Dec 2026
WALLET_PRECISION = 0.90      # held-out field precision
WALLET_S_PER_DOC = 90.0      # seconds per document, while charging
TREE_READ_S = 600.0          # one 14-dot tree, while charging


def desktop():
    brain = DESKTOP / "brain"
    if not (brain / "actionai" / "engine" / "wallet_eval.py").exists():
        raise SystemExit(f"Desktop repo not found at {DESKTOP}. Set $env:ERA_DESKTOP to the ERA-MISC folder.")
    if str(brain) not in sys.path:
        sys.path.insert(0, str(brain))


def phone_models(timeout: float = 1800):
    """The desktop's LocalModels pointed at the phone. llama-server serves one model and ignores the model name, so
    the desktop's CONDUCTOR and FAST calls both reach whatever is loaded. No reranker: the phone v1 has none
    (PLAN.md §7), so tree citations use the desktop's no-reranker rule."""
    desktop()
    from actionai.llm import LocalModels

    class Phone:
        def __init__(self) -> None:
            self.lm = LocalModels(SERVER, timeout=timeout)
            self.http = self.lm.http          # wallet fill() uses the raw endpoint for logprobs
            self.calls: list[dict] = []

        def chat(self, model, messages, **kw):
            text, call = self.lm.chat(model, messages, **kw)
            self.calls.append({"ms": round(call.ms), "prompt": call.prompt_tokens, "gen": call.completion_tokens,
                               "tps": round(call.tok_s or 0, 1)})
            return text, call

        def json(self, model, messages, schema, **kw):
            text, call = self.chat(model, messages, schema=schema, **kw)
            return json.loads(text), call
    return Phone()


def median(xs):
    xs = [x for x in xs if x is not None]
    return statistics.median(xs) if xs else None


# ---------------------------------------------------------------------------------------------- wallet
def pick(docs: list[dict], limit: int | None) -> list[dict]:
    """A smaller run keeps the mix: about four in five wallet documents (both languages), one in five look-alikes."""
    if not limit or limit >= len(docs):
        return docs
    imp = [d for d in docs if d["important"]]
    other = [d for d in docs if not d["important"]]
    n_other = max(2, round(limit / 5))
    return imp[: limit - n_other] + other[:n_other]


def cmd_wallet(a):
    desktop()
    from actionai.engine.cards import fill
    from actionai.engine.wallet_eval import score_readings, synthetic_documents

    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    docs = pick(synthetic_documents(), a.limit)
    log = out / "wallet-readings.jsonl"           # synthetic documents only; kept so a stopped run resumes
    done: dict[int, dict] = {}
    if log.exists():
        for line in log.read_text(encoding="utf-8").splitlines():
            if line.strip():
                r = json.loads(line)
                done[r["doc"]["id"]] = r
    models = phone_models()
    print(f"Wallet filler on the phone: {len(docs)} synthetic documents ({len(done)} already read)")
    for d in docs:
        if d["id"] in done:
            continue
        t0 = time.time()
        try:
            o = fill(models, a.model, f"document {d['id']}.pdf", d["text"])
            err = None
        except Exception as e:  # noqa: BLE001 - graded as no card, like the desktop evaluation
            o, err = {"important": False, "type": "other", "fields": {}, "conf": {}}, type(e).__name__
        s = round(time.time() - t0, 1)
        r = {"doc": d, "out": o, "s": s, "error": err}
        done[d["id"]] = r
        with log.open("a", encoding="utf-8") as f:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
        print(f"  doc {d['id']:2d} {d['lang']} {str(d['type']):18s} {s:6.1f} s  -> "
              f"{o.get('type') if o.get('important') else 'not important'}{'  ERROR ' + err if err else ''}", flush=True)

    rows = [done[d["id"]] for d in docs]
    secs = [r["s"] for r in rows]
    rep = score_readings([(r["doc"], r["out"]) for r in rows], statistics.mean(secs))
    (out / "wallet-eval.json").write_text(json.dumps(rep, indent=1, ensure_ascii=False), encoding="utf-8")
    h = rep["held_out"]
    summary = {
        "model": a.model, "kind": "wallet", "documents": len(rows),
        "important": sum(r["doc"]["important"] for r in rows), "errors": sum(bool(r["error"]) for r in rows),
        "s_per_doc_median": median(secs), "s_per_doc_max": max(secs),
        "field_precision": h["field_precision"]["rate"], "field_precision_ci95": h["field_precision"]["ci95"],
        "field_recall": h["field_recall"]["rate"], "card_recall": h["card_recall"]["rate"],
        "false_cards": h["false_cards"]["k"], "lookalikes": h["false_cards"]["n"],
        "cards_to_check": h["cards_to_check"], "raw_precision": rep["raw"]["precision"], "auroc": rep["raw"]["auroc"],
        "by_language": {k: v["field_precision"]["rate"] for k, v in rep["by_language"].items()},
    }
    (out / "summary.json").write_text(json.dumps(summary, indent=2))
    print(json.dumps(summary, indent=2))


# ---------------------------------------------------------------------------------------------- tree
def doc_text(title: str, text: str) -> str:
    """EmbeddingGemma's document prompt, as the desktop's Embedder.documents() writes it."""
    return f"title: {title or 'none'} | text: {text}"


def key(title: str, text: str) -> str:
    return hashlib.sha1(f"{title}\x1f{text}".encode()).hexdigest()


def load_corpus(path: Path) -> dict:
    c = json.loads(Path(path).read_text(encoding="utf-8"))
    items = [dict(it, thread=k + 1) for k, th in enumerate(c["threads"]) for it in th["items"]]
    items.append(dict(c["bridge"], thread=0))
    c["dots"] = items
    c["reference"] = items + c["distractors"] + c["library"]
    return c


def needed(c: dict) -> list[tuple[str, str]]:
    """Every (title, text) the tree engine will ask to embed: the dots and the reference set, the note, and the aim
    with the twelve playbook aims (the playbook is chosen by meaning)."""
    desktop()
    from actionai.context import tree as T
    pairs = [(it["title"], it["text"]) for it in c["reference"]]
    pairs.append(("note", c["note"]))
    pairs += [("aim", c["aim"])] + [("aim", p["aim"]) for p in T.playbooks()]
    return list(dict.fromkeys(pairs))


def cmd_tree_embed(a):
    c = load_corpus(a.corpus)
    pairs = needed(c)
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    vecs, ms = {}, []
    for title, text in pairs:
        body = json.dumps({"input": [doc_text(title, text)]}).encode()
        req = urllib.request.Request(SERVER + "/v1/embeddings", data=body, headers={"Content-Type": "application/json"})
        t0 = time.perf_counter()
        with urllib.request.urlopen(req, timeout=300) as r:
            v = json.loads(r.read())["data"][0]["embedding"]
        ms.append((time.perf_counter() - t0) * 1000)
        vecs[key(title, text)] = [round(x, 6) for x in v[:256]]
    (out / "vectors.json").write_text(json.dumps(vecs))
    print(json.dumps({"embedded": len(vecs), "ms_per_text_median": round(median(ms), 1)}))


def cmd_tree_read(a):
    desktop()
    import numpy as np
    from actionai.context import tree as T
    from actionai.engine.catalog import Catalog
    from actionai.llm import CONDUCTOR, FAST

    c = load_corpus(a.corpus)
    V = json.loads(Path(a.vectors).read_text())

    def vec(title: str, text: str) -> np.ndarray:
        k = key(title, text)
        if k not in V:
            raise SystemExit(f"No vector for {title!r}: run tree-embed again with the same corpus")
        v = np.asarray(V[k], np.float64)
        return v / (np.linalg.norm(v) or 1.0)

    def embed(titles: list[str], texts: list[str]) -> np.ndarray:
        return np.stack([vec(t, x) for t, x in zip(titles, texts)])

    library = np.stack([vec(it["title"], it["text"]) for it in c["reference"]])
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    models = phone_models()
    with tempfile.TemporaryDirectory(prefix="era-m0c-tree-") as tmp:
        data = Path(tmp)
        cat = Catalog(data / "catalog.db")
        trees = T.Trees(cat, data, None, embed, reference=lambda: library)
        t = trees.create("M0c test tree (made-up)", c["aim"])
        now = time.time()
        for order, it in enumerate(c["dots"]):
            trees.add_story(t["id"], {"title": it["title"], "summary": it["text"], "gist": "",
                                      "link": f"https://example.org/m0c/{order}", "platform": it["platform"],
                                      "vec": vec(it["title"], it["text"]), "ts": now - (40 - 3 * order) * 86400})
        with cat.lock:     # blank the gists so the phone's model writes them, as it would for real saves
            cat.db.execute("UPDATE tree_dots SET gist = '' WHERE tree = ?", (t["id"],))
        trees.add_note(t["id"], c["note"])
        steps: list[tuple[float, str]] = []
        t0 = time.time()
        rd = trees.read(t["id"], models, None, memory=[],
                        progress=lambda s: (steps.append((round(time.time() - t0, 1), s)), print(f"  {steps[-1][0]:7.1f} s  {s}", flush=True)))
        secs = time.time() - t0
        v = trees.view(t["id"], thumbs=False) or {}
        cat.close()
    rd = rd or {}
    kept = {k: len(rd.get(k) or []) for k in ("pattern", "trend", "direction", "open")}
    cited = [len(x.get("dots") or []) for k in ("pattern", "trend", "direction") for x in rd.get(k) or []]
    branches = [th for th in v.get("threads") or [] if len(th.get("dots") or []) >= 2]
    summary = {
        "model": a.model, "kind": "tree", "dots": len(v.get("dots") or []), "seconds": round(secs, 1),
        # The desktop names its two tries after its models (CONDUCTOR first, FAST second); here both are the phone's model
        "written_by": {CONDUCTOR: "first try", FAST: "second try",
                       "counts": "plain reading (no model answer survived)"}.get(rd.get("by"), rd.get("by")),
        "kept": kept, "set_aside": len(rd.get("set_aside") or []),
        "dropped_why": rd.get("dropped_why") or {}, "sentences": len(cited), "sentences_with_dots": sum(1 for n in cited if n),
        "branches": len(branches), "branches_named": sum(1 for th in branches if th.get("name")),
        "links": len(v.get("links") or []), "model_calls": len(models.calls),
        "gen_tps_median": median([x["tps"] for x in models.calls]),
        "steps": steps,
    }
    (out / "tree-reading.json").write_text(json.dumps(rd, indent=1, ensure_ascii=False), encoding="utf-8")   # made-up tree
    (out / "summary.json").write_text(json.dumps(summary, indent=2))
    print(json.dumps({k: v for k, v in summary.items() if k != "steps"}, indent=2))


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    w = sub.add_parser("wallet"); w.add_argument("--model", required=True); w.add_argument("--out", required=True)
    w.add_argument("--limit", type=int, default=None)
    e = sub.add_parser("tree-embed"); e.add_argument("--out", required=True); e.add_argument("--corpus", required=True)
    r = sub.add_parser("tree-read"); r.add_argument("--model", required=True); r.add_argument("--out", required=True)
    r.add_argument("--vectors", required=True); r.add_argument("--corpus", required=True)
    a = ap.parse_args()
    {"wallet": cmd_wallet, "tree-embed": cmd_tree_embed, "tree-read": cmd_tree_read}[a.cmd](a)


if __name__ == "__main__":
    main()
