# dracolich-mtg-library-api

A reactive REST API for Magic: The Gathering card data, powered by Scryfall bulk data. Provides card search with filters, set browsing, format legality, symbols, rulings, and every printing of about 39,000 cards.

## Prerequisites

- Java 25
- Maven 3.9+
- `~/.m2/settings-personal.xml` with GitHub Packages credentials (for `dm.dracolich.*` artifacts)
- MongoDB — only if you intend to *run* it

## Build

```bash
mvn clean install -s ~/.m2/settings-personal.xml
```

## Running

The service is deployed to the `dracolich-dev` cluster and reached through
`https://dev.dracolich.app/dracolich/mtg-library/api/v0/`. Backend changes reach it through the CI
pipeline (see the workspace `CLAUDE.md`), so `mvn clean install` is the verification step for code
work.

Running it locally is expected when developing a feature or chasing a bug here — just avoid standing
up the whole ecosystem when only a couple of services are involved. Create an uncommitted
`mtg-library-api-web/src/main/resources/application-local.yml` and run with
`SPRING_PROFILES_ACTIVE=local`. It is gitignored and must stay that way — never commit local config.
There is no template for this service, and `spring.mongodb.uri`, `spring.mongodb.database` and
`cors.allowed-origins` have no defaults.

Swagger UI: `http://<host>/dracolich/mtg-library/api/v0/swagger-ui.html`.

## Configuration

| Variable | Default | Description |
|----------|---------|-------------|
| `PORT` | `8080` | Server port. Actuator listens separately on `7980`. |
| `MONGODB_URI` | _(required)_ | MongoDB connection URI |
| `MONGODB_DATABASE` | _(required)_ | Database name |
| `CORS_ALLOWED_ORIGINS` | _(required)_ | Allowed CORS origins |
| `SPRING_PROFILES_ACTIVE` | `dev` | Profile name only — no profile-specific config file exists |

## API Endpoints

Base path: `/dracolich/mtg-library/api/v0/`

All responses are wrapped in the standard `DmdResponse` envelope:

```json
{
  "success": true,
  "httpStatus": "200 OK",
  "message": "Request processed successfully",
  "payload": { ... },
  "errors": null
}
```

