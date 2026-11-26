# E-Commerce Code Challenge

A product catalog with CRUD, CSV import, search and checkout, built in Clojure and ClojureScript on PostgreSQL. It runs as Docker containers.

**Sample CSV downloaded on: November 26, 2026.** The file is included as [`data/sample-products.csv`](data/sample-products.csv).

## Running it

Requirements: Docker with Compose v2.

```bash
docker compose up --build
```

Open http://localhost:3000.

- **Catalog**: search, filter, add to cart, check out with a fake card.
- **Manage products**: create, edit and delete products, and import a CSV (dry run first if you like).
- **Orders**: recent orders with their line items.

To load the sample data, go to *Manage products*, choose `data/sample-products.csv`, untick *Dry run* and click *Import*. You can also use the API:

```bash
curl -F file=@data/sample-products.csv http://localhost:3000/api/imports
```

Test cards (any expiry in the future, any 3 digit CVC):

| Card number           | Result             |
|-----------------------|--------------------|
| 4242 4242 4242 4242   | Approved           |
| 4000 0000 0000 0002   | Declined           |
| 4000 0000 0000 9995   | Insufficient funds |

Any other Luhn-valid number is approved.

To stop the app: `docker compose down`. Add `-v` to also delete the database volume.

### Tests

```bash
docker compose build app
docker compose --profile test run --rm test
```

The first command runs the unit tests as part of the image build, so a failing test fails the build. The second runs unit and integration tests against a separate `shop_test` database in the compose Postgres. The integration tests cover:

- importing the sample file, including idempotent re-import and dry run
- SQL and LIKE-wildcard injection through search
- optimistic locking and soft delete
- 20 concurrent buyers competing for 5 units, asserting exactly 5 orders succeed and stock ends at 0
- idempotent order replay and key reuse
- declined payments leaving stock untouched
- stale cart totals
- the HTTP layer end to end

### Local development without building the image

