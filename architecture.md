# MUD: Reimagined — Architecture Guide

> **For Building Agents:** Read this document before planning or implementing any feature. Also check the [MUD: Reimagined - Roadmap](https://docs.google.com/spreadsheets/d/1KPvBHo6i6sMATp4a-6wqSk3LbdUI6Vd4-hH-cZTtkeE/edit) (Spreadsheet ID: `1KPvBHo6i6sMATp4a-6wqSk3LbdUI6Vd4-hH-cZTtkeE`) to see what has already been built and update feature status as work progresses.

---

## 1. Tech Stack

| Layer | Technology |
| --- | --- |
| **Server** | Kotlin (Ktor + Gradle Kotlin DSL + Koin DI) |
| **Client** | Godot 4 (C# / .NET) — downloadable native desktop client (`.exe` for Windows, `.dmg` for macOS) |
| **3D Assets** | Blender (`.blend` / `.glb` / `.gltf`) |
| **2D Painterly Art** | Local ComfyUI (`C:\tools\ComfyUI`, AMD ROCm / CUDA) + `DreamShaperXL_Turbo_v2_1.safetensors` via `tools/generate_item_art.py` (free, unlimited local generation) |
| **Real-Time Transport** | WebSockets (`wss://` / `ws://`) + HTTP/REST where appropriate |
| **Wire Serialization** | Protocol Buffers (Protobuf) — shared `.proto` schemas generating Kotlin & C# classes |
| **Database** | PostgreSQL (`mud_reimagined_test` for all development; `mud_reimagined_prod` for production) |

---

## 2. Repository & Folder Structure

At the root of the repository, application code is split into top-level `Client/`, `Server/`, and `proto/` directories:

```text
mud_reimagined/
├── proto/                   # Shared Protocol Buffer (.proto) schemas (generates Kotlin & C# types)
│   └── envelope.proto       # Abstract event envelope & core transport messages
├── Client/                  # Godot 4 (C# / .NET) native desktop client (.exe / .dmg)
│   ├── assets/              # 3D models (Blender .blend/.glb), textures, materials, audio
│   └── src/
│       ├── shared/          # Minimal cross-cutting primitives (WebSocket client, event bus, DI, UI/3D primitives)
│       └── features/        # Folder-by-feature modules (co-located .cs scripts & .tscn scenes)
│           └── authentication/
│               └── login/   # Everything specific to login lives here
├── Server/                  # Kotlin (Ktor + Koin) game server & API
│   └── src/main/kotlin/com/mudreimagined/
│       ├── shared/          # Minimal cross-cutting primitives (DI wiring, message bus, DB connection, WebSocket transport)
│       └── features/        # Folder-by-feature modules
│           └── authentication/
│               └── login/   # Transport, Service, Repository, and models specific to login
├── content/                 # Local game content & reference database files
├── Database/                # Versioned PostgreSQL SQL migrations (V001__*.sql, ...)
│   └── migrations/
├── architecture.md          # This document
└── README.md                # Repo overview & roadmap link
```

### Folder-by-Feature Convention
Both `Client/` and `Server/` **must** follow a **folder-by-feature** organization:
- Co-locate everything related to a domain feature inside its feature folder rather than splitting the entire codebase into global `controllers/`, `services/`, and `repositories/` directories.
- Nest sub-features inside their parent domain folder. For example, all authentication code belongs under `authentication/`, and anything specific to logging in belongs under `authentication/login/`.
- Keep `shared/` strictly limited to truly cross-cutting infrastructure (e.g., DI container setup, abstract message bus interfaces, database client configuration, common UI primitives). Do not dump feature logic into `shared/`.

---

## 3. Core Engineering Principles

1. **Dependency Injection (DI) Everywhere**
   - Wire classes and components through Dependency Injection (constructor injection).
   - **NEVER** instantiate dependencies directly inside a class constructor (no `new` / direct constructor calls for collaborators inside constructors).
   - Depend on abstractions/interfaces where boundaries exist (e.g., services depending on repository interfaces or message bus interfaces) to keep components testable and decoupled.

2. **No Circular Dependencies**
   - Maintain a strict directed acyclic dependency graph across features and layers.
   - If Feature A and Feature B need to react to each other, decouple them via the **Message Bus** (publish/subscribe events) or extract a shared contract/interface rather than creating a direct cycle.

3. **Prefer Composition Over Inheritance**
   - Build complex behavior by composing small, focused collaborators and interfaces rather than deep inheritance hierarchies.
   - Avoid base classes that accumulate unrelated shared state or behavior.

4. **No Magic Numbers**
   - **NEVER** use raw magic numbers (or unexplained literal values) in code.
   - Always assign meaningful, descriptive names using constants, `const`/`companion object` values (Kotlin), `const`/`static readonly` fields (C#), or enums where appropriate so that any human reading the code can immediately understand the intent.

5. **Header-First Comments & Readable Complexity**
   - Document functions and methods with **header comments** (e.g., KDoc `/** ... */` in Kotlin, XML doc comments `/// ...` in C#) that clearly describe what the function does, its parameters, and what it returns.
   - Avoid cluttering straightforward function bodies with redundant line-by-line comments.
   - Add targeted **in-body comments** when logic grows more complex—such as tricky loops, deeply nested conditionals, or non-obvious edge cases—to help human readers follow the flow.

6. **Test Coverage & Maintaining Existing Tests**
   - All newly added code **must** include unit test coverage covering core behavior as well as important edge cases and error paths.
   - **Mocking Database Calls:** For code that interacts with the database, mock the database/repository layer (enabled by DI) and supply fake/in-memory test data so tests stay fast, deterministic, and independent of a live PostgreSQL instance.
   - **Respecting Failing Tests:** When updating core logic intentionally changes expected behavior, updating the directly affected existing tests to match the new specification is appropriate. However, if **unrelated tests** start failing, treat that as a real warning sign—investigate whether your change accidentally introduced a regression before touching those tests. Never blindly modify or silence failing tests to force a green build.

---

## 4. Server Layered Architecture (Service-Oriented)

Within each feature on the `Server/`, enforce a strict unidirectional flow:

```text
Incoming Request / Event
   │
   ▼
[Transport Layer]   (HTTP controllers / REST endpoints / Socket message handlers)
   │  - Parses, validates, and authenticates incoming payloads
   │  - Contains NO business logic and NO direct DB calls
   ▼
[Service Layer]     (Domain services)
   │  - Owns business rules, game logic, and workflow orchestration
   │  - Publishes/subscribes to domain events on the Message Bus
   │  - Calls Repository interfaces for persistence
   ▼
[Repository Layer]  (Data access classes)
   │  - Sole owner of PostgreSQL queries and data mapping
   ▼
[PostgreSQL]        (mud_reimagined_test / mud_reimagined_prod)
```

- Transport handlers **only** call Services.
- Services **only** call Repositories (and other non-cyclic Services / Message Bus abstractions).
- Repositories **only** talk to the database and return domain models/DTOs—never transport or HTTP/socket concerns.

---

## 5. Database Architecture (PostgreSQL)

### Environments
- **`mud_reimagined`** (or `mud_reimagined_test` via `DB_NAME`) — Primary local database for **all development and testing work**.
- **`mud_reimagined_prod`** — Production database. Never target `prod` during local development.

### Schemas
- `content` — Core static game reference data (`rooms`, `room_exits`, `items`, `monsters`, `spells` [casted player/mob spells only], `abilities` [non-casted item/monster/room/combat abilities], `messages_combat`, `messages_monsters`, `messages_spells`, `messages_items`, `messages_system`, `shops`, `character_races`, `character_classes`, and their normalized child tables).
- `import` — Raw imported reference tables (read-only staging from legacy `.mdb` exports; never queried by runtime services).
- `state` — Live account, character, world, and session state (`accounts`, `account_sessions`, `players`, `mobs`, `items`, `rooms`, `shops`, and their normalized child tables).

### Schema Design & Normalization Rules (Required for All New Tables)
Every new or modified table in both `content` and `state` **must** follow these rules:

1. **Third Normal Form (3NF) & Lean Core Entities**
   - Keep core entity tables (`state.players`, `content.items`, `content.monsters`, `content.spells`, `content.shops`, etc.) focused strictly on the entity's immutable identity and core scalar state.
   - Eliminate transitive dependencies and duplicated attributes across tables.

2. **Extensible Key-Value / Tall Child Tables Over Wide Columns**
   - **NEVER** add a new column to a core table every time a new setting, characteristic, stat, or currency is introduced.
   - Model open-ended or extensible attributes as **rows in a dedicated child table** keyed by `(entity_id, attribute_key)`:
     - `state.player_settings` (`player_id`, `setting_key`, `setting_value`, `value_type`) — adding a new player setting is an `INSERT`, never an `ALTER TABLE`.
     - `state.player_stats` (`player_id`, `stat_key`, `base_value`) and `content.character_race_stat_bounds` (`race_id`, `stat_key`, `min_value`, `max_value`).
     - `state.player_characteristics` (`player_id`, `characteristic_key`, `characteristic_value`) — gender, hair, eye color, and any future RP traits.
     - `state.player_currencies`, `state.room_currencies`, `state.mob_currencies`, `state.corpse_currencies`, `content.item_open_currencies`, `content.monster_currencies`, `content.room_hidden_currencies` — store one row per `(entity_id, currency_type)` rather than separate `copper`/`silver`/`gold`/`platinum`/`runic` columns (and omit zero rows for sparse entities like rooms/mobs).

3. **No Numbered Repeating Columns & No Delimited Strings**
   - **NEVER** create repeating numbered columns (`ability0..19`, `class0..9`, `item0..19`, `attacktype0..4`, etc.). Extract them into proper child tables (`content.item_abilities`, `content.monster_attacks`, `content.monster_loot_items`, `content.monster_spells`, `content.shop_items`, `content.spell_abilities`, `content.character_class_abilities`, `content.character_race_abilities`).
   - **NEVER** store lists, sets, or key-value pairs as comma-separated text (`spells`, `grantedabilities`, `ignorelist`, `bankaccounts`). Use explicit **join / child tables** (`state.player_spells`, `state.player_granted_abilities`, `state.player_ignores`, `state.player_bank_accounts`, `state.player_worn_items`, `content.item_allowed_classes`, `content.item_allowed_races`, `content.item_negated_spells`).

4. **Accounts, Characters & Realm Session Constraints**
   - **`state.accounts`**: Users log in with a single email-based account (`UNIQUE` case-insensitive on `lower(email)`).
   - **Max 20 Characters per Account**: `state.players.account_id` references `state.accounts(id)`. A database trigger (`state.enforce_max_characters_per_account`) and the service layer both enforce a hard cap of **20 characters per account**.
   - **Max 1 Active Realm Character per Account**: `state.account_sessions` tracks active sessions with a composite foreign key `(player_id, account_id) REFERENCES state.players(id, account_id)` (guaranteeing an account can only enter the realm with a character it owns) and a partial unique index `UNIQUE (account_id) WHERE disconnected_at IS NULL AND player_id IS NOT NULL` (guaranteeing at most **1 character per account** is logged into the realm at any time).

5. **Naming, Keys, Constraints & Migrations**
   - Use lowercase `snake_case` for all table and column names (plural table names, singular `_id` foreign keys).
   - Every table must have an explicit `PRIMARY KEY` (using `GENERATED BY DEFAULT AS IDENTITY` for surrogate integer PKs) and real `FOREIGN KEY` constraints (`ON DELETE CASCADE` for owned child rows).
   - Add indexes on foreign-key lookup columns and common query predicates.
   - All schema changes and data migrations live as versioned, transactional SQL files in `Database/migrations/` (e.g., `V001__*.sql`, `V002__*.sql`) and record their application in `public.schema_migrations`.

---

## 6. Real-Time Communication & Abstract Message Bus

The `Client` and `Server` maintain a **persistent WebSocket connection** (`wss://` in production, `ws://` locally) carrying **Protocol Buffer (Protobuf)** binary frames so the player receives a continuous, real-time feed of world activity without polling. Shared `.proto` contracts live in `proto/` and generate strongly typed classes for both Kotlin (`Server/`) and C# (`Client/`).

- **Kotlin Protobuf DSL:** On the Kotlin `Server/`, always construct Protobuf messages using the generated Kotlin DSL builders (e.g., `eventEnvelope { ... }`, `pongPayload { ... }`). Never use Java `.newBuilder()...build()` syntax.

### Abstract Pub/Sub Message Bus Design
Because the game will eventually support a large and growing set of events, the event/message bus must be designed as an **abstract, extensible pub/sub mechanism** rather than a hardcoded switchboard of specific game events:

- **Abstract Event Envelope:** Define a generic event/message contract (e.g., `type`, `payload`, `timestamp`, optional `scope`/`channel` or `correlationId`) so new event types can be introduced in their respective feature folders without rewriting core bus plumbing.
- **Server → Client (Subscriptions):**
  - Clients subscribe to scoped event streams relevant to their current context (such as their current room, character, party, or global channels).
  - Examples of future events: an NPC moving into the room, another player entering/leaving, someone initiating an attack, chat messages, status changes.
- **Client → Server (Publishing):**
  - When a player performs an action in the game client, the client publishes an event/command over the socket.
  - On the server, the socket transport layer routes the incoming message to the appropriate feature's **Service**, which validates/executes the action, persists changes via its **Repository**, and emits resulting domain events onto the Message Bus for all relevant subscribers.
- **Decoupled Feature Handlers:** Features register their own event handlers/subscribers with the bus via DI, keeping the core bus agnostic to individual game mechanics.

---

## 9. 2D Painterly Art Generation Pipeline (Local ComfyUI)

Always prefer the **free local ComfyUI GPU pipeline** over quota-capped cloud image generators when generating painterly 2D art (items, icons, portraits, props, etc.):

- **Local ComfyUI Install:** `C:\tools\ComfyUI` (Python 3.13 venv with AMD ROCm PyTorch for `gfx1201` / RX 9070 XT, launched via `C:\tools\ComfyUI\.venv\Scripts\python.exe C:\tools\ComfyUI\main.py --cuda-device 1 --use-pytorch-cross-attention` on `http://127.0.0.1:8188`).
- **Default Painterly Model:** `DreamShaperXL_Turbo_v2_1.safetensors` (`768x768`, 6 steps, CFG `2.0`, `dpmpp_sde` / `karras`), downscaled to crisp `256x256` transparent RGBA PNGs.
- **Unique 1-to-1 Item Art Rule:** Every item in PostgreSQL `content.items` MUST receive its **own unique painterly art asset** generated from its database `name` and `description`—**never** reuse a generic archetype icon across different items. Items without a dedicated asset yet return `null` from `ItemArtResolver` so the UI displays an explicit `"X"` placeholder.
- **Batch Generator Script:** `tools/generate_item_art.py` reads `content.items` from PostgreSQL, generates `Client/assets/art/items/item_<id>.png` (resumable, skips already-generated icons), strips the solid white background with anti-aliased alpha feathering, and updates `Client/src/features/ui/ItemArtResolver.Generated.cs` automatically with strict 1-to-1 `ByPostgresItemId` mappings.