### Cards

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/cards/{id}` | Fetch card by ID |
| `GET` | `/cards?name={name}` | Fetch card by exact name |
| `POST` | `/cards/search?name={name}&page=0&size=10` | Search cards with filters (paginated) |
| `POST` | `/cards/collection` | Look up to 100 cards at once, by id or exact name (`{"identifiers": [{"id": ...}, {"name": ...}]}`). Returns `cards` in request order and `not_found`; 400 `DMD047` for an empty or oversized list, or an identifier with neither or both |
| `POST` | `/cards/random` | Fetch a random card matching filters |

**Search request body:**

```json
{
  "color_identity": ["W", "U"],
  "color_identity_match": "AT_MOST",
  "types": ["CREATURE", "INSTANT"],
  "types_match": "ANY",
  "subtypes": ["creature-elf", "creature-druid"],
  "subtypes_match": "ALL",
  "keywords": ["flying"],
  "legal_in": "COMMANDER",
  "min_mana_value": 2.0,
  "max_mana_value": 5.0
}
```

All fields are optional, and the field names are snake_case. Combine with `?name=` query param for
name filtering.

**Colour filters.** `colors` and `color_identity` each take a match mode, in `colors_match` and
`color_identity_match`. With white and blue selected:

| Mode | Matches | Use |
|------|---------|-----|
| `INCLUDES` (the default) | Cards with white and blue, and any other colour: white-blue, white-blue-black | "Has these colours" |
| `EXACTLY` | White-blue cards only | "Is these colours" |
| `AT_MOST` | Cards with no colour outside the two: white, blue, white-blue and colourless | What fits a Commander deck, against the commander's `color_identity` |

- With `EXACTLY` or `AT_MOST`, an empty list means colourless. `C` in a list means the same.
- A card has one colour identity whatever its number of faces, stored on its default face. Colours
  belong to a face: `INCLUDES` and `EXACTLY` match a card by either face, and `AT_MOST` needs every
  face inside the selection.
- **Two-faced cards imported before this change have no colour identity stored.** `AT_MOST` on
  `color_identity` leaves them out until the next sync writes it.

**Type filters.** `types` and `subtypes` each take a match mode, in `types_match` and
`subtypes_match`. With Creature and Instant selected:

| Mode | Matches |
|------|---------|
| `ALL` (the default) | Cards with both types on one face: an Artifact Creature, for Artifact with Creature |
| `ANY` | Cards with at least one of the types on either face: every creature and every instant |

Subtypes are subtype ids, such as `creature-elf`. An unknown mode is a 400 with `DMD043`, as for
the colour modes.

**Paging.** `page` defaults to 0 and `size` to 20, on card, set and subtype searches. `size` runs
from 1 to 100 and `page` from 0; anything else is a 400, `DMD046`. A page loads its cards' art in one query.

**Art.** Every card in a search, by id or by name carries one `default_art`: its default printing. The
first import of a card sets it to the printing Scryfall's `oracle_cards` names, and later imports keep
it unless that printing has gone from `default_cards`. A card imported before default printings
existed has none until the next sync, and shows its cheapest printing meanwhile.

**Order.** `sort=<key>[,asc|desc]`, repeatable (a single `sort=name,desc` and `sort=name&sort=desc` read the same), with the keys `name`, `first_release_date`,
`mana_value`, `edhrec_rank` (lower is more played; unranked cards come last) and `collector_number`. Any other value is a
400, `DMD045`. Without `sort`, a search with a name lists the best name matches first (the whole name,
then a whole word of it, the start of the name, the start of a word, anywhere), then the most played.
Without either, cards come in storage order. Every order ends on the card's id, so paging never repeats
or skips a card.

**Commanders.** `can_be_commander: true` in the search body keeps only the cards that can be a
Commander deck's commander. `beside_commander: "<card id>"` keeps only the cards that may be chosen
beside that commander as the deck's second one (404 when the id is no card). Each card answers with
`can_be_commander` and `pairings`. Both are worked out at import, so cards imported before them need
a `POST /sync`.

A card **can be a commander**, by Comprehensive Rules 903.3 and 903.3a (rules effective
2026-06-19), when its front face is legendary and is a creature, a Vehicle, or a Spacecraft with a
power and toughness; or its rules text says it "can be your commander" (such as Grist, the Hunger
Tide). A card banned or not legal in Commander can't be. **Not covered:** the Brawl variant, where a
planeswalker can be a commander too (903.12c), and Oathbreaker.

**What may go beside a commander**, by its `pairings`:

| The commander has | Beside it |
|---|---|
| `partner` (plain Partner) | any other plain Partner commander |
| `partner_with:<name>` ("Partner with Toothy, Imaginary Friend") | only that card |
| `partner_group:<name>` ("Partner—Survivors") | any other commander with the same named Partner |
| `friends_forever` | any other Friends forever commander |
| `choose_a_background` | any Background (`background`: a legendary Background enchantment, never a commander itself) |
| `background` (asked from a Background) | any commander that says "Choose a Background" |
| `doctors_companion` | any Time Lord Doctor commander (`doctor`) |
| `doctor` | any Doctor's companion commander |
| none | nothing |

The kinds are read from the card's keywords, from "Partner with" and "Partner—" lines in the front
face's text, and from its type line. Not covered yet: rules that limit a pairing by colour, and cards
that grant a pairing to others.

**Collector numbers** aren't plain numbers (`12`, `12a`, `★12`, `A-12`, `12★`). `sort=collector_number`
orders by the first run of digits in the number, then by the number as text, so within one number
the plain one comes first, then letters, then other marks: `2`, `12`, `12a`, `A-12`, `★12`, `13`, `100`.
A number with no digits, or a card with none, comes after every numbered card. It needs a `set_code`
filter, where an index serves it; without one it is a 400, `DMD045`. Cards imported before this existed have no collector number until
the next `POST /sync`, and sort first meanwhile.

**A card's own copy limit.** When a card's rules text says how many copies a deck may hold, the card
carries it: `any_number_in_deck: true`, or `max_in_deck` with the number. Two wordings are read, on
either face: "A deck can have any number of cards named ..." (Relentless Rats) and "A deck can have up
to seven cards named ..." (Seven Dwarves), with the number as a word up to twenty or in digits. Other
cards, basic lands included, carry neither field. It is worked out at import, so existing cards gain
it on the next `POST /sync`.

**Rarity and set** filter the printing the import keeps for each card (Scryfall's `oracle_cards`, one
printing per card), so a set search finds the cards whose kept printing is in that set. `set_code` is
case-insensitive. Cards imported before these filters existed need a `POST /sync` to gain the fields.

### Sets

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/sets/{id}` | Fetch set by ID |
| `GET` | `/sets?code={code}` | Fetch set by code (e.g., `MH3`) |
| `POST` | `/sets/search?page=0&size=10` | Search sets with filters (paginated) |

