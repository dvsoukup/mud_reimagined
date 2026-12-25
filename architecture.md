# MUD: Reimagined — Architecture Guide

> **For Building Agents:** Read this document before planning or implementing any feature. Also check the [MUD: Reimagined - Roadmap](https://docs.google.com/spreadsheets/d/1KPvBHo6i6sMATp4a-6wqSk3LbdUI6Vd4-hH-cZTtkeE/edit) (Spreadsheet ID: `1KPvBHo6i6sMATp4a-6wqSk3LbdUI6Vd4-hH-cZTtkeE`) to see what has already been built and update feature status as work progresses.

---

## 1. Tech Stack

| Layer | Technology |
| --- | --- |
| **Server** | Kotlin (Ktor + Gradle Kotlin DSL + Koin DI) |
| **Client** | Godot 4 (C# / .NET) — downloadable native desktop client (`.exe` for Windows, `.dmg` for macOS) |
| **3D Assets** | Blender (`.blend` / `.glb` / `.gltf`) |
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
- **`mud_reimagined_test`** — Primary database for **all development and testing work**.
- **`mud_reimagined_prod`** — Production database. Never target `prod` during local development.

### Schemas
- `content` — Core static game reference data (`rooms`, `roomexits`, `items`, `monsters`, `spells`, `shops`, etc.).
- `import` — Raw imported reference tables.
- `state` — Live world and player state (`players`, `mobs`, `items`, `rooms`, `shops`, etc.).

### Normalization (3NF)
- Design and maintain database tables in **Third Normal Form (3NF)** as much as possible.
- Eliminate transitive dependencies and duplicated attributes across tables.
- Use explicit **join tables** for many-to-many relationships (e.g., player-to-spells, character-to-items/equipment, room-to-exits, loot tables) rather than denormalized arrays, CSV strings, or repeated columns.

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
