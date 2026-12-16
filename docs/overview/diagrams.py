"""Diagrams for the ERA Android overview document."""
import sys
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import FancyBboxPatch, FancyArrowPatch

OUT = sys.argv[1]
NAVY, BLUE, TEAL, GREY = "#1F3864", "#2E75B6", "#1B7F79", "#595959"
F_BLUE, F_TEAL, F_GREY, F_AMBER = "#DEEAF6", "#DDF0EE", "#F2F2F2", "#FFF2CC"
plt.rcParams["font.family"] = ["Arial", "DejaVu Sans"]


def box(ax, x, y, w, h, title, lines=(), fill=F_BLUE, edge=BLUE, tsize=10.5, lsize=8.6, bold=True, step=0.028):
    ax.add_patch(FancyBboxPatch((x, y), w, h, boxstyle="round,pad=0.012,rounding_size=0.018",
                                fc=fill, ec=edge, lw=1.4))
    ax.text(x + w / 2, y + h - 0.035, title, ha="center", va="top", fontsize=tsize,
            fontweight="bold" if bold else "normal", color=NAVY)
    for i, ln in enumerate(lines):
        ax.text(x + w / 2, y + h - 0.075 - i * step, ln, ha="center", va="top", fontsize=lsize, color="#222222")


def arrow(ax, p, q, label=None, color=GREY, style="-|>", ls="-", lpos=0.5, loff=(0, 0.018)):
    ax.add_patch(FancyArrowPatch(p, q, arrowstyle=style, mutation_scale=13, color=color, lw=1.4, linestyle=ls))
    if label:
        mx, my = p[0] + (q[0] - p[0]) * lpos + loff[0], p[1] + (q[1] - p[1]) * lpos + loff[1]
        ax.text(mx, my, label, ha="center", va="bottom", fontsize=7.8, color=color, style="italic")