Set search is **newest release first** by default; a set with no release date comes last.
`sort=release_date[,asc|desc]` (descending unless `,asc`) or `sort=name[,asc|desc]` (A to Z unless
`,desc`) choose the order; any other value is a 400, `DMD045`. Each order has an index and ends on
the set's id, so paging never repeats or skips a set.

### Formats

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/formats/` | Fetch all game formats |
| `GET` | `/formats/{code}` | Fetch one format (e.g., `STANDARD_BRAWL`) |

Each format says in `legality_known` whether any card the library holds has a legality in it. It is worked
out from the cards and kept for a minute, so an import shows within that.

### Symbols

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/symbols/{id}` | Fetch symbol by ID |
| `GET` | `/symbols?symbol={symbol}` | Fetch symbol by notation (e.g., `{W}`, `{U}`) |

### Subtypes

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/subtypes/{id}` | Fetch subtype by ID |
| `GET` | `/subtypes?code={code}` | Fetch subtype by code |
| `GET` | `/subtypes/search?page=0&size=20` | Browse subtypes (paginated) |

### Printings

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/cards/{id}/printings?page=0&size=20` | A card's printings, newest first (release date, then set code, then collector number in collector order). Paged as search is (`DMD046`); an unknown card is a 404, `DMD021` |
| `GET` | `/printings/{id}` | One printing, by Scryfall's id for it, which stays the same from one import to the next. 404, `DMD021`, if unknown |

A printing has `id`, `card_id`, `set` (`code`, `name`, `icon_svg_uri`), `collector_number`,
`release_date`, `rarity`, `lang`, `artist` and `face_artists`, `image_uris` and `face_image_uris`,
`prices`, `finishes`, `frame_effects`, `promo_types`, `full_art`, `textless` and `digital_only`.
The printings are Scryfall's `default_cards`: every printing in English, or in its printed language
where there is no English one.

### Art Properties

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/art-properties/{id}` | Fetch art property by ID |
| `GET` | `/art-properties?card_id={cardId}` | Fetch all printings/art for a card, unpaged. `/cards/{id}/printings` pages them |

### Rulings

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/rulings/{id}` | Fetch ruling by ID |

### Sync

| Method | Endpoint | Description |
|--------|----------|-------------|
| `POST` | `/sync` | Run a Scryfall sync now, whether or not Scryfall's files changed. 409 while one is running here or in another replica. |

**When the library syncs.** At startup when there are no cards; every day at 04:30 UTC
(`dracolich.sync.cron`, a Spring cron expression; `"-"` turns the schedule off); and on `POST /sync`.
A scheduled run does nothing, and logs "Scryfall's files haven't changed since the last sync", when
Scryfall's `oracle_cards`, `default_cards` and `rulings` files have the same `updated_at` as at the last
successful run. A last success recorded before printings were imported has no `default_cards` time, so
the next scheduled run after that change imports.

**One at a time.** Every run takes a lease in MongoDB (`sync_lock`, two hours), so with several
replicas only one syncs; a replica that dies mid-sync lets the lease run out. Within one process a
second sync is refused at once.

**Records.** Each run, and each skip, is a document in `sync_runs`: why it ran, when it started and
ended, Scryfall's `updated_at` for the three files, how many sets, symbols, cards and rulings it wrote, how
many stored cards Scryfall no longer has (kept, never deleted, and logged), and the error if it
failed. Whether anything changed is judged against the last success in `sync_runs`, read once the
lease is held, so it counts every replica's runs. A run cut off part way (its process died, or the
caller of `POST /sync` went away) stays `RUNNING` until the next run marks it failed. The last
successful run is under `scryfallSync` in the `info` actuator endpoint, refreshed from the database
every five minutes.

**Rulings during a sync.** They are written to `rulings_next` and swapped in with one rename, so
`rulings` is never empty while a sync runs, and a sync that fails part way leaves the old ones.