Requires Java 21+, the [Clojure CLI](https://clojure.org/guides/install_clojure) and Node 20+.

```bash
docker compose up -d db
npm ci
npx shadow-cljs watch app
DB_PORT=5433 clojure -M -m shop.main
```

The second terminal (`shadow-cljs watch`) hot-reloads the UI into `resources/public/js`, and the backend serves it on http://localhost:3000. Run unit tests with `clojure -M:test`. To include the integration tests, run `INTEGRATION_TESTS=true DB_PORT=5433 DB_NAME=shop_test clojure -M:test`.

### Configuration

All settings come from environment variables: `PORT`, `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `DB_POOL_SIZE`, `IMPORT_MAX_BYTES` (default 5 MB) and `IMPORT_MAX_ROWS` (default 50,000).

## Architecture

```
Browser (Reagent SPA) ──JSON──> Jetty + Reitit ──> services ──> repositories ──> PostgreSQL
                                   │                  │
                                   │                  └── PaymentGateway protocol (FakePaymentGateway)
                                   └── Malli coercion, Muuntaja, exception mapping, security headers
```

```
src/clj/shop
  main.clj, system.clj, config.clj   startup, lifecycle, env config
  db.clj                             connection pool, migrations, SQL helpers
  errors.clj                         typed domain errors (mapped to HTTP status in one place)
  payment.clj                        PaymentGateway protocol + fake implementation
  product/validation.clj             pure: one set of product rules for the API and CSV
  product/csv.clj                    pure: header checks, row parsing, duplicate resolution
  product/repo.clj, service.clj      persistence and use cases
  order/validation.clj               pure: cart, customer and card validation
  order/repo.clj, service.clj        transactional checkout
  http/app.clj, routes.clj           routing, middleware, error mapping
  http/representation.clj            internal maps -> public JSON shape
src/cljs/shop/ui                     catalog + cart, product management, orders
resources/migrations                 versioned SQL (Migratus), run on startup
```

Domain logic that can be pure is pure: validation, CSV parsing and planning, and order validation. Most of the tricky cases are unit-tested without a database. Services own transactions, and repositories own SQL. The HTTP layer translates and does nothing else.

## Decisions

### Stack

- **Clojure + ClojureScript**: this matches the team's stack. Ring, Reitit, Malli and next.jdbc are small, explicit libraries rather than a framework, so the request path is easy to follow.
- **PostgreSQL**: the requirement is a local DB. The data is relational (products, orders, order lines), and checkout needs real transactions and row locks. `NUMERIC` gives exact money arithmetic, and `pg_trgm` indexes make substring search fast. SQLite would have made the container simpler, but it has no row-level locking, and its concurrency story is not what I would ship for checkout.
- **Reagent without re-frame**: the UI has three screens and little shared state. A few atoms are easier to read here than a re-frame event and subscription layer. I would switch to re-frame once the UI grows.
- **One container for API and UI**: the uberjar serves the compiled SPA, so there is one image, one origin, no CORS and a strict CSP. Postgres runs as a second container via compose.

### Money and numbers

- Prices are `NUMERIC(12,2)` in the database and `BigDecimal` in Clojure, never floating point.
- The API returns money as strings (`"89.99"`) so JSON clients do not round it.
- Totals are always computed on the server from database prices. The client price is never trusted.

### CSV import

The sample file has deliberate traps. Every row is accounted for in the import report, as created, updated, unchanged, rejected (with a reason), superseded or blank, so nothing is dropped silently.

| Case in the sample | Behaviour | Why |
|---|---|---|
| `$29.99` | Accepted as `29.99` | The intent is unambiguous. Thousands separators (`1,299.99`) are also stripped, but `29,99` is rejected as ambiguous |
| `free` as a price | Rejected | Guessing `0` could give products away |
| `0.00` price (Mystery Box) | Accepted | Free items are legitimate |
| Stock `-5` | Rejected | Negative inventory is a data error, not a backorder |
| Missing weight | Rejected | Weight drives shipping, and there is no safe default |
| Missing category | Set to `Uncategorized` | Harmless default that keeps the product sellable |
| Empty or whitespace-only name | Rejected | A product needs a name |
| `<script>alert('xss')</script>` | Stored as-is, rendered as text | Escape on output, don't mangle data on input. React escapes text, and the CSP blocks inline scripts as a second line of defence |
| `Robert'); DROP TABLE products;--` | Stored as-is | All SQL is parameterized, so this is just a string |
| Same SKU repeated (RS-001, BS-021 ×3) | Last row wins, earlier rows reported as superseded | SKU is the natural key. A later row in a feed is normally the newer one |
| Blank rows (`,,,,,,`) | Skipped and counted | Spreadsheet export noise |
| Commas, quotes, `—`, `™` | Handled by a real CSV parser, read as UTF-8 | |

Other import behaviour:

- **Upsert by SKU.** SKUs are trimmed and upper-cased, so `rs-001` and `RS-001` are the same product. Re-importing the same file is a no-op: unchanged rows are detected in SQL with `IS DISTINCT FROM` and not rewritten.
- **One transaction per file.** A database failure can't leave a half-imported catalog. Invalid rows don't block valid ones. They are reported per row, which is more useful to whoever fixes the spreadsheet than an all-or-nothing reject.
- **Dry run** (`?dry_run=true`) runs the whole import, including the upserts, and then rolls back. The report is exactly what a real import would do.
- **Limits**: file size, row count, and required columns are checked before any row is processed. Header names tolerate a BOM, case and whitespace differences.
- **Imported products are revived.** Importing a SKU that was previously deleted brings it back.

### Checkout

This is the part where correctness matters most.

- **No overselling.** The order transaction locks the product rows (`SELECT … FOR UPDATE`, always in id order to avoid deadlocks), checks stock, and decrements with a conditional `UPDATE … WHERE stock >= qty` as a second guard. The concurrency test fires 20 buyers at 5 units, and exactly 5 succeed.
- **Idempotency.** The UI sends an `Idempotency-Key` per checkout attempt, and the key is regenerated when the cart changes. A retried request, such as after a double click or a timeout, returns the original order with `200` and `Idempotent-Replayed: true` instead of charging twice. Concurrent requests with the same key are serialized with a transaction-scoped advisory lock. A key reused with a different cart is rejected with `409`, using a stored request hash.
- **Price changes.** The client sends the total it showed the user (`expected_total`). If prices changed in the meantime, the order is refused with `409`, and the UI refreshes the cart rather than charging an amount the user never saw.
- **Snapshots.** Order lines store the SKU, name and unit price at the time of purchase, so later product edits or deletes don't rewrite order history.
- **Payments sit behind a `PaymentGateway` protocol.** The fake implementation approves or declines based on test card numbers. Only the last four digits and the gateway reference are stored. The full card number and CVC are never persisted or logged.

### Product CRUD

- **Optimistic locking.** Every product has a `version`. An update must send the version it read, and a stale write returns `409` instead of silently overwriting another admin's change.
- **Soft delete.** Order lines reference products, so deleting sets `deleted_at` and hides the product everywhere. Creating or importing the same SKU later revives the row.
- **One validation function** (`shop.product.validation/validate`) serves both the REST API and the CSV import, so the rules can't drift apart.

### Search

- Case-insensitive substring match on name, SKU and description, plus category filter, in-stock filter, sorting and pagination. GIN trigram indexes keep `ILIKE '%…%'` fast as the catalog grows.
- User input is escaped for LIKE, so searching for `%` or `_` matches those literal characters.
- The UI debounces typing and ignores out-of-order responses, so a slow early response can't overwrite a newer one.

### Errors and security

- Domain errors are typed (`:validation`, `:not-found`, `:conflict`, `:payment-declined`) and mapped to `422`, `404`, `409` and `402` in a single place. Responses have a consistent `{error, details}` shape. Unexpected exceptions are logged and return a generic `500` without internals.
- Every response sets `Content-Security-Policy` (`script-src 'self'`, no inline scripts), `X-Content-Type-Options`, `X-Frame-Options` and `Referrer-Policy`.
- The container runs as a non-root user. Uploads are size-limited and deleted after processing.

## API

| Method | Path | Notes |
|---|---|---|
| GET | `/api/products` | `q`, `category`, `in_stock`, `sort` (`name`, `price_asc`, `price_desc`, `newest`), `page`, `page_size` |
| POST | `/api/products` | `201`, `409` if the SKU exists, `422` with per-field errors |
| GET / PUT / DELETE | `/api/products/:id` | PUT requires `version` |
| GET | `/api/categories` | Categories in use |
| POST | `/api/imports` | multipart `file`, optional `dry_run=true` |
| POST | `/api/orders` | Optional `Idempotency-Key` header. `201`, `402`, `409`, `422` |
| GET | `/api/orders`, `/api/orders/:id` | |
| GET | `/health` | |

Example order request:

```json
{
  "items": [{"product_id": 12, "quantity": 2}],
  "customer": {"name": "Ada Lovelace", "email": "ada@example.com"},
  "payment": {"card_number": "4242424242424242", "expiry": "12/30", "cvc": "123"},
  "expected_total": "259.98"
}
```

## Alternatives considered

- **Reject the whole file on any bad row.** Simpler, and it would suit a regulated feed. For a merchandiser's spreadsheet, per-row reporting with partial success is more practical. Dry run gives the "check first" workflow without the all-or-nothing cost.
- **First occurrence wins, or reject duplicate SKUs.** Rejected because feeds are usually appended to, so the later row is the correction. The report lists every superseded row, so nothing disappears silently.
- **Category as a database enum.** The proposed structure says "string/enum", but the sample file already has 18 categories, including `Misc` and `Gifts`. An enum would make the catalog team wait on a migration to add one. Categories are free text with a length limit. A managed categories table is the next step if categories need metadata.
- **Reserve stock in the cart.** It improves UX under contention but needs expiry jobs. Here stock is checked at checkout under a lock, and a clear "only N left" error updates the cart.
- **Postgres full-text search (`tsvector`) or a search engine.** Better for relevance ranking and stemming. Substring match with trigram indexes is a better fit for SKU lookups and partial words at this size.
- **Integrant or Component for lifecycle.** With two stateful parts (pool and server), a plain `start`/`stop` is clearer. I would add Integrant once there are more components or REPL-driven reloading.
- **Server-rendered HTML (Hiccup + HTMX).** It avoids the JS toolchain, but a cart and checkout flow with live validation is more natural as a client app.

## Known trade-offs and next steps

- **Import overwrites stock.** The CSV `stock` value is treated as the absolute inventory level. Re-importing an old file after sales will restore the old numbers, which I saw while testing. Depending on how the business uses the file, I would make stock import-on-create only, or add explicit stock adjustment records instead of a single mutable column. This is the first question I would ask the product owner.
- **The payment call happens inside the database transaction.** That's fine with an in-process fake. With a real provider I would not hold row locks across a network call. Instead: reserve stock and create a `pending` order, then call the provider with the idempotency key, then confirm or release. A provider webhook and an outbox would handle crashes between steps.
- **No authentication.** Product management and order listing are open. Next would be authentication with a role for catalog admins, with customers seeing only their own orders.
- **Large imports run synchronously.** Fine up to the configured limits. Beyond that I would stream the upload into a staging table and process it as a background job with progress.
- **Not yet covered:** observability (structured logs, request IDs, metrics), rate limiting on checkout, keyset pagination for deep pages, multiple currencies, tax and shipping.

## Questions I would ask before going further

1. Is the CSV the source of truth for inventory, or only for catalog data? This decides the stock-overwrite issue above.
2. Who maintains the file, and what should happen to products that are missing from a new import? Leave them, or deactivate them?
3. Is the category list controlled? If so, by whom?
4. Are free (`0.00`) products valid, and should free orders skip the payment provider?
5. Do customers need accounts and order history, or is guest checkout enough?
6. What volume is expected (catalog size, orders per minute at peak)? This decides whether Postgres trigram search is enough, and whether imports need to be asynchronous.
