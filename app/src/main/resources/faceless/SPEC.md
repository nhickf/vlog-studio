# Episode spec — `episodes/epNN-<slug>.json`

One JSON file per episode. `python3 pipeline/make.py check <file>` validates it; `voice` refuses to run until it passes.
A complete, real example: `episodes/ep01-crowdstrike.json`.

## Target
English, US audience, 1080×1920, **45–60 s**. That is **110–150 spoken words** at the default speed (1.15).
`voice` prints the real length; over 60 s → cut words, don't speed up.

## Top level

| key | type | rules |
|---|---|---|
| `episode` | int | highest number in `published.md` + 1 |
| `topic` | string | short name, shown top-right and used in the file name (`CrowdStrike`) |
| `title` | string | ≤ 100 chars, ends with ` #shorts`; a number in it must be backed by a claim |
| `description` | string | 2–3 sentences, then `Sources:` with **every** source URL from `sources`, then 3–5 hashtags |
| `tags` | string[] | 5–10 search terms, include `shorts` |
| `sources` | object | id → `{outlet, title, url, date}`; **at least 3**; primary sources (company reports, filings, court/regulator documents) first, then major outlets |
| `claims` | object | id → `{claim, sources: [source ids]}`; one factual statement each, worded as the source says it |
| `scenes` | array | the script beats, in order (below) |
| `next` | object | optional end-card teaser `{title, subtitle}`; no unsourced numbers |
| `speed`, `voice` | optional | narration speed (default 1.15), Kokoro voice (default `am_michael`) |

## Scenes = script beats
Order: `hook` → `rise` → `secret` → `crack` → `collapse` → `lesson` (beats may be merged; `hook` must be first).

| key | rules |
|---|---|
| `beat` | one of the six above |
| `chapter` | label shown top-left (`The Bug`); `""` for the hook |
| `backdrop` | animated background: a name, or `[{"name": "fire", "until": 2}, {"name": "courtroom", "at": 2}]` to switch mid-scene |
| `lines` | 1–4 spoken lines; each becomes word-timed captions |
| `elements` | on-screen text and graphics, each timed to a line |

### Lines
`{"text": "8.5 million computers crashed.", "say": "Eight point five million computers crashed.", "claims": ["devices"]}`
- `text` is what the captions show; `say` (optional) is what the voice reads, for numbers, symbols and names the voice
  gets wrong. Keep the words in the same order so captions stay in sync.
- **Any line with a number** (digits, or words like twenty, million, percent) must list `claims`. `check` enforces it.
- A plain string is allowed for lines with no facts (`"The lesson for every builder:"`).

### Hook rules
Open on the most surprising sourced fact, not on background. ≤ 3 short lines, ≤ 20 words. No "In this video".

### Lesson rules
A builder's or developer's takeaway in one sentence, shown as a short Kotlin-style snippet in a `terminal` element. It is
opinion, so it carries no claims, but it must not state new facts.

## Backdrops
`city` (rise, hype) · `trading` (markets, money) · `servers` (outages, data, breaches) · `crowd` (users, customers, bank runs)
· `courtroom` (trials, regulators) · `fire` (collapse) · `money` (costs, valuations) · `lab` (health, hardware R&D)
· `code` (software, bugs, lessons) · `newsroom` (investigations, leaks). Optional `opacity` (default 0.5).
Never the same backdrop in two scenes in a row.

## Elements (on-screen text)
Common keys: `at` = line index it appears on (default 0), `delay` = seconds after that line starts, `until` = line index it
fades out on, `y` = vertical centre, `x` = horizontal centre (default 540), `color` = white | red | gray | green,
`claims` = claim ids (**required when the element shows a digit**, except `terminal`).

Layout: the visual zone is y 360–1250. Captions sit at y ≈ 1440; keep elements above 1250. Platform UI covers y < 220
and y > 1500. At most ~3 elements visible at once; use `until` to clear before the next group arrives.

| type | keys |
|---|---|
| `text` | `text`, `size` (90), `weight` Black/Bold/Medium, `maxw` (940) |
| `counter` | `to`, `from` (0), `prefix`, `suffix`, `decimals`, `size` (104), `label`, `duration` |
| `stamp` | `text`, `size` (88), `angle` (-10): rotated red rubber stamp |
| `strike` | `width` (800): red line through text at `y` |
| `cross` | `size` (120): red X |
| `icon` | `name`: drop, person, people (`count`, `highlight`), servers, phone, warning, coin (`symbol`), lock, chip (`label`), device (`screen`, `label`, `blink`); `scale` |
| `pills` | `items` (≤ 12 short labels), `radius` (300) |
| `chart` | `points` [[x 0–1, y 0–1]…], `xlabels` [[x, "2014"]], `callouts` [{text, at, delay, x, y}], `complete_at`, `top`, `bottom` |
| `card` | `kicker`, `headline` (≤ 2 short lines): newspaper-style card. **Never present invented text as a real outlet's headline.** |
| `terminal` | `filename`, `lines` [[line_index, "code"]…] (≤ 31 characters per code line), `highlight` (substrings drawn red), `top`, `bottom` |
| `list` | `items` [{text, at, delay}], `size` (48), `gap` (110) |

## Editorial rules
- Facts only from `sources`; if sources disagree, use the more conservative number and say "about".
- Anything not settled in court is "alleged". Skip topics whose facts are still being fought over in court.
- Name people only as the sources do. No photos, likenesses or logos: everything on screen is drawn.
