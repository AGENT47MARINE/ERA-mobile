# ERA design system: Mono sunset (locked 15 Dec 2026)

The look of the whole Android app. The user chose it on 15 Dec 2026 from 12 Y2K directions and approved the final
mockup ([design/mono-sunset-mockup.html](design/mono-sunset-mockup.html), open it in a browser and use the
LIGHT / DARK switch). **This design is locked:** new screens follow it; changing it is a decision for the user.

## Intent

Stylish but simple, for a young audience: a Y2K feel (blocky and outline lettering, sparkles, a cyber grid, a
racing-style bar) on a calm black-and-white base, so the app stays easy to read and use every day. Colour is rare and
means something: the sunset gradient marks the one thing on a screen that matters most.

**Rules the user set:** no round or oval boxes, anywhere; sharp and a bit unique; the background pattern only just
visible (10–15%); light and dark modes.

## Colour

| Token | Light | Dark | Used for |
|---|---|---|---|
| `bg` | `#FFFFFF` | `#0B0B0D` | screen background |
| `fg` | `#0E0E0E` | `#F4F4F4` | text, outlines, solid buttons, tags |
| `muted` | `#6B6B6B` | `#8D8D96` | secondary text |
| `card` | `#FFFFFF` | `#121215` | box fill |
| `line` | `#0E0E0E` | `#3A3A42` | box outlines, dividers |
| `soft` | `#F3F3F3` | `#18181C` | input fill |
| `pink` | `#FF7A9C` | `#FF7A9C` | current tab, offset shadow, small accents |
| `error` | `#D6002A` | `#FF5A6E` | errors and deletes |
| `bar` | `#0E0E0E` | `#000000` | bottom bar (always dark) |

**Sunset gradient** (left to right): `#FFB38A → #FF7A9C → #C58BFF`. Only for: the hero box's left edge, the main
button on a screen, the answer box, the line on top of the bottom bar, the current tab's underline, the scan chip
outline. At most one gradient-filled button per screen.

## Type

| Role | Font | Notes |
|---|---|---|
| Greeting / screen titles | **Bungee** (OFL) | uppercase; second word may use **Bungee Outline** |
| Section labels, tags, buttons, bottom bar | **Audiowide** (OFL) | uppercase, letter-spaced |
| Everything else (body, box titles, inputs) | phone's own sans (Roboto) | keeps the APK small and text readable |

The three font files are bundled in `app/src/main/res/font` (383 KB together, from github.com/google/fonts, SIL
Open Font License 1.1; see third_party/README.md). Nothing is downloaded at run time.

## Shape

- **Every box is square-cornered.** No rounded corners, pills, circles or ovals: cards, inputs, chips, tags,
  dialogs, buttons, switches, the scan chip, the profile button.
- Allowed variations: a **cut corner** (dialogs' top-right, the scan chip's bottom-right), a **slant** (buttons and
  the Ask field lean −6° to −10°), a **corner bracket** (top-right of boxes).
- Outlines are 2 dp, in `line`.

## Components

- **Box (card):** `card` fill, 2 dp `line` outline, a 6 dp solid `fg` bar down the left edge, a small corner bracket
  top-right. **Hero box:** the left bar is the sunset gradient and it casts a 4 dp `pink` offset shadow (no blur).
- **Tag:** small Audiowide uppercase text, `bg` on `fg`, square.
- **Section label:** Audiowide uppercase, letter-spaced, followed by a 2 dp line to the right edge.
- **Buttons:** square, Audiowide uppercase. Main = sunset gradient with a dark outline; solid = `fg` fill; outline =
  2 dp `line`; text button = Audiowide, no box.
- **Switch:** a square track with a square knob; on = `fg` track and gradient knob edge.
- **Input:** `soft` fill, 2 dp outline, square.
- **Bottom bar (racing):** always dark, Audiowide uppercase labels under square line icons, a 3 dp sunset line on
  top, the current tab in `pink` with a short gradient underline.
- **Header:** the screen title in Bungee; a square profile button (You) top-right; a square back button on You.
- **Greeting (For You):** "HEY" over "THERE" in outline, a pink sparkle beside it, a line under it.
- **Scan chip** (over other apps): a 46 dp black square with the bottom-right corner cut, a scan icon and "ERA",
  and a pink offset shadow.
- **Background:** the sunset wash, a perspective floor grid fading out towards the top, and fine scan lines, drawn
  together at about 13% (the user asked for 10–15%), behind every screen.

## Light and dark

The app follows the phone's setting. You → Appearance can force Light or Dark; the choice is kept on the phone.

## Scope of this pass (built 15 Dec 2026)

All screens in the app (Setup, For You, Ask, Wallet, Trees, Tasks, You and its sections, Automations, Backup, the
scan sheet, ERA's browser, the task browser) use these tokens and components. Home-screen widgets keep their own
simple style for now.
