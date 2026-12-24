# MUD Reimagined

## Directory Layout

- `content/` — Local game content and reference database files (large `.mdb`/`.mdf` binaries are git-ignored).
- `source/` — Application source code.

## Local PostgreSQL Database

- **Host:** `localhost:5432`
- **Database:** `mud_reimagined`
- **Schemas:**
  - `content` — Core game data (`rooms`, `roomexits`, `items`, `monsters`, `spells`, `shops`, etc.)
  - `import` — Raw imported reference tables
  - `state` — Live world and player state (`players`, `mobs`, `items`, `rooms`, `shops`, etc.)