def architecture():
    fig, ax = plt.subplots(figsize=(12.8, 8.2), dpi=200)
    ax.set_xlim(0, 1.36); ax.set_ylim(0, 0.865); ax.axis("off")
    L, P = 8.2, 0.012     # line size; FancyBboxPatch pad (boxes grow by this on every side)

    # Outside world, left: what comes in
    box(ax, 0.01, 0.62, 0.2, 0.19, "On your phone", ["Instagram · Chrome", "Share sheet", "Music / media apps",
                                                   "Notifications"], fill=F_GREY, edge=GREY, lsize=L)
    box(ax, 0.01, 0.4, 0.2, 0.16, "Your documents", ["Camera scan", "Share a PDF or photo", "Pick a file"],
        fill=F_GREY, edge=GREY, lsize=L)
    box(ax, 0.01, 0.245, 0.2, 0.12, "Your data exports", ["Instagram download", "Google Takeout"],
        fill=F_GREY, edge=GREY, lsize=L)
    box(ax, 0.01, 0.06, 0.2, 0.15, "Public news feeds", ["ET · Mint · The Hindu…", "same list for everyone,", "fixed allow-list"],
        fill=F_GREY, edge=GREY, lsize=L)
    # Outside world, right: where tasks finish
    box(ax, 1.13, 0.33, 0.215, 0.22, "Apps you finish in", ["Your UPI app:", "you enter the PIN", "Calendar · alarms",
                                                           "Message drafts:", "you send them"], fill=F_GREY, edge=GREY, lsize=L)

    # Main process frame
    ax.add_patch(FancyBboxPatch((0.245, 0.2), 0.79, 0.655, boxstyle="round,pad=0.005,rounding_size=0.02",
                                fc="white", ec=NAVY, lw=1.8, ls="--"))
    ax.text(0.265, 0.848, "Main process  (app.era.android)", fontsize=10, fontweight="bold", color=NAVY, va="top")

    w1, g = 0.217, 0.02
    x1 = [0.267 + i * (w1 + 2 * P + g) for i in range(3)]
    box(ax, x1[0], 0.62, w1, 0.19, "OBSERVE (from M4)", ["Accessibility reader + adapters", "settle → dwell → OCR → rules",
                                                         "Notifications · media · usage", "Share receiver · imports"], lsize=L)
    box(ax, x1[1], 0.62, w1, 0.19, "NIGHTLY WORK", ["WorkManager, 9-min slices", "charging + idle + cool",
                                                    "vault reading · tree readings", "labels · vectors · feed"],
        fill=F_TEAL, edge=TEAL, lsize=L)
    box(ax, x1[2], 0.62, w1, 0.19, "PRESENT", ["For You · Ask", "Wallet · Trees · Tasks", "You · consent centre",
                                               "Home-screen widgets"], fill=F_TEAL, edge=TEAL, lsize=L)

    w2 = 0.152
    x2 = [0.267 + i * (w2 + 2 * P + g) for i in range(4)]
    box(ax, x2[0], 0.34, w2, 0.21, "CONTEXT WALLET", ["Profile", "Context lines", "+ keywords", "Sealed vault", "(own key)"],
        fill=F_AMBER, edge="#BF9000", lsize=L, tsize=9.5)
    box(ax, x2[1], 0.34, w2, 0.21, "BRAIN", ["Interests", "Taste map", "Ranker · Ask", "Context packs"],
        fill=F_TEAL, edge=TEAL, lsize=L, tsize=9.5)
    box(ax, x2[2], 0.34, w2, 0.21, "CONTEXT TREES", ["Evidence joins", "Branches · links", "Checked readings",
                                                     "Playbooks"], fill=F_TEAL, edge=TEAL, lsize=L, tsize=9.5)
    box(ax, x2[3], 0.34, w2, 0.21, "ACTION TASKS", ["Recipes · runner", "Approvals", "(fingerprint)", "In-app browser",
                                                   "UPI handoff"], fill=F_TEAL, edge=TEAL, lsize=L, tsize=9.5)

    sx, sw = 0.267, x2[3] + w2 - 0.267
    ax.add_patch(FancyBboxPatch((sx, 0.228), sw, 0.075, boxstyle="round,pad=0.008,rounding_size=0.015",
                                fc=F_BLUE, ec=BLUE, lw=1.4))
    cx = sx + sw / 2
    ax.text(cx, 0.292, "STORE (encrypted)", ha="center", va="top", fontsize=10, fontweight="bold", color=NAVY)
    ax.text(cx, 0.262, "SQLCipher + FTS5 search · int8 vectors · FrameVault · database key and vault key pair in Android Keystore",
            ha="center", va="top", fontsize=L, color="#222222")

    # ML process
    ax.add_patch(FancyBboxPatch((0.245, 0.015), 0.79, 0.145, boxstyle="round,pad=0.005,rounding_size=0.02",
                                fc="#F7F3FB", ec="#7030A0", lw=1.8, ls="--"))
    ax.text(0.265, 0.152, "ML process  (app.era.android:ml)  — stateless, no database, no network",
            fontsize=10, fontweight="bold", color="#7030A0", va="top")
    ax.text(cx, 0.075, "llama.cpp: text model · vision model · 4B vault reader (overnight)     ·     LiteRT-LM: embeddings\n"
                       "one generative model loaded at a time · sees vault values only as placeholders such as ⟦PAN_1⟧",
            ha="center", va="center", fontsize=8.8, color="#222222")

    # arrows in (the outside boxes say what each one carries)
    arrow(ax, (0.222, 0.715), (0.255, 0.715))
    arrow(ax, (0.222, 0.48), (0.255, 0.48))
    arrow(ax, (0.222, 0.27), (0.259, 0.27))
    arrow(ax, (0.222, 0.15), (0.275, 0.22), color=TEAL, ls="--")
    # inside
    arrow(ax, (x1[0] + 0.16, 0.608), (x2[1] + 0.04, 0.562), "events", lpos=0.5, loff=(-0.035, -0.012))
    arrow(ax, (x1[1] + 0.12, 0.608), (x2[2] + 0.06, 0.562))
    xt = x2[3] + w2 / 2
    arrow(ax, (xt, 0.562), (xt, 0.608), style="<|-|>")
    for xb in x2:
        arrow(ax, (xb + w2 / 2, 0.328), (xb + w2 / 2, 0.311), style="<|-|>")
    for a_, b_ in ((0, 1), (2, 3)):
        arrow(ax, (x2[a_] + w2 + P, 0.445), (x2[b_] - P, 0.445))
    # out
    arrow(ax, (x2[3] + w2 + P, 0.445), (1.13 - P, 0.445), "intents", lpos=0.62, loff=(0, 0.012))
    arrow(ax, (cx, 0.22), (cx, 0.16), "AIDL calls", color="#7030A0", style="<|-|>", loff=(0.045, -0.012))

    fig.savefig(f"{OUT}/architecture.png", bbox_inches="tight", facecolor="white")
    plt.close(fig)


