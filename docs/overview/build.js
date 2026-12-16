// Builds "ERA for Android: Product and System Design" as a .docx
// usage: .\build.ps1   (or: python diagrams.py images; node build.js images <out.docx>)
const fs = require("fs");
const path = require("path");
const {
  Document, Packer, Paragraph, TextRun, HeadingLevel, AlignmentType, Table, TableRow, TableCell,
  WidthType, ShadingType, BorderStyle, LevelFormat, ImageRun, PageBreak, Header, Footer, PageNumber,
  TableOfContents, VerticalAlignTable,
} = require("docx");

const [IMG, OUT] = process.argv.slice(2);
const NAVY = "1F3864", BLUE = "2E75B6", TEAL = "1B7F79", GREY = "595959";
const FONT = "Calibri";
const W = 9026; // A4 content width with 1" margins (DXA)

// ---------- inline formatting: **bold**, `code`, _italic_ ----------
function runs(text, base = {}) {
  const out = [];
  const re = /(\*\*[^*]+\*\*|`[^`]+`|_[^_]+_)/g;
  let last = 0, m;
  while ((m = re.exec(text))) {
    if (m.index > last) out.push(new TextRun({ text: text.slice(last, m.index), ...base }));
    const s = m[0];
    if (s.startsWith("**")) out.push(new TextRun({ text: s.slice(2, -2), bold: true, ...base }));
    else if (s.startsWith("`")) out.push(new TextRun({ text: s.slice(1, -1), font: "Consolas", size: 19, color: "7030A0", ...base }));
    else out.push(new TextRun({ text: s.slice(1, -1), italics: true, ...base }));
    last = m.index + s.length;
  }
  if (last < text.length) out.push(new TextRun({ text: text.slice(last), ...base }));
  return out;
}

const body = [];
const P = (text, opts = {}) => body.push(new Paragraph({ children: runs(text, opts.run || {}), spacing: { after: 120, line: 276 }, ...opts.para }));
const H1 = (t) => body.push(new Paragraph({ heading: HeadingLevel.HEADING_1, children: [new TextRun(t)], pageBreakBefore: true }));
const H2 = (t) => body.push(new Paragraph({ heading: HeadingLevel.HEADING_2, children: [new TextRun(t)] }));
const H3 = (t) => body.push(new Paragraph({ heading: HeadingLevel.HEADING_3, children: [new TextRun(t)] }));
const B = (text, level = 0) => body.push(new Paragraph({ numbering: { reference: "bullets", level }, children: runs(text), spacing: { after: 60, line: 264 } }));
let listInstance = 0;
const N = (items) => { listInstance++; items.forEach((t) => body.push(new Paragraph({ numbering: { reference: "steps", level: 0, instance: listInstance }, children: runs(t), spacing: { after: 60, line: 264 } }))); };

// Plain-words callout: shaded paragraphs with a coloured left bar
function callout(title, lines, color = BLUE, fill = "EAF1FB") {
  const border = { left: { style: BorderStyle.SINGLE, size: 24, color, space: 8 } };
  const shading = { type: ShadingType.CLEAR, color: "auto", fill };
  body.push(new Paragraph({ children: [new TextRun({ text: title, bold: true, color })], border, shading, keepNext: true, keepLines: true, indent: { left: 170, right: 170 }, spacing: { before: 120, after: 40 } }));
  lines.forEach((l, i) => body.push(new Paragraph({ children: runs(l), border, shading, keepLines: true, keepNext: i < lines.length - 1, indent: { left: 170, right: 170 }, spacing: { after: i === lines.length - 1 ? 160 : 40, line: 264 } })));
}
const plain = (lines) => callout("In plain words", lines, TEAL, "E8F4F3");
const tech = (lines) => callout("Under the hood", lines, BLUE, "EAF1FB");

// Tables
const cellBorder = { style: BorderStyle.SINGLE, size: 4, color: "BFBFBF" };
const borders = { top: cellBorder, bottom: cellBorder, left: cellBorder, right: cellBorder };
function table(headers, rows, widths) {
  const total = widths.reduce((a, b) => a + b, 0);
  widths = widths.map((w) => Math.round((w / total) * W));
  widths[widths.length - 1] += W - widths.reduce((a, b) => a + b, 0);
  const mkCell = (text, i, isHead, shade) => new TableCell({
    width: { size: widths[i], type: WidthType.DXA }, borders,
    shading: { type: ShadingType.CLEAR, color: "auto", fill: isHead ? NAVY : shade ? "F3F6FA" : "FFFFFF" },
    margins: { top: 70, bottom: 70, left: 110, right: 110 }, verticalAlign: VerticalAlignTable.CENTER,
    children: String(text).split("\n").map((ln) => new Paragraph({ children: runs(ln, isHead ? { bold: true, color: "FFFFFF", size: 20 } : { size: 20 }), spacing: { after: 20 } })),
  });
  body.push(new Table({
    width: { size: W, type: WidthType.DXA }, columnWidths: widths,
    rows: [...(headers ? [new TableRow({ tableHeader: true, cantSplit: true, children: headers.map((h, i) => mkCell(h, i, true)) })] : []),
      ...rows.map((r, ri) => new TableRow({ cantSplit: true, children: r.map((c, i) => mkCell(c, i, false, ri % 2 === 1)) }))],
  }));
  body.push(new Paragraph({ children: [], spacing: { after: 100 } }));
}

function pngSize(file) { const b = fs.readFileSync(file); return [b.readUInt32BE(16), b.readUInt32BE(20)]; }
function image(file, caption, widthPx = 600) {
  const f = path.join(IMG, file); const [w, h] = pngSize(f);
  body.push(new Paragraph({ alignment: AlignmentType.CENTER, spacing: { before: 120, after: 60 }, keepNext: true,
    children: [new ImageRun({ type: "png", data: fs.readFileSync(f), transformation: { width: widthPx, height: Math.round((widthPx * h) / w) }, altText: { title: caption, description: caption, name: file } })] }));
  body.push(new Paragraph({ alignment: AlignmentType.CENTER, spacing: { after: 200 }, children: [new TextRun({ text: caption, italics: true, size: 18, color: GREY })] }));
}
const pageBreak = () => body.push(new Paragraph({ children: [new PageBreak()] }));

// =====================================================================================
// TITLE PAGE
// =====================================================================================
body.push(new Paragraph({ spacing: { before: 2400, after: 120 }, children: [new TextRun({ text: "ERA for Android", bold: true, size: 64, color: NAVY, font: FONT })] }));
body.push(new Paragraph({ spacing: { after: 360 }, border: { bottom: { style: BorderStyle.SINGLE, size: 12, color: BLUE, space: 8 } },
  children: [new TextRun({ text: "Product, system design and use cases for a private, on-phone personal AI", size: 30, color: BLUE, font: FONT })] }));
body.push(new Paragraph({ spacing: { after: 600 }, children: runs("A document for both technical and non-technical readers. Every technical section opens with an **In plain words** summary.", { size: 22, color: GREY }) }));
table(null, [
  ["Version", "1.1"],
  ["Date", "10 December 2026"],
  ["Status", "Plan updated. Milestone M0 (on-phone tests) in progress"],
  ["New in 1.1", "The Context Wallet, Context trees and Action tasks (with UPI payments) are now part of v1 and are built first, with India’s DPDP consent rules designed in. See section 5"],
  ["Platform", "Android 12–16, phones with 8–12 GB RAM"],
  ["Install", "USB only (adb). No Play Store, no download links"],
  ["Source documents", "ERA-Android/docs: PLAN.md, SYSTEM-DESIGN.md, M0.md"],
], [1, 3]);
pageBreak();

// TOC
body.push(new Paragraph({ children: [new TextRun({ text: "Contents", bold: true, size: 32, color: NAVY })], spacing: { after: 200 } }));
body.push(new TableOfContents("Contents", { hyperlink: true, headingStyleRange: "1-2" }));
body.push(new Paragraph({ spacing: { before: 300 }, children: runs("**How to read this document.** If you are not technical, read sections 1–3, 5, 7 and 8: what ERA is, what it does for you, the Wallet, trees and tasks, how it keeps your data private, and a worked example. If you are building or reviewing ERA, sections 4 and 6 hold how it works and the system design, section 9 the roadmap, and section 10 explains the technical terms.", { size: 20, color: GREY }) }));

// =====================================================================================
// 1. EXECUTIVE SUMMARY
// =====================================================================================
H1("1. Executive summary");
P("ERA is a **private personal AI that lives entirely on your Android phone** and learns what you care about from what you already do. As you scroll Instagram or browse Chrome, it quietly notes what you look at, how long you stay, and what you search for, save or share. Overnight, while the phone charges, small AI models running on the phone turn those moments into a picture of your interests, in English and Hindi.");
P("ERA then uses that picture to give you something back:");
B("**For You:** a feed of articles and reminders of things you saw that actually fit you, each with a short “because you…” reason.");
B("**Ask:** a search bar that can find “that reel about the café in Goa from last week”, even if you never saved it.");
B("**Saves:** anything you share to ERA becomes a neat card, backed by quotes from the original.");
B("**Context Wallet:** a short, encrypted summary of who you are and what you are working on, next to a locked vault of your documents and numbers (PAN, Aadhaar, policies, bills) and the dates they fall due.");
B("**Context trees:** scattered things you saved on one topic are joined into one tree, with a checked reading of what they add up to.");
B("**Action tasks:** a sentence such as “pay the electricity bill before it’s due” becomes reminders, calendar entries, filled-in forms and a UPI payment. You approve each step that can’t be undone with your fingerprint, and you enter your PIN in your own UPI app.");
B("**Widgets:** a “Next for you” card and a “Your taste” summary on the home screen.");
P("**Nothing personal ever leaves the phone.** There is no cloud and no account. Raw screenshots are deleted within a day, every source can be paused, and you can see, edit or delete everything ERA has learned.");
callout("Why this matters", [
  "Today every app builds its own private profile of you and uses it to keep you scrolling. ERA flips that: **one profile, owned by you, kept on your device, working for you.** It connects what you watch on Instagram with what you read in Chrome, so it understands your interests better than either app does alone, without sending any of it to a company’s server.",
], NAVY, "EEF1F7");
H2("1.1 Key facts at a glance");
table(["Question", "Answer"], [
  ["What is it?", "An Android app that builds a private profile from your phone activity and your documents, and uses it to personalise a feed and search, keep your papers in order, and get everyday jobs done"],
  ["What is built first?", "The Context Wallet, then Context trees, then Action tasks. None of them needs screen watching, which is built after them (section 9)"],
  ["Which apps does it learn from (v1)?", "Instagram and Chrome, plus anything you share to it, music playing, selected notifications and app usage time"],
  ["Where does the AI run?", "On the phone itself. Small open models (about 1 to 4 billion parameters) run on the phone’s processor"],
  ["Does it need the internet?", "Only to fetch public news feeds (the same list for everyone) and the web pages an Action task opens in ERA’s own browser, where you can watch them. Your data never goes to a server"],
  ["Can it pay for things?", "It prepares a UPI payment and opens your own UPI app with the details filled in. You check it and enter your PIN there. ERA never sees a PIN, CVV or OTP"],
  ["Battery cost?", "Target: under 5 % a day. Heavy AI work happens only while the phone is charging"],
  ["Languages", "English and Hindi, including Hinglish written in Roman script"],
  ["Who is it for now?", "A single user (the builder), installed over USB. Wider release is a later decision"],
], [1, 2.2]);

