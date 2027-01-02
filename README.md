# MUD Reimagined

## Roadmap & Planning

- **Roadmap (Google Sheet):** [MUD: Reimagined - Roadmap](https://docs.google.com/spreadsheets/d/1KPvBHo6i6sMATp4a-6wqSk3LbdUI6Vd4-hH-cZTtkeE/edit)
- **Spreadsheet ID:** `1KPvBHo6i6sMATp4a-6wqSk3LbdUI6Vd4-hH-cZTtkeE`
- Reference this sheet before planning or building features to check status (`Built`, `In Progress`, `Planned`, `Not Started`, `Deferred`) and update it as features are completed.

## Directory Layout

- `Client/` — Godot 4 (C# / .NET) native desktop game client (`.exe` / `.dmg`).
- `Server/` — Kotlin (Ktor + Koin + Gradle) game server & WebSocket API.
- `proto/` — Shared Protocol Buffer (`.proto`) schemas generating Kotlin & C# wire types.
- `content/` — Local game content and reference database files (large `.mdb`/`.mdf` binaries are git-ignored).
- `tools/` — Developer utilities, including `tools/generate_item_art.py` for free local painterly item art generation.

## Painterly Art Generation Pipeline (Local ComfyUI — Free)

All 2D painterly item art is generated **locally for free** using **ComfyUI** (`C:\tools\ComfyUI`, AMD ROCm PyTorch) + `DreamShaperXL_Turbo_v2_1.safetensors` instead of quota-capped cloud generators. Every item in PostgreSQL `content.items` gets its own unique 1-to-1 `256x256` transparent PNG (`Client/assets/art/items/item_<id>.png`) generated from its database name and description.

1. Start local ComfyUI (use `--cuda-device 1` on systems with an integrated iGPU on device 0 so it runs on the discrete RX 9070 XT):
   ```powershell
   C:\tools\ComfyUI\.venv\Scripts\python.exe C:\tools\ComfyUI\main.py --cuda-device 1 --use-pytorch-cross-attention
   ```
2. Run the resumable Postgres-to-PNG batch generator:
   ```powershell
   C:\tools\ComfyUI\.venv\Scripts\python.exe tools\generate_item_art.py
   ```
   Useful flags: `--limit 20` (test batch), `--ids 9,12,13` (specific item IDs), `--overwrite` (regenerate existing), `--include-non-gettable` (also generate signs/fixtures). Generated mappings are written automatically to `Client/src/features/ui/ItemArtResolver.Generated.cs`.

## Local PostgreSQL Database

- **Host:** `localhost:5432`
- **Database:** `mud_reimagined`
- **Schemas:**
  - `content` — Core game data (`rooms`, `roomexits`, `items`, `monsters`, `spells`, `shops`, etc.)
  - `import` — Raw imported reference tables
  - `state` — Live world and player state (`players`, `mobs`, `items`, `rooms`, `shops`, etc.)