def wallet():
    fig, ax = plt.subplots(figsize=(11, 5.6), dpi=200)
    ax.set_xlim(0, 1.1); ax.set_ylim(0, 0.57); ax.axis("off")
    ax.add_patch(FancyBboxPatch((0.01, 0.01), 0.645, 0.54, boxstyle="round,pad=0.005,rounding_size=0.02",
                                fc="white", ec=NAVY, lw=1.8, ls="--"))
    ax.text(0.03, 0.54, "CONTEXT WALLET  (encrypted, on the phone)", fontsize=10.5, fontweight="bold", color=NAVY, va="top")
    box(ax, 0.03, 0.4, 0.6, 0.09, "Layer 1 · Profile", ["35 interest scores · time-of-day profile · about 1 KB"],
        fill=F_TEAL, edge=TEAL, lsize=8.8)
    box(ax, 0.03, 0.215, 0.6, 0.15, "Layer 2 · Compressed context", [
        "about me · goals · routines · people, brands, places", "keywords · active trees · commitments",
        "about 2–3k tokens · every line points to its evidence"],
        fill=F_BLUE, edge=BLUE, lsize=8.8, step=0.03)
    box(ax, 0.03, 0.03, 0.6, 0.15, "Layer 3 · Sealed vault (its own key)", [
        "PAN · Aadhaar · policy and account numbers", "addresses · dates of birth · UPI handles",
        "opened only after your fingerprint or face check"],
        fill=F_AMBER, edge="#BF9000", lsize=8.8, step=0.03)

    box(ax, 0.75, 0.25, 0.34, 0.26, "What models, trees and tasks see", [
        "PAN card  ⟦PAN_1⟧", "shown to you as ••••••234F", "holder: you · type: PAN",
        "Car insurance  ⟦POLICY_2⟧", "renews by 13 Dec"], fill=F_GREY, edge=GREY, lsize=8.8, step=0.034)
    arrow(ax, (0.645, 0.1), (0.76, 0.235), color="#BF9000")
    ax.text(0.92, 0.13, "Placeholders only. Code puts the real value\nin at the last step, after a fingerprint check.",
            ha="center", va="center", fontsize=8.8, color="#222222", style="italic")
    fig.savefig(f"{OUT}/wallet.png", bbox_inches="tight", facecolor="white")
    plt.close(fig)


def payment():
    fig, ax = plt.subplots(figsize=(11.5, 3.3), dpi=200)
    ax.set_xlim(0, 1.17); ax.set_ylim(0.02, 0.33); ax.axis("off")
    steps = [
        ("1. Bill in Wallet", ["Electricity bill", "₹2,340 · due 15 Dec", "payee from the bill"], F_AMBER, "#BF9000"),
        ("2. Safety check", ["new payee?", "unusual amount?", "payee matches bill?", "urgency words?"], F_BLUE, BLUE),
        ("3. Your approval", ["payee · amount · note", "shown in plain lines", "+ fingerprint"], F_TEAL, TEAL),
        ("4. Your UPI app", ["fields already filled", "YOU enter your PIN", "(ERA can't see it)"], F_GREY, GREY),
        ("5. Result logged", ["success → bill paid", "cancelled → nothing", "changes · in task log"], F_TEAL, TEAL),
    ]
    w, gap = 0.185, 0.05
    for i, (ttl, ls_, f, e) in enumerate(steps):
        x = 0.025 + i * (w + gap)
        box(ax, x, 0.08, w, 0.23, ttl, ls_, fill=f, edge=e, lsize=8.5, tsize=10, step=0.037)
        if i < 4:
            arrow(ax, (x + w + 0.013, 0.195), (x + w + gap - 0.013, 0.195))
    ax.text(0.585, 0.04, "ERA never sees, stores or types a UPI PIN, card CVV or OTP", ha="center", va="center",
            fontsize=9, color="#C00000", fontweight="bold")
    fig.savefig(f"{OUT}/payment.png", bbox_inches="tight", facecolor="white")
    plt.close(fig)


def daycycle():
    fig, ax = plt.subplots(figsize=(11, 3.9), dpi=200)
    ax.set_xlim(0, 1.1); ax.set_ylim(-0.02, 0.35); ax.axis("off")
    stages = [
        ("1. DAYTIME: WATCH", ["You scroll Instagram and Chrome;", "ERA notes what you look at,", "how long, what you search",
                               "Cheap rules only · ≤ 3 % battery"], F_BLUE, BLUE),
        ("2. NIGHT: LEARN", ["Phone charging, screen off, cool", "AI models label topics, read", "new documents, write tree readings",
                             "~1 hour of work, resumable"], F_AMBER, "#BF9000"),
        ("3. MORNING: SERVE", ["For You feed with reasons", "Wallet: what's due next", "Tasks ready for your approval",
                               "Everything stays on the phone"], F_TEAL, TEAL),
        ("4. FEEDBACK", ["Keep · Not for me · More like this", "Sliders and mutes on You", "Pause any source anytime",
                         "Tomorrow's profile improves"], F_GREY, GREY),
    ]
    w, gap = 0.235, 0.044
    for i, (t, ls_, f, e) in enumerate(stages):
        x = 0.01 + i * (w + gap)
        box(ax, x, 0.08, w, 0.25, t, ls_, fill=f, edge=e, lsize=8.3, tsize=10, step=0.036)
        if i < 3:
            arrow(ax, (x + w + 0.004, 0.2), (x + w + gap - 0.004, 0.2))
    ax.annotate("", xy=(0.128, 0.075), xytext=(0.95, 0.075),
                arrowprops=dict(arrowstyle="-|>", color=GREY, lw=1.2, connectionstyle="arc3,rad=-0.1", ls="--"))
    ax.text(0.54, -0.012, "the loop repeats every day", ha="center", va="bottom", fontsize=8, color=GREY, style="italic")
    fig.savefig(f"{OUT}/daycycle.png", bbox_inches="tight", facecolor="white")
    plt.close(fig)


architecture()
wallet()
payment()
daycycle()
print("ok")