// =====================================================================================
// 2. THE PROBLEM AND THE IDEA
// =====================================================================================
H1("2. The problem and the idea");
H2("2.1 The problem");
P("We consume a huge amount on our phones: reels, posts, articles, searches. Most of it is forgotten within hours. The things we actually cared about get lost in the scroll, and each app’s recommendations are tuned for its own engagement, not for our goals.");
B("**Things get lost.** You saw a great reel about a café, a tax tip or a recipe last week, but you didn’t save it and can’t find it again.");
B("**Apps don’t talk to each other.** Instagram doesn’t know what you read in Chrome, and Chrome doesn’t know what you watch on Instagram. Neither sees the full picture.");
B("**Your profile isn’t yours.** The interest profile each platform builds sits on its servers. You can’t see it properly, correct it or take it with you.");
H2("2.2 The idea");
P("ERA started as a desktop app for Windows (the “ERA-MISC” proof of concept), where you **share** things to it and small AI models on the laptop learn your taste. The Android version keeps the same brain but makes one deliberate change: **it watches what you consume instead of waiting for you to share it.**");
P("This reverses a rule from the desktop product (“data comes in only by sharing; other apps are never scraped”). The reversal is deliberate and limited to a personal, sideloaded build. To keep trust, ERA makes four commitments:");
N([
  "**Everything stays on the phone.** No cloud in v1.",
  "**Raw screen content is never stored.** Only what is extracted from it (topics, handles, timings) is kept.",
  "**Every way of watching has its own pause switch,** plus a readable “What ERA saw today” log.",
  "**What ERA sees is data, never instructions.** A caption that says “do X” can never make ERA do anything.",
]);
P("The plan update of 10 December 2026 adds three parts the desktop ERA already had, rebuilt for the phone: the **Context Wallet**, **Context trees** and **Action tasks**. They turn ERA from something that remembers into something that helps, and they are built first because they work without any screen watching (section 5).");
H2("2.3 What ERA is not");
B("Not a cloud service, social network or ad product. There is no server and no account.");
B("Not a replacement for Instagram or Chrome. It sits beside them.");
B("Not an assistant that acts behind your back. It never sends a message, submits a form or pays without your approval, it never types a PIN, CVV or OTP, and it never posts or trades.");
B("Not a DigiLocker or banking app. The vault holds copies of documents you add yourself; ERA doesn’t fetch them from government or bank systems.");
B("Not a financial, medical or legal adviser. It organises what you have already seen; it does not tell you what to do.");

// =====================================================================================
// 3. USE CASES
// =====================================================================================
H1("3. Who it is for and how it is used");
plain([
  "Anyone who learns, plans or shops through their phone gets value from ERA. It remembers what caught your attention, connects it across apps, and brings back the right thing at the right time.",
]);
H2("3.1 Typical users");
table(["Who", "What they do on the phone", "What ERA gives back"], [
  ["Student preparing for exams", "Watches explainer reels, reads notes and articles in Chrome", "Finds “that reel explaining photosynthesis” again; resurfaces saved notes on day 1, 3, 7 and 21 (spaced repetition)"],
  ["Food lover / traveller", "Saves café and travel reels, searches places", "Ask: “that café in Goa from last week”; a Saves card with the place, the area and quotes"],
  ["Home cook (Hindi content)", "Watches Hindi recipe reels like #gharkakhana", "Search works across scripts: typing “khana” finds “खाना”"],
  ["Shopper", "Browses products in Chrome and Instagram", "Spots the same brand across both apps and brings related reviews into For You"],
  ["Fitness enthusiast", "Workout reels, nutrition articles", "Time-of-day profile: workout content in the morning, recipes in the evening"],
  ["Anyone with bills and policies", "Keeps PAN, Aadhaar and insurance papers in email and the gallery; pays bills by UPI", "The Wallet shows what expires next and reminds you 30 days before; a task prepares the bill payment in your UPI app"],
  ["Someone planning something (a trip, a small business)", "Saves reels, articles and notes over weeks", "A Context tree joins them and says what they add up to; “plan it” turns the tree into a task with a checklist and calendar entries"],
  ["Retail investor", "Market reels, business news, company results", "A personal research trail and news feed. See the full worked case in section 8"],
], [1.2, 1.6, 2.4]);
H2("3.2 A day with ERA");
image("daycycle.png", "Figure 1. The daily loop: watch during the day, learn overnight, serve in the morning, improve with feedback", 600);
N([
  "**During the day (watch):** you use your phone normally. ERA reads the words on screen in Instagram and Chrome through Android’s accessibility features, times how long you stay on each item, and writes a small record. No AI model runs here; it uses cheap rules, so the phone stays smooth.",
  "**At night (learn):** when the phone is charging, idle and cool, ERA runs its small AI models. They label topics, look at a few saved Reel frames, read any new documents for the Wallet, update your trees and your interest profile. This takes about an hour and resumes later if interrupted.",
  "**In the morning (serve):** For You shows articles and resurfaced items ranked for you, each with its reason. The Wallet shows what falls due next, and tasks wait for your approval. Ask can find anything you saw. Widgets show the next best item.",
  "**All the time (feedback):** you tap Keep, Not for me or More like this, move topic sliders, or pause a source. Tomorrow’s profile reflects it.",
]);
H2("3.3 The screens");
P("The bottom bar reads **For You · Ask · Wallet · Trees · Tasks**. The You screen sits behind the profile icon.");
table(["Screen", "What you see", "What you can do"], [
  ["For You", "“Seen today” strip, then ranked cards: articles, resurfaced items, life-admin reminders, weekly insight. A Saves tab lists things you shared, by kind", "Keep · Not for me · More like this · Open, on every card; search your saves"],
  ["Ask", "A single question bar, recent questions, answers with their sources", "Ask in English, Hindi or Hinglish, including “when does my car insurance expire?”"],
  ["Wallet", "Coming up (the soonest due dates), cards by section with masked numbers and “Check” tags, and Your context: the summary lines and keywords", "Scan, share or pick a document; show a number (fingerprint, 30 s); mark fields Right or Wrong; edit, lock or delete context lines"],
  ["Trees", "Your trees with a small map, trees forming on their own, one tree’s reading with its sources", "Start a tree, add notes, accept suggestions, share as text or a sealed file"],
  ["Tasks", "“What should I take care of?”, recipes to start from, tasks under way, questions and approval cards, each task’s log", "Start a task, answer questions, approve with your fingerprint"],
  ["You (profile icon)", "Interests, taste map, sources, consent centre, privacy", "Move sliders, mute topics, pause sources, view the Seen log, withdraw consent, export, delete everything"],
  ["Widgets", "“Next for you” card and “Your taste” (top 3 clusters with this week’s trend)", "Tap to open"],
], [0.9, 2.3, 2.1]);

// =====================================================================================
// 4. HOW ERA FUNCTIONS
// =====================================================================================
H1("4. How ERA works");
plain([
  "ERA has three jobs: **watch** what you do (cheaply, in real time), **learn** from it (with AI, overnight), and **act** on it (feed, search, widgets). Each job is kept separate, so watching never slows your phone and learning never drains your battery.",
]);
H2("4.1 The eight ways ERA watches");
P("Each source has its own switch in **You → Sources**, and all are on by default.");
table(["#", "Source", "Android mechanism (tech)", "What ERA keeps"], [
  ["1", "Share sheet", "`ACTION_SEND` intent", "A save: the strongest signal"],
  ["2", "Media playing", "`MediaSessionManager` via the notification listener", "Title, artist or channel, app, time listened"],
  ["3", "Notifications", "`NotificationListenerService`, allow-list only", "Topics and handles from Instagram, Chrome and music apps. Messaging apps are never read"],
  ["4", "App usage", "`UsageStatsManager`", "Time per app, for time-of-day profiles and wellbeing"],
  ["5", "Data exports", "Instagram “Download your information”, Google Takeout", "Past likes, saves, views and browsing, imported at setup and monthly"],
  ["6", "Screen reader", "`AccessibilityService` limited to Instagram and Chrome", "Captions, handles, hashtags, URL, page title and headings"],
  ["7", "Screenshots", "Accessibility `takeScreenshot()` + on-device OCR", "Text read from the image at once. A few Reel frames are sealed for ≤ 24 h"],
  ["8", "Typed searches", "Accessibility text-change events in search boxes", "Search queries. Password fields are never visible to accessibility"],
], [0.3, 1.1, 2.2, 2.4]);
callout("Never captured", [
  "Chrome Incognito tabs · screens marked secure by their app (`FLAG_SECURE`) · password fields · Instagram DMs · apps outside the allow-list · deny-listed websites (banking, health, government ID).",
], "C00000", "FBEAEA");

