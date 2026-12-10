# Big maps

How the architecture map stays usable on repos with 500 to 1,000+ classes, and how it was measured.

## What changed

- **Edges fade with `stroke-opacity`, not `opacity`.** Opacity on an SVG path makes the browser composite each
  edge on its own; with 600+ edges that alone held panning at about 20 fps.
- **Crowded layers open grouped by package** once a map has more than 150 classes: any layer with more than 40
  classes shows one box per package (packages with fewer than 3 classes keep their classes). Edges between boxes
  are merged and drawn thicker when they stand for several. Click a box to open it; each layer has
  *Show every class* / *Group by package* and *Collapse* / *Expand*.
- **Only what is on screen is drawn** when more than 300 boxes are shown. Exporting a PNG draws everything for the
  picture and then goes back.
- **Far out, nodes drop their text** (below 45% zoom names can't be read anyway), which is much cheaper to paint.
- **Search goes to packages too.** ⌘K or `/` finds a class, a package or an endpoint. A class inside a closed
  package (picked from search, an endpoint or a finding) opens its package; a package opens and the map zooms to it.
- **The print report is only built while printing.** It holds every endpoint and finding: 4,000 elements on shopizer.

## Measurements

Headless Chromium at 1440×900 with no GPU, CPU slowed down 2× to stand in for an ordinary laptop. Panning is 60
scroll steps; "blocked" is the total time of long tasks during them. Script: a Playwright run that opens the
Architecture tab, turns on *DTOs and helpers*, and scrolls.

| Repo | Classes on the map | Before | Now, grouped (default) | Now, every class shown |
|---|---:|---|---|---|
| halo | 992 | 21 fps, 1.5 s blocked | 49 fps, 0 s blocked | 44 fps, 0.3 s blocked |
| shopizer | 1,170 | 18 fps, 2.7 s blocked | 40 fps, 0.6 s blocked | 44 fps, 0.5 s blocked |
| mall | 240 | 41 fps | 60 fps | 56 fps |

Without the 2× slowdown halo pans at 60 fps and shopizer at 48–55 fps, and the grouped halo map opens in about
a quarter of a second. A real laptop draws with its GPU, so these numbers are the pessimistic side.