## Data Source

Card data is sourced from [Scryfall](https://scryfall.com/docs/api) bulk data exports. The sync endpoint triggers a full import of:

- Cards, one per Oracle card, from `oracle_cards` (about 39,000)
- Printings, stored as art properties, from `default_cards` (about 120,000)
- Sets
- Rulings
- Symbols
- Card layouts
- Subtypes
- Game formats

**How the import holds memory.** Both card files are gzipped JSON Lines, read one line at a time and
only as fast as the writes take them: cards in batches of 500, printings in batches of 1,000, each
batch one unordered bulk upsert, on `oracle_id` for cards and on `scryfall_id` for printings. Only
small maps stay for the whole import (each card's id by `oracle_id`, each card's named printing, the
printings seen). A full import of the files of 2026-12-04, with the pod's heap (`-Xmx1075m`), peaked
at 210 MiB of heap and 487 MiB resident, and stored 85 MiB (396 MiB of data before compression) plus
13 MiB of indexes. `FullImportMeasurement` in the tests repeats that measurement.

**Printings that have gone.** A printing Scryfall's file no longer has is kept, as a card is, since a
deck may name it; each import logs how many. A reversible card's printing has its `oracle_id` only on
its faces, and is attached to its front face's card.

**Legality per format** is read by a table of Scryfall's own keys (`FormatLegalities`). A key it doesn't
know is left out, and each import logs those keys once, by name, with the number of cards that carry them.

- Cards imported before `STANDARD_BRAWL`, `PAUPER_COMMANDER` and `PRE_DH` were read gain those legalities
  on the next full sync. That is `POST /sync`, or a scheduled one that finds a newer file at Scryfall.
- No card has a legality in `EXPLORER` or `HISTORIC_BRAWL`: Scryfall publishes none.

## Module Structure

| Module | Purpose |
|--------|---------|
| `mtg-library-api-web` | Spring Boot app, controllers, services, entities, repositories |
| `mtg-library-api-integration` | Scryfall API client and DTOs for external data import |
| `mtg-library-api-dto` | Public DTOs for API consumers (published to GitHub Packages) |

## Project Structure

```
dracolich-mtg-library-api/
├── mtg-library-api-dto/           # Public DTOs (consumed by dracolich-ai-api)
│   └── src/main/java/
│       └── dm/dracolich/mtgLibrary/dto/
│           ├── enums/             # Color, CardType, Format, Legality, etc.
│           ├── records/           # CardSearchRecord, PageRecord
│           └── *.java             # CardDto, CardFaceDto, GameFormatDto, etc.
│
├── mtg-library-api-integration/   # Scryfall sync client
│   └── src/main/java/
│       └── dm/dracolich/mtgLibrary/integration/
│           ├── client/            # Scryfall API client
│           ├── config/            # Client configuration
│           └── dto/               # Scryfall-specific response DTOs
│
└── mtg-library-api-web/           # Main application
    └── src/main/java/
        └── dm/dracolich/mtgLibrary/web/
            ├── config/            # CORS, MongoDB, seed config
            ├── controller/        # REST controllers (9)
            ├── entity/            # MongoDB document entities
            ├── mapper/            # MapStruct entity-DTO mappers
            ├── repository/        # Reactive MongoDB repositories
            └── service/           # Business logic
```

## Tech Stack

- **Java 25** with preview features
- **Spring Boot 4.0** with WebFlux (reactive)
- **MongoDB** with Reactive Streams
- **MapStruct 1.6.3** for entity-DTO mapping
- **SpringDoc OpenAPI 3.0.1** for Swagger UI
- **Lombok** for boilerplate reduction
- **forge:common** for DmdResponse envelope, error handling

## Known Gaps

Tracked because they block the frontend:

- **`GET /cards/{id}` swallows `/cards/search`** on some matches — the path variable route needs a
  regex constraint or to be declared after the literal routes.

## Running Tests

There are none yet — 108 main classes, 0 test classes. Test dependencies are declared but unused.

---

Part of the [Dracolich](https://github.com/orgs/Ixian-Works/repositories?q=dracolich) platform. For the
cross-repo picture — service topology, release pipeline, shared conventions — see the workspace guide
at `~/Dev/Dracolich/CLAUDE.md`.