H2("4.2 The real-time path (always on, very cheap)");
P("When you scroll, Android sends ERA a stream of accessibility events. ERA waits until the screen has been still for half a second, then reads it once:");
N([
  "**Settle:** wait for 500 ms of stillness. This drops about 95 % of events.",
  "**Recognise:** an **app adapter** (one for Instagram, one for Chrome) works out which part of the app is showing (Reels, Feed, Explore, a web page, search results) and pulls out the handle, caption, hashtags, URL and title.",
  "**Time it:** a **dwell timer** measures how long that item stays the main thing on screen.",
  "**Read images if needed:** if the screen has very little text (under ~40 characters), ERA takes a screenshot and reads it with on-device OCR (Latin and Devanagari).",
  "**Extract:** rules (not AI) pull out topics, handles, split hashtags (#gharkakhana → “ghar ka khana”), key phrases and language.",
  "**Record:** one small event row is written. The raw screen text is dropped from memory immediately.",
  "**Queue a frame (Reels only):** for Reels watched ≥ 3 s with little text, 1–3 frames are encrypted and queued for the night, at most 150 a day.",
]);
P("Cost: about 50 ms of processor time per settled screen, no AI calls except OCR, and nothing at all while the screen is off.");

H2("4.3 The overnight path (only while charging)");
P("Heavy work runs as background jobs that need **charging + idle + battery not low**, and stop if the phone gets warm:");
table(["Step", "What happens", "Approx. time"], [
  ["1. Shared cards", "Items you shared become grounded cards", "~3 min"],
  ["2. Vault documents", "A larger (4B) model reads new documents you added to the Wallet; code checks every field", "~3 min"],
  ["3. Frames", "The vision model tags queued Reel frames; each frame also gets an image vector. Then frames and their keys are destroyed", "~20 min"],
  ["4. Labels", "The text model writes short topic labels for clusters of the day’s events (strict JSON, must quote the source)", "~10 min"],
  ["5. Embeddings", "New items, saves and articles become vectors for search", "~3 min"],
  ["6. Context lines", "The Wallet’s summary lines and keywords are rebuilt from the evidence (rules, no model)", "~1 min"],
  ["7. Tree readings", "Trees that changed get a new reading; every sentence is checked", "~10 min"],
  ["8. Task steps", "Thinking and writing steps of tasks under way", "~3 min"],
  ["9. Learn", "Recompute interests, recluster the taste map, retrain the taste model and ranker", "~2 min"],
  ["10. Feed", "Fetch public feeds, embed, rank, cache", "~2 min"],
  ["11. Clean up", "Apply retention rules (delete old data)", "< 1 min"],
], [1, 3.6, 0.9]);
P("Total: **about an hour a night**. Unfinished work carries over to the next charge and never runs on battery.");

H2("4.4 From signals to interests");
plain([
  "Not every look means the same thing. Sharing something to ERA says far more than scrolling past it. ERA gives each kind of action a weight and adds them up over time, with older activity slowly fading.",
]);
table(["Signal", "Weight"], [
  ["Explicit share to ERA", "1.0"],
  ["“More like this” on a card", "+0.8"],
  ["Save or like", "0.7"],
  ["Comment", "0.6"],
  ["Searched for", "0.6"],
  ["Rewatched, or stayed ≥ 8 s", "0.4"],
  ["Imported history", "0.5 × the matching live weight, decayed from its original date"],
  ["Stayed 3–8 s", "0.15"],
  ["Skipped in under 1.5 s", "−0.05"],
  ["“Not for me” on a card", "−0.6"],
  ["Ads", "× 0.3 (weak signal)"],
], [3, 2]);
P("These weights feed four connected models of you:");
B("**Interests:** 35 broad public categories (for example “Business & finance”), each with a score that halves every 30 days unless refreshed. Rules you write, like “less cricket”, remove a category.");
B("**Taste map:** clusters of similar things you engage with, named in your own words, tracked over 4, 45 and 365 days so short bursts and long-term passions are both visible.");
B("**Taste model:** learns from “kept A over B” choices how much you would like a new item, retraining in milliseconds.");
B("**Time-of-day profiles:** interests stored per weekday/weekend × 4 parts of the day. The feed blends 70 % of your overall profile with 30 % of the current time slot.");
P("**Combining apps:** the same creator, brand, place or topic seen in both Instagram and Chrome within 7 days gets a × 1.5 boost, because seeing it in two places is a strong sign of real interest.");

H2("4.5 Ask: search across everything you saw");
P("Ask takes a question in English, Hindi or Hinglish and works in four steps:");
N([
  "**Understand:** rules first, then the text model, work out the intent, search terms, time range (“last week”), app (“Instagram”) and kind (“reel”).",
  "**Gather:** three searches run in parallel and are merged with **reciprocal rank fusion**: keyword search (BM25 over SQLite FTS5, including a romanised copy of Hindi text), meaning-based vector search over items and saves, and a text-to-image search against stored Reel frame vectors.",
  "**Choose:** a clear winner is shown as the answer; a weaker match is shown as “closest”.",
  "**Answer and ground:** the text model writes an answer **only from the retrieved text**, and every quote must exist in the source. If ERA hasn’t seen it, it says so.",
]);
H2("4.6 For You: how the feed is ranked");
P("Candidates are public articles from a fixed list of news feeds plus your own resurfaced items. Each gets a score:");
body.push(new Paragraph({ alignment: AlignmentType.CENTER, spacing: { before: 80, after: 80 }, shading: { type: ShadingType.CLEAR, color: "auto", fill: "F2F2F2" },
  children: [new TextRun({ text: "score = (0.75 × taste fit + 0.25 × interest) × time-slot factor + novelty", font: "Consolas", size: 19 })] }));
P("The time-slot factor runs from 0.8 to 1.2; the novelty bonus lifts niche finds. Once you have given at least 50 pieces of feedback, a small learned **ranker** trained on your phone reorders the top 50, but only if it beats the simple formula on feedback it hasn’t seen. Old saves and strongly engaged items come back at spaced intervals (1, 3, 7 and 21 days), at most 2 a day.");

// =====================================================================================
// 5. CONTEXT WALLET, TREES AND TASKS (new in 1.1)
// =====================================================================================
H1("5. The Context Wallet, trees and tasks");
plain([
  "These three parts turn ERA from something that remembers into something that helps. The **Context Wallet** keeps a short, private summary of you and a locked vault of your papers. **Context trees** join the things you saved about one topic and say what they add up to. **Action tasks** do everyday jobs, such as reminders, forms and bill payments, and always stop for your approval before anything that can’t be undone.",
  "They are built **first**, before screen watching, because they work with what you share, scan or type. If Android ever restricts screen reading for apps installed over USB, they keep working.",
]);

H2("5.1 The Context Wallet");
P("On the desktop, ERA kept your important documents (the Wallet) apart from what it knew about you (Memory). On the phone they become **one encrypted capsule with three layers**, so every feature reads the same small summary and sensitive numbers sit in one sealed place.");
image("wallet.png", "Figure 2. The Context Wallet’s three layers. Models and other features see only placeholders for vault values", 600);
table(["Layer", "What it holds", "Who uses it"], [
  ["1. Profile", "Your 35 interest scores and time-of-day profiles (about 1 KB)", "For You, widgets"],
  ["2. Compressed context", "Short lines in families: about me, goals, routines, people, brands and places, rules, plus **keywords**, **active trees** and **commitments** (dates that matter, such as “car insurance renews by 13 Dec”). About 2–3 thousand tokens in all. Every line points to the saves, events, cards or trees it came from", "Ask, trees and tasks, each through a small “context pack” chosen for the job"],
  ["3. Sealed vault", "Cards for important documents (24 kinds, from Aadhaar, PAN and passport to insurance, payslips and tickets) and other sensitive values: addresses, dates of birth, account numbers, UPI handles", "Only you, after a fingerprint or face check. Everything else sees a placeholder"],
], [1.1, 3.2, 1.6]);
H3("How the summary stays small");
B("Lines are **rebuilt every night** from the evidence you still keep, never appended to a growing log. Each family has a cap (for example at most 40 keywords and 8 goals), old lines fade and duplicates merge. On the desktop this stayed at about a hundred lines even for 5,000 saves.");
B("**Keywords** are picked by rules, not by a model: words that are common for you and rare in public text, plus names of creators, brands, places and companies. Hindi keywords keep both Devanagari and a romanised copy.");
B("**Your words win.** A line you write or edit is locked; a line you delete is never learned again.");
H3("How a document becomes a vault card");
N([
  "**You add it:** scan it with the camera (ERA uses Google’s document scanner, which crops and straightens), share a PDF or photo, or pick a file. ERA never reads your storage on its own.",
  "**Text is read** from the PDF itself, or with on-device OCR for photos and scans.",
  "**Overnight, a model proposes each field quote first, then value:** “the words on the page that say the expiry date” and then the date itself.",
  "**Code checks everything:** the quote must be in the document and the value in the quote; Aadhaar’s check digit (Verhoeff), PAN and passport formats must be valid; a date of birth is never taken as an expiry date.",
  "**The card says “Check”** until you confirm it. Numbers show masked (`••••••234F`); the full number needs a fingerprint and shows for 30 seconds.",
]);
callout("Placeholders: the model never sees your numbers", [
  "Outside the vault, a PAN number appears only as `⟦PAN_1⟧`, with its type and dates. Models, trees, tasks, logs and exports all work with the placeholder. When a task really needs the number (say, on a form), code puts it in at the very last step, after your fingerprint. The vault has its own key, separate from the database key, so new documents can be sealed while you sleep but opened only with your biometric.",
], "BF9000", "FFF8E5");

