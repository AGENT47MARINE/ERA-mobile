# Proposal R8: automations and on-phone agents in v1

Status: **adopted 13 Dec 2026.** Now in PLAN.md (decisions R8.1–R8.6, §8E, build step M6A) and SYSTEM-DESIGN.md
(F15, schema v3 tables, §3.6). Those documents win where they differ from this draft. Source: the laptop's
`docs/techniques/agents-and-automations.md`.

## What moves into v1

| Laptop piece | On the phone | Why |
|---|---|---|
| Automations: trigger + action, your words kept beside them | **Yes** | The core of "replicate the laptop" |
| Triggers: time, save, Wallet date, new file | **Yes**, all four | All can be seen on the phone |
| Trigger: market move | **No** | Needs live prices: the app has no internet permission |
| Actions: notify, remind, brief, run an agent, file a save into a folder | **Yes** | All on the phone |
| Action: research a public question | **No** | Needs the cloud model |
| Agents: morning brief, evening and weekly digests, save follow-ups, Wallet watch, learning queue | **Yes** | They read only your own data |
| Agents: markets, news radar, niche finds, spot finder, opportunity scout | **No** | They need the public news and market digest from the cloud |
| Booking helper | **Later** | Fits with action tasks (M3); it only opens a search in your browser |
| Tool-maker (cloud-written parsers) | **No** | Needs the cloud |

## How it works on the phone (R8.1–R8.6)

- **R8.1 Plain words to a job.** "Every weekday at 9, brief me", typed in Ask or in Tasks → Automations. Rules read
  the time, days and action first; the text model (LFM2.5-1.2B) fills only a name or a message the rules can't
  read; where they disagree on structure, the rules win. You see the job in plain words and tap Save.
- **R8.2 Bounded and signed.** Every field is rebuilt from known values (names 60 characters, messages 200, days
  0–365, a one-off date at most two years ahead). The job's fixed fields are signed with a Keystore HMAC key
  (`era.jobs`); a job changed outside the app is shown as "not signed on this phone" and never runs. Saving a job
  needs your fingerprint or PIN.
- **R8.3 When things fire.** A time job uses an inexact alarm (within about 10 minutes, no special permission) and
  WorkManager as a back-up; up to two hours late it still runs and says the phone was asleep; later than that it
  is recorded as missed. A save job runs seconds after a save is read. A Wallet job checks every few hours between
  08:00 and 21:00. A new-file job watches only folders you pick with the system folder picker (for example
  Download), scanned when the phone is charging and when ERA opens.
- **R8.4 Exactly once.** Each fire has a key (`time:<minute>`, `save:<id>`, `wallet:<card>:<date>`,
  `file:<hash of name, size, time>`) claimed in a table before anything runs, so a restart or a late wake-up
  never runs it twice.
- **R8.5 Interruptions are rationed.** What ERA notices on its own (the brief's summary, a Wallet date, a file job)
  waits and goes out at most three times a day, at 09:00, 13:00 and 19:00, built from typed fields only, never
  from a file's text. What you asked for (reminders, your own jobs) arrives at once; one save job notifies at
  most 20 times a day.
- **R8.6 Rule of Two.** A job may combine at most two of: untrusted input (every trigger), reading your other
  private data (brief, agents), acting outside the phone. A new-file job can only notify or remind.

## Agents on the phone

| Agent | Runs | What it writes |
|---|---|---|
| Morning brief | 07:15, caught up until 11:00 | Today's reminders and Wallet dates, saves of the last day and a half, one next step (a fixed rule). Written by the text model from those facts only; rules when no model is pushed |
| Evening and weekly digest | 19:30; Sundays 18:00 | The day's or week's saves, Wallet dates and context changes |
| Save follow-ups | Seconds after a save | A next step: a reminder for a dated save, a shopping list for a recipe, an "Open in Maps" for a place |
| Wallet watch | 08:00, until 21:00 | Expiries and dues in the next 60 days |
| Learning queue | Saturdays 10:00 | Saves to learn from the last 45 days, with a nudge |

Each writes a card on For You; none of them pays, books, sends a message or deletes anything.

## Data (schema v3)

`automations(id, request, name, trigger_json, action_json, signature, enabled, created)`,
`automation_fires(job_id, fire_key, ts, outcome, UNIQUE(job_id, fire_key))`,
`notify_queue(id, kind, template, fields_json, created, delivered)`, `agent_cards(key, agent, title, body_json,
priority, created, expires)`. Erased with a new consent purpose "Automations" (off by default, like every purpose).

## Where it goes in the build order

After M6 (full Ask), as **M6A**, because the brief and the follow-ups need saves, the Wallet, trees and the text
model to be in place. Done when: "every weekday at 9, brief me" makes a signed job that fires once at 09:00 for a
week, survives a restart without firing twice, and a planted job edited outside the app never runs.
