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

## Local PostgreSQL Database

- **Host:** `localhost:5432`
- **Database:** `mud_reimagined`
- **Schemas:**
  - `content` — Core game data (`rooms`, `roomexits`, `items`, `monsters`, `spells`, `shops`, etc.)
  - `import` — Raw imported reference tables
  - `state` — Live world and player state (`players`, `mobs`, `items`, `rooms`, `shops`, etc.)