H2("5.2 Context trees");
P("People save things in pieces: a reel today, an article next week, a note to self. A **Context tree** joins the pieces that belong to one aim and says what they add up to. This is the desktop’s tree engine, rebuilt for the phone.");
B("**A tree** is an aim in your words, such as “start a weekend baking business”, and up to 60 **dots**: saves, notes, public news stories, Wallet lines (never vault values) and, once watching is built, things you watched.");
B("**Joins come from evidence, not from a model.** Two dots are joined when their meanings are unusually close compared with everything else you saved. Close dots form **branches**; a few links cross between branches.");
B("**The model has narrow jobs:** a one-line gist and a quote for each dot, a name for each link (builds on, backs it up, another angle…), and the **reading**: the pattern, the trend, next steps and open questions, guided by one of twelve playbooks (startup, research, skill, purchase, career, money…).");
B("**Every sentence is checked by code.** It must rest on a dot or a Wallet line and may not mention a name or number found nowhere in the tree. Sentences that fail are set aside, not shown as fact.");
B("**On the phone,** readings run while charging, because a phone takes minutes where a laptop took about two. Until then, a plain reading built from the counts is shown. Trees can also **form on their own** from a burst of related saves (“You’re researching X”).");
B("**Sharing** goes through Android’s share sheet as text, a picture or a passphrase-sealed file, with switches to leave out notes, private dots and sentences about you.");

H2("5.3 Action tasks");
P("An Action task is a job in one sentence: “pay the electricity bill before it’s due”, “renew my car insurance”, “plan the Goa trip from my tree”. ERA plans it, does the steps it can, asks only questions that change the plan, and stops for your approval before anything that can’t be undone.");
B("**Recipes instead of a cloud planner.** The desktop asked a large cloud model for a plan. A small phone model can’t plan reliably, so ERA ships about **15 recipes**: fixed step lists for common jobs (pay a bill, renew a policy, book an appointment, plan an outing, compare and buy, prepare documents for an application…). The model picks a recipe and fills its blanks; code checks every blank. A goal no recipe fits becomes a checklist and reminders.");
table(["Step", "What happens on the phone", "Can it be undone?"], [
  ["Decide, check", "The text model thinks with the context pack", "Nothing to undo"],
  ["Write", "A document saved in ERA", "Yes"],
  ["Remind, schedule", "ERA notification; calendar entry or alarm", "Yes"],
  ["Research", "Public pages read in ERA’s own browser, signed out", "Nothing to undo"],
  ["Operate a website", "ERA’s **in-app browser**, which you can watch: code fills the fields and stops at the final button", "No: needs your approval"],
  ["Message", "A **draft** opened in WhatsApp, SMS or mail; you tap Send", "No: you send it"],
  ["Pay", "A **UPI handoff** to your own UPI app (5.4)", "No: always needs your approval"],
], [1.2, 3.2, 1.5]);
B("**Approvals:** three levels (ask first, balanced, hands off). A payment **always** asks. Saying yes needs a fingerprint.");
B("**ERA never drives other apps.** It does not tap buttons in WhatsApp, your bank or your UPI app; it only opens them with the details filled in, and you finish.");
B("**Outside log:** every page visited, form filled, draft opened and payment handed off is written to a sealed, tamper-evident log you can read on the task.");
B("**After a restart,** a step that was in the middle of something irreversible is never run again blindly: ERA asks you whether it went through.");

H2("5.4 Payments: the UPI handoff");
image("payment.png", "Figure 3. How a bill payment flows. You always finish it in your own UPI app", 610);
N([
  "**Safety check** before every payment: is this a new payee, an unusual amount for you, a payee that doesn’t match the bill, or a request with urgency words (“pay within 10 minutes or your account is blocked”)?",
  "**Approval card** with payee, amount and note in plain words, then your fingerprint.",
  "ERA opens a standard `upi://pay` link. Android shows your UPI apps; you pick one, check the details and **enter your PIN there**.",
  "Your UPI app reports success, failure or cancelled. Only a success marks the bill as paid. If no answer comes back, ERA asks you and never retries a payment by itself.",
]);
callout("What ERA never does with money", [
  "It never sees, stores or types a UPI PIN, card CVV, OTP or net-banking password · its screen reader is never active in banking or UPI apps · it never pays without your approval and fingerprint · it never trades or moves money into investments.",
  "Card payments on a website happen in ERA’s browser with **you** typing the card details; ERA stops before the pay button.",
], "C00000", "FBEAEA");

H2("5.5 How the three work together");
table(["Together", "What it looks like"], [
  ["Wallet → Ask", "“When does my car insurance expire?” is answered from the vault card, with the date it was read from"],
  ["Wallet → Tasks", "A due date in the vault becomes a reminder, and one tap starts a “pay the bill” or “renew” task"],
  ["Life-admin radar", "A vault date coming up meets what you are browsing: car insurance expiring in 30 days while you look at car prices becomes a suggested “compare and renew” tree and task"],
  ["Saves → Trees", "A burst of related saves becomes a suggested tree"],
  ["Trees → Tasks", "“Plan the Goa trip from my tree” uses the tree’s reading as the task’s goal and evidence"],
  ["Trees → Wallet", "Active trees become lines in the Wallet’s summary, so Ask and tasks know what you are working on"],
], [1.3, 4.3]);

// =====================================================================================
// 5. SYSTEM DESIGN
// =====================================================================================
H1("6. System design");
plain([
  "Inside, ERA is split in two. The **main part** watches, stores and shows things, and runs the Wallet, trees and tasks. A separate **AI part** only does calculations and holds no data. If the AI part crashes or runs out of memory, the main part keeps going and none of your data is at risk.",
]);
H2("6.1 Architecture overview");
image("architecture.png", "Figure 4. ERA’s two processes and their components", 620);
P("The app runs as **two Linux processes**:");
B("**Main process** (`app.era.android`): the accessibility service and other watchers, the capture pipeline, the encrypted store, the Context Wallet, Context trees, the Action task runner with its in-app browser and UPI handoff, the “brain” (interests, taste, ranking, Ask), the nightly work scheduler and the user interface.");
B("**ML process** (`app.era.android:ml`): a stateless compute service reached over AIDL (Android’s inter-process interface). Text, frames or questions go in; JSON or vectors come out. It has **no database access and no network code**. It loads one generative model at a time and unloads it after 120 s idle.");
P("**Why two processes?** llama.cpp runs native code that allocates gigabytes. A crash or out-of-memory kill there must not take down the accessibility service, which you would otherwise have to re-enable by hand. When memory runs low, Android kills the ML process first.");

H2("6.2 Components and technology");
table(["Module", "Responsibility", "Key technology"], [
  ["app", "UI, navigation, setup", "Kotlin, Jetpack Compose"],
  ["observe", "Accessibility service, notification listener, usage stats, media sessions, screenshots, app adapters", "AccessibilityService, NotificationListenerService, UsageStatsManager"],
  ["brain", "Events → interests, taste map, taste model, ranker, cards, Ask", "Pure Kotlin (logic ported from the desktop’s Python)"],
  ["models", "Bridge to the AI runtimes, OCR, model delivery and checksum checks", "llama.cpp (JNI, GGUF), LiteRT-LM, ML Kit OCR"],
  ["store", "Encrypted database, full-text search, vector files, keys, retention", "SQLCipher + FTS5, Android Keystore / StrongBox"],
  ["feed", "Fetching public feeds through a single allow-listed gate", "PublicFetcher, RSS parsing"],
  ["wallet", "Context lines and keywords, context packs, vault cards and their checks, placeholders", "Kotlin; ML Kit Document Scanner; a separate Keystore key pair for the vault"],
  ["trees", "Dots, evidence joins, branches and links, readings and their sentence checks, playbooks, sharing", "Kotlin port of the desktop tree engine"],
  ["tasks", "Recipes, the task runner, questions, approvals, executors, outside log", "Android intents, a WebView in-app browser, `upi://pay` handoff, BiometricPrompt"],
  ["consent", "Consent per purpose, the consent log, withdrawal, export and erasure", "Kotlin; hash-chained log"],
  ["imports", "Instagram export and Google Takeout parsers", "Defensive JSON walkers"],
  ["work", "Background jobs with charging, idle and thermal checks", "WorkManager, an idempotent jobs table"],
  ["widgets", "Home-screen widgets", "Jetpack Glance"],
], [0.9, 2.8, 2.1]);

H2("6.3 Data flows");
H3("A. Real-time capture");
P("Accessibility event → Settler (500 ms) → App adapter → Dwell tracker → [little text?] screenshot + OCR → Extractor (rules) → EventWriter (batched every 2 s or 50 events) → `events`, `items`, search index → [Reel, under budget] FrameVault → `frame_queue`.");
H3("B. Sharing to ERA");
P("Share sheet → save queued → [link?] public preview fetched → text model writes a card (strict schema) → grounding check (every field needs a quote) → card + vector stored → event “shared” with weight 1.0. If the phone is charging this happens at once; otherwise the card says “reading tonight”.");
H3("C. Nightly pipeline");
P("Frames → tags + image vectors ▸ cluster labels ▸ embeddings ▸ interests and time-slot profiles ▸ taste map ▸ taste model and ranker ▸ feed fetch and rank ▸ weekly insight (Sundays) ▸ widget snapshot ▸ retention sweep.");
H3("D. Ask");
P("Question → understand (rules, then a small JSON call) → keyword ∥ text-vector ∥ image-vector search → rank fusion (k = 60) → choose → grounded answer.");
H3("E. Feed");
P("Every 6 h on Wi-Fi, plus nightly: fetch allow-listed RSS feeds → embed → score → cache. Opening the app only re-sorts the cached list by the current time slot, so For You appears in under a second.");
H3("F. A document into the vault");
P("Scan, share or pick → text from the PDF or OCR → [overnight] the 4B model proposes fields, quote first → code checks quotes, formats and check digits → values sealed with the vault’s public key → card shown as “Check” → your Right / Wrong verdicts → due dates become commitments and reminders.");
H3("G. Context lines");
P("Nightly: evidence (events, saves, cards without their numbers, trees, feedback) → rules pick lines and keywords per family → caps, fading and merging → your locked lines kept as written → each line stored with its evidence ids.");
H3("H. A tree reading");
P("Dots and their vectors → joins against your library (z-scores) → branches and links → [while charging] gists and quotes → reading guided by a playbook → every sentence checked against dots and Wallet lines → kept sentences shown with their sources; the rest set aside.");
H3("I. A task");
P("Your sentence → recipe chosen and blanks filled from a context pack (placeholders only) → code checks the blanks → steps run in order; questions only when they change the plan → approval + fingerprint before an irreversible step → executor (intent, in-app browser or UPI handoff) → result written to the outside log.");

