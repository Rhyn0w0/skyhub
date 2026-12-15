<img src="assets/icon-256.png" width="64" height="64" alt="SkyHub icon">

# SkyHub

A unified settings hub, global fuzzy search, and drag-and-drop HUD canvas for popular **Hypixel SkyBlock** mods.

## Features

- **Unified Settings Hub & Global Fuzzy Search (`\`, `/skyhub`, or `/skyhub config`)**
  - Activity sidebar with **recursive collapsible sections**, grouped setting cards, and a bundled **`Default`** layout organized by SkyBlock activity across all installed mods.
  - Pick a mod from the **SkyHub** dropdown to browse its native categories. Press Tab to edit that mod’s HUDs, then Tab again to return.
  - Start typing to search settings. Try `odin term`, `sh farm`, or `pwdr`. Use `@odin solver` or `@sh garden` to limit matches to one mod. Search recognizes short initials, plural forms, and common typos.
  - Search for HUD widgets alongside settings. Try `pet hud`, `active pet name and level`, or `@stella pet display`. Click **Open HUD** or press Enter on a HUD result to select it in the editor. Opening a widget leaves its visibility and position unchanged.
  - Edit results directly, or click a result’s path to open its section alongside related controls. Use ↑/↓ to select a result and Enter to locate it. Ctrl/Cmd+F selects the query and Escape clears it.
  - Inline live controls (boolean toggles, numeric sliders + step buttons, enum cyclers, inline string editing, color swatches, reset-to-default).
- **Unified Drag-and-Drop HUD Canvas (`]` or `/skyhub hud`)**
  - Manage HUD positions and scales across **SkyHanni**, **Skyblocker**, **Odin**, **SkyOcean**, **CustomScoreboard**, and **Stella** on one shared canvas. Moving CustomScoreboard switches both alignment settings to Free Move.
  - Filter widgets cleanly using composable **Mod**, **Type**, and **Visibility** (`All HUDs` / `Active` / `Disabled`) dropdowns.
  - Type to filter the list and preview together. Drag any result onto the canvas, or press Enter to select the first visible match. Escape clears your search. **Hide list** gives you a larger preview.
  - Drag corner handles to resize smoothly, drag widgets with snap-to-edge / snap-to-center / snap-to-widget guides (hold `Shift` to bypass snapping), nudge with arrow keys (`Shift` + arrows for 5px), and right-click to toggle ON/OFF.
  - Hover the `?` toolbar button anytime for a quick controls reference.
- **SkyHub Preferences (hub footer, `/skyhub settings` or ModMenu)**
  - Choose a menu layout, open the menus folder, or change HUD snapping. **Manage mods** controls which mods appear in SkyHub. Star a mod to pin it in the hub and HUD list.
- **Custom JSONC Menu Layouts (`config/skyhub/menus/`) & [Live Web Editor](https://rhyn0w0.github.io/skyhub/)**
  - Drop custom `.json` / `.jsonc` menu files (with `//` comments & trailing commas supported) into `config/skyhub/menus/` and select them in `/skyhub settings` — hot-reloadable in-game via the Reload button or `/skyhub reload`.
  - Try the **[Interactive Menu Preview & Config Editor](https://rhyn0w0.github.io/skyhub/)** in your browser (also supports loading your own `/skyhub dump` `menu-tree.json`) to edit, validate, and download a ready-to-drop `.jsonc` menu file.
  - Modules placed in `"Hidden"` are excluded from the main menu and default search; any unplaced modules, stale paths for installed mods, or failed adapters automatically appear in a **`Warnings`** tab.
- **No Duplicate Storage**
  - Every edit writes directly to the owning mod's live config object and invokes its native save hook so native menus and config pack backups (like PackCore) stay in sync.
- **Drop-In Crash-Proof Adapter Isolation**
  - Works in any Fabric `26.2` SkyBlock mod folder (no modpack required). Every adapter checks `FabricLoader.isModLoaded(...)` and runs inside an isolated `try/catch` boundary — if any mod updates or changes internals, that adapter disables cleanly and falls back to a one-click **Native Menu** / **Native HUD** button.

## Adapter Coverage (MC 26.2)

| Tier | Adapter | Covered Mods |
| --- | --- | --- |
| Tier 1 (Framework) | **ResourcefulConfig** | SkyOcean, CustomScoreboard, SkyBlockPv, Feesh |
| Tier 1 (Framework) | **MidnightLib** | PackCore, SkyBlock Enhancements, SkyRecipes, Enhanced Chat, Enhanced Storage, Enhanced Sound Control, ScaleMe, MarketGuard |
| Tier 1 (Framework) | **MoulConfig** | SkyHanni (and any MoulConfig-based mod) |
| Tier 1 (Framework) | **Dandelion / YACL** | Skyblocker |
| Tier 1 (Framework HUD) | **Meowdding Overlays** | SkyOcean & CustomScoreboard HUD overlays |
| Tier 2 (Mod-Specific) | **SkyHanni / Skyblocker / Odin / Stella / SBO** | Live settings + native HUD position/scale registries |
| Tier 3 (Fallback) | **ModMenu & Native Commands** | Most remaining mods |

## Custom Menu Format (`config/skyhub/menus/*.jsonc`)

```jsonc
{
  "name": "My Pack",
  "Dungeons": [
    "skyhanni.dungeon.spirit_leap",            // collapsible card with default name
    {
      "Device Solvers": [
        "skyblocker.dungeons.devices.*",       // trailing .* unwraps settings inline
        { "Odin Simon Says": "odin.boss.simon_says" }, // custom card label
      ]
    }
  ],
  "Hidden": [
    "skyocean.gambling"                        // hidden from SkyHub menu & default search
  ]
}
```

## Controls & Commands

- `\` (Backslash) — Open SkyHub Settings Hub (rebindable under Controls → SkyHub)
- `]` (Right Bracket) — Open Unified HUD Canvas
- `Tab` — Switch between Settings Hub and Unified HUD Canvas
- `/skyhub`, `/skyhub config`, or `/shhub` — Open Settings Hub
- `/skyhub hud` — Open Unified HUD Canvas
- `/skyhub settings` — Open SkyHub's own mod settings (also via ModMenu)
- `/skyhub mods` — Open SkyHub Mods to toggle and favorite individual mods
- `/skyhub module <path> <section> [subsection]` — Place or move a module path into any section/subsection (e.g. `/skyhub module skyrise.dungeons.* Dungeons Easy-Terminals`, plus `hide`, `remove`, `list`, `reset`)
- `/skyhub reload` — Re-index all live mod registries & custom menus
- `/skyhub dump` — Dump evaluated menu tree (`menu-tree.txt` & `menu-tree.json`) to `config/skyhub/debug/`