H2("6.4 AI models");
plain([
  "ERA uses several small, specialised AI models instead of one big one. Each is about 0.3–2.5 GB, runs on the phone’s processor, and is copied onto the phone over a USB cable. They are being tested on the real phone now (milestone M0); the winners become the defaults.",
]);
table(["Job", "Lead candidate", "Also tested in M0", "Runtime"], [
  ["Text: topic labels, cards, Ask answers", "LFM2.5-1.2B-Instruct (Q4_0, ~0.7 GB)", "LFM3-1.7B; Gemma-4-E2B only if both fail", "llama.cpp on CPU"],
  ["Vision: reading Reel frames and shared images", "MiniCPM-V 4.7-1B (~1.5 GB with projector)", "Qwen3.5-0.8B VL; MiniCPM-V 4.6 and LFM2.5-VL-1.6B as backups", "llama.cpp"],
  ["Vault reader and tree readings (overnight)", "Qwen3.5-4B (Q4_0, ~2.5 GB), the model that made the desktop Wallet accurate", "LFM2.5-1.2B, with every card left at “Check”", "llama.cpp on CPU, loaded alone"],
  ["Document capture", "ML Kit Document Scanner (camera, auto crop and straighten)", "—", "Google Play services"],
  ["Embeddings (search by meaning)", "EmbeddingGemma 300M (~0.3 GB); EmbeddingGemma 2 (text + image) next", "EmbeddingGemma 2 270M / 440M", "llama.cpp in M0; LiteRT-LM in the app"],
  ["OCR (reading text in screenshots)", "Google ML Kit Text Recognition v2 (Latin + Devanagari)", "PaddleOCR PP-OCRv5 Devanagari", "Bundled, offline"],
], [1.4, 1.7, 1.7, 1.1]);
P("**Design rules carried over from the desktop:** models propose, code decides; output is strict JSON; every extracted fact must quote its source; at most one generative model is loaded at a time.");
P("**Hardware choice:** text generation runs on the **CPU**. Independent 2026 studies found phone NPUs give little or no speed-up for 1–4B models. The GPU is used only on Qualcomm Adreno 7xx/8xx chips (OpenCL), detected at start-up, with the CPU as fallback.");
H3("M0 pass thresholds (measured on the real phone)");
table(["Model", "Speed and memory", "Quality"], [
  ["Text", "≥ 8 tokens/s, ≤ 2.5 GB peak RAM, a 200-token card in ≤ 30 s", "≥ 75 % correct labels on 20 real Hindi/Hinglish captions"],
  ["Vision", "≤ 8 s per frame while charging", "≥ 70 % correct tags on 30 real Reel frames; Devanagari readable"],
  ["Embeddings", "≤ 80 ms per text item", "Right item in the top 5 for ≥ 70 % of 30 mixed-language queries"],
  ["OCR", "—", "3 key phrases right on ≥ 80 % of 30 Hinglish/Devanagari screenshots"],
  ["Screen reader", "≤ 3 % battery over a normal day", "No visible jank in Instagram"],
  ["Vault reader", "≤ 90 s per document while charging; fits in memory with 500 MB to spare", "≥ 90 % of fields right on the desktop’s 64 made-up documents (English and Hindi); every look-alike document rejected"],
  ["UPI handoff", "—", "A ₹1 test opens your UPI app with the details filled in and the result comes back (you cancel before the PIN)"],
  ["Tree reading", "≤ 10 min for a 14-dot made-up tree while charging", "Sentences rest on the dots shown"],
], [0.9, 2.2, 2.4]);

H2("6.5 Data and storage");
tech([
  "Everything lives in one **SQLCipher** database (`era.db`, AES-256 encrypted, WAL mode, with **FTS5** full-text search), plus sealed int8 vector files. The database key is wrapped by an **Android Keystore** key (hardware-backed StrongBox where available). The vault has its **own key pair**: values are sealed with the public key, so the overnight reader can add cards, and opened only with the private key, which needs your fingerprint. Each queued Reel frame has its own key, so deleting the key destroys the frame.",
]);
table(["Data", "What it holds", "Kept for"], [
  ["events", "One row per meaningful moment: time, app, surface, kind, item, dwell, weight, topics, handles, language, time slot", "90 days"],
  ["items", "Things you have seen: URL or handle, title, card text, romanised copy, first/last seen", "While anything refers to them"],
  ["saves, cards", "Things you shared and their grounded cards", "Until you delete them"],
  ["interests, taste_clusters", "Your profile: category scores per time slot; named clusters with 4/45/365-day weights", "Decays over time"],
  ["entities", "Creators, brands, places and topics seen across apps", "Decays over time"],
  ["memory, rules", "Lines you wrote or locked (they always win); rules like “less cricket”", "Until you delete them"],
  ["context_lines", "The Wallet’s summary lines and keywords, each with its evidence ids", "Rebuilt nightly; yours until you delete them"],
  ["`vault_cards`, `vault_values`", "Document cards (type, dates, quotes, your verdicts) and the sealed values", "Until you delete them"],
  ["`trees`, `tree_dots`, `tree_readings`", "Your trees, their dots, links and readings", "Until you delete them"],
  ["`tasks`, `task_steps`", "Tasks, their steps, questions and approvals", "Until you delete them"],
  ["outside_log", "Pages visited, forms filled, drafts opened and payments handed off, hash-chained", "Kept as the record of what was done"],
  ["consent_log", "What you agreed to, when, and which notice version", "Kept as proof of consent"],
  ["feed_items", "Fetched public articles with scores and reasons", "14 days"],
  ["frame_queue", "Encrypted Reel frames waiting for the night", "24 hours at most"],
  ["feedback", "Keep / Not for me / More like this taps", "1 year"],
  ["jobs, health", "Background work queue; content-free daily counters", "Rolling"],
], [1.2, 3.2, 1.2]);
P("**Raw screen text and screenshots are never written to disk.** The only exception is the sealed Reel frames, which are destroyed within 24 hours.");

H2("6.6 Background work");
B("**WorkManager slices of at most 9 minutes.** Each slice drains jobs in priority order (shared cards → vault documents → frames → labels → embeddings → context lines → tree readings → profile → feed → insights → snapshot → retention) and checks the time, thermal headroom and whether it was asked to stop between jobs.");
B("**The task runner is separate.** It ticks while you use the app or a task notification, and on each due question or reminder. Model work for tasks goes through the same AI process.");
B("**Idempotent jobs.** A `jobs` table with one row per (kind, item) is the source of truth. Each job reads and writes in one transaction, so an interrupted slice either did nothing or everything.");
B("**Android 16 quotas.** Android 16 limits background run time for every app. ERA expects to be stopped mid-run, logs the stop reason, and continues on the next charge. Opening ERA daily keeps its quota high.");
B("**No foreground service.** There is no permanent notification and no long-running service to drain the battery.");

H2("6.7 Load estimates (heavy user)");
P("Assumes about 2 hours of Instagram and 45 minutes of Chrome a day. All figures are estimates to be confirmed in M0.");
table(["Quantity", "Per day", "After 90 days"], [
  ["Raw accessibility events", "~50,000", "not stored"],
  ["Settled screens processed", "~2,500", "—"],
  ["OCR calls", "≤ 600", "—"],
  ["Event rows (~300 B each)", "~2,000", "~180,000 ≈ 55 MB"],
  ["New items (deduplicated)", "~1,200", "~60,000 ≈ 40 MB incl. search index"],
  ["Vectors (256 B each)", "~1,400", "~120,000 ≈ 31 MB"],
  ["Queued Reel frames", "≤ 150 (≤ 9 MB)", "0 (24 h limit)"],
], [2.2, 1.4, 2]);
P("Targets: main process ≤ 250 MB RAM (≤ 350 MB with the in-app browser open); ML process ≤ 2.8 GB peak, ≤ 3.2 GB while the 4B vault reader runs alone overnight; models ~5 GB on disk once the 4B vault reader is included; data ≤ 300 MB after 90 days; For You opens from cache in ≤ 1 s; search results in ≤ 300 ms.");

H2("6.8 Security model");
table(["Threat", "Defence"], [
  ["Lost or stolen phone", "All data encrypted with Keystore-wrapped keys. ERA refuses to run without a secure lock screen. Sensitive views (Seen log, export, delete) need a fingerprint or face check"],
  ["Someone with your unlocked phone and a USB cable", "Daily use runs a non-debuggable release build, so app data can’t be read over USB. App backup is disabled"],
  ["Other apps on the phone", "Android’s app sandbox. Only the share screen and system-bound services are exposed; no content providers or open broadcast receivers"],
  ["Malicious captions or pages (prompt injection)", "Observed text reaches AI prompts only as quoted data inside fixed schemas. Nothing observed can trigger an action, a network call, or a notification containing its text"],
  ["Data leaving the phone", "One PublicFetcher with a fixed allow-list (feed hosts plus links you explicitly shared). Any other host is refused and counted. No analytics or crash-reporting SDKs"],
  ["Capturing sensitive things", "Incognito, secure windows, password fields, DMs and deny-listed domains and apps (banking, UPI, broker and trading, health, government ID) are skipped before anything is extracted"],
  ["Vault values exposed", "A separate biometric-bound key; placeholders in every model prompt, task, log, tree and export; Wallet and approval screens can’t be screenshotted; full numbers shown for 30 s only"],
  ["Unwanted payments or irreversible actions", "Approval card + fingerprint for every irreversible step; the PIN is typed by you in your UPI app; a safety check before every payment; restarts never re-run an irreversible step"],
  ["A malicious page in the in-app browser", "The browser is visible and signed out by default; code, not the model, fills fields and finds the final button; page text reaches models only as quoted data"],
  ["Android restricting accessibility for sideloaded apps", "Wallet, trees, tasks, Ask and For You run without it (a share-only path)"],
], [1.6, 4]);

H2("6.9 When things go wrong");
table(["Failure", "What ERA does"], [
  ["Accessibility service gets turned off", "Persistent “ERA isn’t watching” notification with a one-tap link to the setting"],
  ["Instagram update breaks the adapter", "Falls back to screenshot + OCR for that screen, flags “adapter drift” on the developer screen"],
  ["AI process crashes or runs out of memory", "Rebinds once; then backs off (1 h, 6 h, next night). After 3 tries the job is marked failed and skipped"],
  ["AI output is invalid or not grounded", "Retries once at lower temperature; otherwise keeps only the preview"],
  ["Phone unplugged or too hot mid-job", "Finishes the current transaction, stops, resumes on the next charge"],
  ["Database can’t open", "Opens read-only if possible, offers restore from the last sealed backup, never wipes silently"],
  ["A vault card fails the checks", "No card, with the reason recorded; a single bad field is emptied and the card marked “Check”"],
  ["The UPI app returns no result", "The task asks “Did the payment go through?” and never retries the payment itself"],
  ["A task step fails", "Retries after 20 s and 2 min, then asks: try again, I’ll do it myself, or leave it out"],
  ["A vault value shows up where it shouldn’t", "A test plants a fake PAN and searches every prompt, log and export for it; at run time the call is blocked and the step fails"],
], [2, 3.6]);

H2("6.10 Install and update over USB");
plain([
  "ERA is not on the Play Store. It is installed by plugging the phone into a laptop with a USB cable. This is the safest route for an app that needs powerful permissions, and it keeps ERA on the builder’s own phone.",
]);
N([
  "**One-time phone setup:** enable Developer options, turn on USB debugging, accept the laptop’s key, set a screen lock.",
  "**Signing:** one release keystore, backed up before the first real install. Losing it means reinstalling, which wipes ERA’s data.",
  "**Install:** `adb install -r app-release.apk` goes through Android’s normal installer and keeps data on updates.",
  "**Models:** downloaded once to the laptop, pushed with `adb push`, checked against SHA-256 checksums, then moved inside the app. The app never downloads models itself.",
  "**Native code:** all native libraries are built **16 KB page-aligned** for Android 15/16 phones, arm64 only.",
]);

H2("6.11 Key design trade-offs");
table(["Decision", "Chosen", "Alternative", "Why"], [
  ["UI and platform", "Native Kotlin + Compose", "Flutter / React Native", "The hard parts (accessibility, widgets, Keystore) are native anyway"],
  ["Brain", "Kotlin rewrite", "Embedded Python", "Smaller, faster, one language to debug"],
  ["Processes", "Main + stateless ML", "Single process", "The watcher survives AI crashes"],
  ["Where AI runs", "CPU (GPU only on Adreno 7xx/8xx)", "Phone NPU", "No real gain for small models; NPUs need per-chip model files"],
  ["Screen reading", "Accessibility text → screenshot + OCR → vision at night", "Continuous screen recording", "No consent prompt each session; far less battery"],
  ["When AI runs", "Only while charging", "In real time", "Battery and heat. Cost: labels appear next morning"],
  ["Labelling", "Label clusters of events", "Label every event", "About 50× less computation"],
  ["Vector store", "Flat int8 files + in-memory index", "sqlite-vec, HNSW", "Simplest and fast enough up to ~400k vectors"],
  ["Install", "USB / adb only", "Download link, Play Store", "Avoids sideload blocks on sensitive permissions"],
  ["Wallet and memory", "One Context Wallet, three layers", "Separate Wallet and Memory (desktop)", "One small summary for every feature; sensitive values in one sealed place"],
  ["Task planning", "On-phone recipes", "Cloud planner; free planning by a small model", "Nothing leaves the phone and plans are predictable. Cost: about 15 kinds of job at first"],
  ["Payments", "UPI intent handoff", "Automating the UPI app; agentic UPI", "The only route open to a personal app that never touches the PIN. Cost: one extra screen"],
  ["Web actions", "Visible in-app browser", "Driving Chrome through accessibility", "Code controls the fields and the final button. Cost: signing in to sites again inside ERA"],
  ["Vault reader", "4B model overnight", "1.2B model in real time", "The desktop showed small models invent identity cards. Cost: new cards appear the next morning"],
], [1.1, 1.5, 1.2, 2]);

// =====================================================================================
// 6. PRIVACY
// =====================================================================================
H1("7. Privacy and trust");
plain([
  "An app that watches your screen must earn trust every day. ERA does it in three ways: **it keeps everything on the phone, it keeps as little as possible, and it shows you everything it keeps.**",
]);
table(["Promise", "How it is kept"], [
  ["Your data never leaves the phone", "No cloud, no account, no analytics. The only network traffic is fetching public news feeds, the same list for everyone, so it reveals nothing about you"],
  ["Raw content isn’t stored", "Screen text and screenshots are processed in memory and dropped. Only topics, handles and timings are saved. Reel frames are encrypted and deleted within 24 h"],
  ["You can see everything", "The Seen log shows every item ERA counted today, why it counted, and a delete button. “Because you…” lines explain every recommendation"],
  ["You are in control", "A pause switch per source, a quick-settings tile to pause watching for 1 hour, topic sliders and mutes, editable memory, “Delete everything”"],
  ["Sensitive places are skipped", "Incognito, secure apps, password fields, DMs, banking, health and government-ID sites"],
  ["It can’t be tricked", "Captions and pages are data, never instructions"],
  ["It’s encrypted", "Hardware-backed keys; a secure lock screen is required; biometric check for sensitive views"],
  ["Your documents stay sealed", "The vault has its own key and opens only with your fingerprint. Models and other features see placeholders, never your numbers"],
  ["Nothing irreversible without you", "Payments, form submissions and messages always wait for your approval; you type your own UPI PIN; every outside action is in a log you can read"],
], [1.5, 4]);
H2("7.1 India’s data protection law (DPDP)");
plain([
  "India’s Digital Personal Data Protection Act sets rules for apps that handle personal data: clear notice, consent for each purpose, easy withdrawal, and the right to see and erase your data. While only the builder uses ERA, the Act’s exemption for personal and domestic use applies, but ERA is designed as if the Act applies to every user, so it can grow without a redesign.",
]);
P("**Where the law stands (10 December 2026):** the DPDP Rules were notified on 13 November 2025. Consent-manager rules apply from November 2026, and most duties of a data fiduciary (notice, consent, security, breach handling, erasure, children’s data) apply from **13 May 2027**.");
table(["What the law asks", "How ERA meets it"], [
  ["Notice", "A plain notice at setup and in the consent centre, in **English and Hindi**: what each purpose collects, why, how long it is kept, how to withdraw"],
  ["Consent per purpose", "Separate switches for each watching source, the Context Wallet, the vault, trees, tasks, payments and the feed. Nothing runs before its switch is on"],
  ["A record of consent", "A local, tamper-evident consent log: what you agreed to, when, and which version of the notice"],
  ["Withdrawal", "As easy as giving: one tap turns a purpose off and deletes its data, with a short undo window"],
  ["Your rights", "Export, erase per item or everything, correct any Wallet line, and a grievance contact"],
  ["Security", "Encryption, hardware-backed keys, a separate vault key, fingerprint gates, retention limits, logs without content"],
  ["Children", "18+ only at setup"],
  ["Other people’s data", "Family members’ documents and other people’s posts are kept for your personal use only and never shared by ERA"],
], [1.5, 4]);
P("_This is a design, not legal advice. A lawyer should review it before anyone other than the builder installs ERA._", { run: { color: GREY } });

// =====================================================================================
// 7. WORKED CASE: INVESTOR
// =====================================================================================
H1("8. Worked case: a retail investor");
callout("About this case", [
  "**Riya** is a fictional persona: 29, a product manager in Pune who invests her own money. She holds long-term mutual funds and stocks and does occasional swing trades. She learns mostly from Instagram finance creators (many in Hinglish) and business news in Chrome.",
  "**What ERA is and isn’t here:** ERA organises what Riya already reads and watches, keeps her papers in order and handles her bills. It does **not** give investment advice, recommend buying or selling, show live prices, or connect to her broker. It never sees her portfolio, balances or trades, and it never moves money into investments.",
], NAVY, "EEF1F7");

H2("8.1 Her problem");
B("She watches 20–40 finance reels a day. Useful ones (an IPO explainer, a tax tip) are gone by evening.");
B("Her research on a company is scattered: a reel on Instagram, two articles in Chrome, a results page and a search, with nothing tying them together.");
B("Instagram’s algorithm keeps pushing “get rich quick” and crypto content she doesn’t want, because she once paused on it.");
B("She wants market news before 9:15 am on weekdays, and slower personal-finance reading at weekends.");

H2("8.2 Week one: getting started");
N([
  "**Install and setup:** ERA is installed over USB. She enables the accessibility reader, notification access and usage access, and sets a screen lock.",
  "**Imports:** she imports her Instagram data download (liked and saved posts from finance creators) and her Google Takeout Chrome history (months of Mint and Economic Times market pages). ERA has a profile from day one.",
  "**Interest picker:** she picks “Business & finance”, “Economy” and “Technology”. A 7-day “learning” badge shows on For You.",
]);

H2("8.3 A normal Tuesday: what ERA notices");
table(["Time", "What Riya does", "What ERA records", "Weight"], [
  ["8:40 am", "Watches 3 Reels on the Nifty pre-market outlook (Hinglish, #nifty50 #stockmarketindia); rewatches one", "Topics: Nifty, pre-market, index outlook; creator handle; dwell 12 s; rewatch", "0.4 each"],
  ["8:44 am", "Skips a crypto “100× coin” Reel in under a second", "Skip on crypto", "−0.05"],
  ["9:20 am", "Searches “RBI repo rate decision” in Chrome; reads a Mint article for 4 minutes and an ET article", "Search query; both URLs, titles and headings", "0.6 search + reads"],
  ["1:10 pm", "Shares a Reel explaining tax-loss harvesting to ERA", "A save; overnight it becomes a card with quotes", "1.0"],
  ["6:30 pm", "Reads a bank’s quarterly results coverage on two news sites", "Entity: the bank; topic: quarterly results", "reads"],
  ["10:04 pm", "Watches a Hindi Reel on IPO grey market premium; the only text is an overlay", "Screenshot + OCR reads “GMP kya hota hai?”; 1 frame sealed for the night", "0.4"],
], [0.6, 2.1, 2.1, 0.8]);
callout("What ERA does not see", [
  "Her broker app and banking app (not on the allow-list) · her trading account in Chrome (banking and finance-account sites are deny-listed) · her portfolio, balances, orders or P&L · WhatsApp tips groups (messaging apps are never read).",
  "Broker and trading-platform sites are on the deny-list alongside banking (added to the plan after this case was first written), so ERA never records account pages.",
], "C00000", "FBEAEA");

H2("8.4 That night: what ERA learns");
P("While her phone charges, the overnight pipeline runs for about 25 minutes:");
B("The vision model tags the IPO Reel frame: “IPO”, “grey market premium”, “Hindi explainer”. The frame and its key are then destroyed.");
B("The text model names the day’s clusters in her own words, for example **“Nifty pre-market reels”**, **“RBI and interest rates”**, **“Bank quarterly results”**, **“IPO explainers (Hinglish)”** and **“Tax planning”**.");
B("The tax-loss-harvesting share becomes a Saves card: kind “how-to”, key steps, each backed by a quote from the Reel’s caption.");
B("**Interest scores** update: Business & finance rises to the top; Crypto drifts down.");
B("The **cross-app boost** applies: the bank she read about in Chrome also appeared in a Reel, so it gets × 1.5.");
B("Her **weekday-morning profile** becomes market-heavy; her weekend profile leans toward personal finance and tax.");

H2("8.5 Wednesday morning: what Riya gets back");
table(["Where", "What she sees", "The “because” line"], [
  ["Home-screen widget, 8:30 am", "A Mint analysis of the RBI policy outlook", "“Because you read 3 articles on the repo rate this week”"],
  ["For You, card 2", "An ET piece on this week’s IPO listings", "“Because you watched 4 Reels about IPOs”"],
  ["For You, card 3", "The tax-loss-harvesting Reel she saved, resurfaced", "“You saved this on Tuesday” (spaced resurfacing)"],
  ["For You, card 4", "Indian Express coverage of bank results across the sector", "“Because you read about a bank’s quarterly results”"],
  ["Sunday, weekly insight", "“This week 62 % of your Reel time was markets. Banking is rising; crypto is fading.”", "Built from her own events"],
], [1.3, 2.5, 2]);
P("She taps **Not for me** on a crypto article. Crypto gets −0.6 and she adds a rule, “less crypto”, on the You screen. From tomorrow, crypto disappears from For You, whatever Instagram keeps pushing.");

H2("8.6 Asking ERA");
table(["Riya asks", "What ERA does", "Result"], [
  ["“that reel about grey market premium from last week”", "Time filter (last week) + app (Instagram) + kind (reel) + topic search; the text query is also matched against the frame’s image vector", "The Reel, the creator’s handle, “Tue 10:04 pm”, and an Open in Instagram button"],
  ["“IPO wala reel jo Hindi mein tha”", "Hinglish is matched through the romanised copy of the Hindi text", "The same Reel"],
  ["“what did I read about the repo rate?”", "Retrieves the articles she actually read and writes a short answer only from them, with quotes and links", "A grounded summary of her own reading, not a forecast"],
  ["“what should I buy tomorrow?”", "Recognises it can’t answer from her history and doesn’t give advice", "“I can show what you’ve read about this, but I don’t give investment advice.”"],
], [1.6, 2.4, 1.8]);

H2("8.7 Her Wallet, a tree and a task");
P("In week one Riya also scans her PAN card and her health and car insurance policies, and shares last month’s electricity bill PDF from her email.");
table(["Part", "What happens", "What she sees"], [
  ["Context Wallet", "Overnight, the vault reader reads the four documents; code checks the PAN format and each date’s quote", "Four cards with masked numbers. The car policy’s expiry date is marked “Check” until she taps Right. Coming up: “Health insurance renews by 14 Jan”"],
  ["Context tree", "Her tax-loss-harvesting save, three tax reels and two articles on the new and old tax regimes are unusually close in meaning, so ERA suggests a tree", "A tree “Tax planning this year”. Its reading notes that most of what she saved compares deductions under the two regimes, and lists an open question: “Which regime are you filing under this year?” Every sentence links to the saves behind it; nothing in it is advice"],
  ["Action task", "She types “pay the electricity bill before it’s due”. The pay-a-bill recipe takes the payee and ₹2,340 from the bill card. The safety check passes: same payee as last month, a usual amount", "An approval card; she approves with her fingerprint; her UPI app opens with the details filled in; she enters her PIN. The success result marks the bill paid and goes into the task’s log"],
], [1.1, 2.4, 2.4]);
H2("8.8 Later versions (v2)");
B("**Subscription finder:** recurring payments found in her bills and receipts, each with a “cancel” task.");
B("**Creator map:** shows which finance creators she actually watches and saves, compared with the ones she merely follows.");
B("**Wellbeing:** time per topic, for example “1 h 40 min on market Reels during market hours today”, with an optional gentle nudge.");
B("**Scroll-loop detection:** notices long single-topic loops and mixes in niche, high-quality finds so the feed doesn’t become an echo chamber.");

H2("8.9 Value for an investor");
table(["Without ERA", "With ERA"], [
  ["Useful reels are lost after a day", "Searchable for 90 days; saves kept until deleted"],
  ["Research scattered across apps", "One timeline joining Instagram, Chrome and shares"],
  ["Platform algorithms push hype and crypto", "Her own feedback and rules decide what shows up"],
  ["Same feed morning and night", "Market news before the open, deeper reading at weekends"],
  ["Platforms profile her on their servers", "The profile stays on her phone, and she can see and edit it"],
  ["Policies and bills scattered in email and the gallery", "One sealed vault with due dates, reminders and bill payments she approves"],
], [2.5, 3]);
callout("Guardrails specific to finance", [
  "• ERA is **not an adviser**. It never recommends buying, selling or holding, never gives price targets, and never connects to a broker.",
  "• **Creator content can be promotional.** ERA shows where every item came from, weights ads at × 0.3, and can’t be instructed by a caption (“buy now” is just text).",
  "• **No live market data in v1.** The feed is news articles from a fixed public list, not prices or tips.",
  "• **Money pages are never captured:** broker apps aren’t watched, and banking and trading sites are on the deny-list.",
  "• **Payments are bills, not investments.** The payment recipe hands bill payments to her UPI app; ERA never places orders or moves money to a broker.",
], "BF9000", "FFF8E5");

// =====================================================================================
// 8. ROADMAP
// =====================================================================================
H1("9. Roadmap and current status");
P("Since the plan update of 10 December 2026, the Context Wallet, Context trees and Action tasks are built **before** screen watching.");
table(["Milestone", "Contents", "Done when"], [
  ["M0: Day-0 tests (now)", "Throwaway bench app over USB. Model bake-offs on the real phone, one model at a time (the phone has limited storage). Accessibility battery test, overnight job test, OCR test. **Added:** the 4B vault reader on made-up documents, a ₹1 UPI handoff test (cancelled before the PIN), a made-up tree reading", "All section 6.4 thresholds pass and the assumptions hold, or choices change"],
  ["M1: Skeleton, saves and Context Wallet", "Release signing, install script, USB model delivery with checksums, two processes, encrypted DB, consent screens and log, share → grounded card. Vault cards from scans and shares with checks, masking and fingerprint Show; context lines and keywords; placeholders; Wallet answers in Ask", "A scanned policy becomes a checked vault card, and “when does my car insurance expire?” is answered from it"],
  ["M2: Context trees", "The desktop tree engine ported: dots, evidence joins, branches and links, checked readings while charging, playbooks, suggestions, sharing", "10+ scattered saves on one topic become a tree whose reading cites them"],
  ["M3: Action tasks", "Recipes, the task runner, questions, approvals with fingerprint, reminders, calendar, drafts, in-app browser, UPI handoff with the safety check, outside log, tree → task", "“Pay the electricity bill” goes from the vault card to a payment ready in your UPI app, and the result is logged"],
  ["M4: Watching and imports", "All 8 sources, Instagram and Chrome adapters with golden tests, OCR fallback, frame queue, Seen log, pause switches, deny-list; Instagram and Takeout imports", "A normal day gives a correct Seen log, ≤ 5 % battery, no jank"],
  ["M5: Personalisation", "Interests, taste map, taste model, time-of-day, cross-app boost, feed, For You, spotting intent → trees, life-admin radar, widgets", "The feed visibly reflects the week"],
  ["M6: Ask, You and consent centre", "Full Ask pipeline, visual memory search, You screen, consent centre with withdrawal and erasure, ranker training, resurfacing", "“That reel about X last week” works on real data; withdrawing a purpose deletes its data"],
  ["M7: Two weeks of use", "Daily use, weight and tree-threshold tuning, adapter fixes", "Measured against the success targets"],
], [1.3, 3, 1.9]);
H2("9.1 Where M0 stands (10 December 2026)");
B("**Bench app built:** 23 MB, arm64 only. It probes the device, tests OCR, runs a prototype accessibility reader with a battery log, tests long background jobs, and now has a **UPI handoff test**: it opens a ₹1 payment in the UPI app you pick, you cancel before the PIN, and it records what the app sends back.");
B("**llama.cpp built for Android:** CPU backend, 16 KB-aligned, stripped to 21 MB in total.");
B("**New tests written (M0c):** the vault reader test runs the desktop’s own Wallet code against the phone’s model on 64 made-up documents and grades it exactly as the desktop did; the tree test reads a made-up 14-dot tree with the desktop’s tree engine. Both were checked against a stand-in server on the laptop.");
B("**Storage-aware testing:** each model is downloaded, pushed, tested and deleted one at a time. The 4B vault reader needs about 3 GB free on the phone while it is tested.");
B("**Next step:** connect the phone over USB and run the tests. Nothing has been measured on the phone yet.");
H2("9.2 How success is judged (after two weeks of daily use)");
table(["Measure", "Target"], [
  ["Top-10 For You items you would keep", "≥ 60 %"],
  ["Interest-profile lines you agree with", "≥ 80 %"],
  ["“What was that thing I saw?” questions answered correctly (list of 30)", "≥ 70 %"],
  ["Battery used by ERA per day", "≤ 5 %"],
  ["Accessibility service crashes or disconnections", "0 in a week"],
  ["Vault card fields you mark Right", "≥ 95 % of fields shown without “Check”"],
  ["Tree reading sentences you agree rest on the dots shown", "≥ 80 %"],
  ["Tasks that reach their outcome with ≤ 2 questions asked", "≥ 70 %"],
  ["Payments or irreversible steps done without your approval", "0"],
  ["Vault values found in any prompt, log or export without your request", "0 (checked by a planted fake PAN)"],
], [4, 1.2]);
H2("9.3 Main risks");
table(["Risk", "Likelihood", "Mitigation"], [
  ["An Instagram update breaks the adapter", "High, repeatedly", "Versioned adapters, golden tests, screenshot + OCR fallback"],
  ["Battery or heat from watching", "Medium", "500 ms settling, idle with the screen off, AI only while charging"],
  ["Models too slow or weak in Hindi on a mid-range phone", "Medium", "Measured in M0 with fallbacks ready; real-time work uses no AI"],
  ["Android 16 stops the nightly work early", "Medium", "Resumable jobs, stop-reason logging, daily app use keeps quota high"],
  ["Feeling watched", "Medium", "Seen log, pause switches, “because” lines, no network for personal data"],
  ["Something sensitive gets captured", "Medium", "Deny-list, Incognito and secure-window skipping"],
  ["Android restricts accessibility for sideloaded apps (UPI apps and NPCI asked Google for this in November 2026)", "Medium", "Wallet, trees and tasks are built first and don’t need it; a share-only path keeps them working"],
  ["A wrong field in a vault card", "Medium", "Quote-then-value with code checks, “Check” until confirmed, the 4B reader tested in M0"],
  ["A wrong payment", "Low, but severe", "Approval + fingerprint, the safety check, the PIN always typed by you, “paid” only on a success result"],
  ["Vault values leak into a prompt, log or export", "Low, but severe", "Placeholders everywhere outside the vault, a separate key, a planted-fake-PAN test"],
  ["Tree readings are slow on a phone", "High", "Readings run while charging; a plain reading until then"],
], [2.1, 1.1, 2.6]);
H2("9.4 Decisions for later");
B("A Play Store version that keeps the original share-only rule (no screen reader).");
B("Reel audio understanding (needs a good small Hindi speech model).");
B("More platforms: YouTube first, then Spotify, Reddit and X.");
B("Pairing with the desktop ERA for heavier models; an optional privacy-preserving cloud.");
B("A personal fine-tuned model adapter (LoRA) trained overnight.");
B("**Agentic UPI** (paying within limits you set in advance), once it opens beyond partner pilots.");
B("**DigiLocker pull,** if a route opens for personal apps without registering as an organisation.");
B("The Family Wallet and the subscription finder (v2).");

// =====================================================================================
// 9. GLOSSARY
// =====================================================================================
H1("10. Glossary");
table(["Term", "Meaning"], [
  ["Accessibility service", "An Android feature built to help people with disabilities by reading what is on screen. ERA uses it, limited to Instagram and Chrome, to read captions, titles and URLs"],
  ["adb / USB install", "Android Debug Bridge: a tool that installs apps and copies files from a laptop to a phone over a cable"],
  ["AIDL", "Android’s way for two processes of the same app to call each other"],
  ["Action task", "A job given in one sentence that ERA plans from a recipe and carries out step by step, stopping for your approval before anything irreversible"],
  ["Consent log", "A tamper-evident record on the phone of what you agreed to and when"],
  ["Context pack", "The few Wallet lines a feature needs for one job, chosen within a size limit"],
  ["Context tree", "An aim plus the saves, notes and stories that belong to it, joined by evidence, with a checked reading of what they add up to"],
  ["Context Wallet", "ERA’s encrypted record of you: a profile, compressed context lines with keywords, and a sealed vault of documents and numbers"],
  ["DPDP Act", "India’s Digital Personal Data Protection Act, 2023, and its Rules notified in November 2025"],
  ["Dwell time", "How long an item stayed the main thing on your screen"],
  ["Embedding / vector", "A list of numbers that captures the meaning of text or an image, so similar things can be found even with different words"],
  ["FTS5 / BM25", "SQLite’s full-text search engine and the standard way it ranks keyword matches"],
  ["GGUF / Q4_0", "A file format for AI models, and a compression level (4-bit) that makes them small enough for a phone"],
  ["Grounding", "Making sure every fact an AI writes is backed by a quote that exists in the source"],
  ["Hinglish", "Hindi written in Roman letters, often mixed with English (“IPO wala reel”)"],
  ["In-app browser", "A web view inside ERA, which you can watch, used by tasks to fill web forms; ERA stops before the final button"],
  ["Keystore / StrongBox", "Android’s secure storage for encryption keys; StrongBox is a separate hardware chip"],
  ["llama.cpp / LiteRT-LM", "Programs that run AI models efficiently on a phone’s processor"],
  ["LLM / small language model", "An AI model that reads and writes text. ERA uses small ones (about 1 to 4 billion parameters) that fit on a phone"],
  ["NPU", "A phone chip specialised for AI. ERA doesn’t need it for small models"],
  ["OCR", "Optical character recognition: reading text from an image"],
  ["Placeholder", "A stand-in such as ⟦PAN_1⟧ that models and other features see instead of a real number from the vault"],
  ["Playbook", "One of twelve guides (startup, research, purchase, money…) that shape what a tree reading looks for"],
  ["Prompt injection", "An attempt to control an AI by hiding instructions in content it reads. ERA treats all observed content as data"],
  ["Reciprocal rank fusion", "A simple way to merge several ranked search results into one list"],
  ["Recipe", "A fixed step list for a common job (pay a bill, renew a policy…) whose blanks the model fills and code checks"],
  ["SQLCipher", "An encrypted version of the SQLite database"],
  ["Taste map / taste model", "ERA’s clusters of things you like, and a small model that predicts how much you’d like something new"],
  ["UPI handoff", "ERA opens a standard upi://pay link with payee, amount and note filled in; you finish in your own UPI app with your PIN"],
  ["Vault", "The Wallet’s sealed layer, with its own key, that opens only after a fingerprint or face check"],
  ["Verhoeff check", "The check-digit rule every valid Aadhaar number follows; ERA uses it to reject misread numbers"],
  ["WorkManager", "Android’s system for running background jobs under conditions such as “only while charging”"],
  ["16 KB page alignment", "A technical requirement for native code on newer Android phones; without it the app shows a compatibility warning"],
], [1.5, 4]);

// =====================================================================================
const doc = new Document({
  creator: "ERA project", title: "ERA for Android: Product and System Design", description: "Product, system design and use cases for ERA on Android",
  styles: {
    default: { document: { run: { font: FONT, size: 22 } } },
    paragraphStyles: [
      { id: "Heading1", name: "Heading 1", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { font: FONT, size: 34, bold: true, color: NAVY }, paragraph: { spacing: { before: 0, after: 200 }, keepNext: true, outlineLevel: 0 } },
      { id: "Heading2", name: "Heading 2", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { font: FONT, size: 27, bold: true, color: BLUE }, paragraph: { spacing: { before: 300, after: 120 }, keepNext: true, outlineLevel: 1 } },
      { id: "Heading3", name: "Heading 3", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { font: FONT, size: 23, bold: true, color: TEAL }, paragraph: { spacing: { before: 200, after: 80 }, keepNext: true, outlineLevel: 2 } },
    ],
  },
  numbering: { config: [
    { reference: "bullets", levels: [
      { level: 0, format: LevelFormat.BULLET, text: "•", alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 540, hanging: 270 } } } },
      { level: 1, format: LevelFormat.BULLET, text: "–", alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 1080, hanging: 270 } } } }] },
    { reference: "steps", levels: [
      { level: 0, format: LevelFormat.DECIMAL, text: "%1.", alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 540, hanging: 330 } } } }] },
  ] },
  sections: [{
    properties: { titlePage: true, page: { margin: { top: 1440, bottom: 1300, left: 1440, right: 1440 } } },
    headers: {
      first: new Header({ children: [new Paragraph({ children: [] })] }),
      default: new Header({ children: [new Paragraph({ alignment: AlignmentType.RIGHT, border: { bottom: { style: BorderStyle.SINGLE, size: 4, color: "BFBFBF", space: 4 } },
        children: [new TextRun({ text: "ERA for Android · Product and System Design", size: 17, color: GREY })] })] }),
    },
    footers: {
      first: new Footer({ children: [new Paragraph({ children: [] })] }),
      default: new Footer({ children: [new Paragraph({ alignment: AlignmentType.CENTER,
        children: [new TextRun({ children: ["Page ", PageNumber.CURRENT, " of ", PageNumber.TOTAL_PAGES], size: 17, color: GREY })] })] }),
    },
    children: body,
  }],
});
Packer.toBuffer(doc).then((buf) => { fs.writeFileSync(OUT, buf); console.log("wrote", OUT, buf.length); });
