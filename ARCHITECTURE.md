# Architecture

One Spring Boot application serves the web pages, the API and the live streams. It also runs the dispatch worker, in background threads. PostgreSQL holds everything that must not be lost. Redis holds what is only true right now.

## The four parts

The brief expects four parts. All of them are in one deployable, each in its own package.

| Expected | What does it here | Package | Rule it must keep |
|---|---|---|---|
| **Order API** | Spring Boot REST API | `order` | Saves and answers. It never looks for a rider |
| **Async dispatch worker, driven by a queue** | `DispatchWorker` takes jobs from the `dispatch_jobs` table, 8 at a time | `dispatch` | Never runs inside an HTTP request |
| **Rider location ingestion** | `LocationStore`, one Redis script per ping | `rider` | Never writes to PostgreSQL |
| **Realtime gateway** | `TrackingGateway`, Server-Sent Events fed by Redis pub/sub | `tracking` | Only shows what happened, never decides |

Three of these rules are checked by `ArchitectureTest` on every build: only the worker may dispatch, location code may not use PostgreSQL, and tracking may not use dispatch. A change that breaks one fails the build.

Measured with one order on the live site, 26 December 2026, from a laptop in India to a server in the US:

- The restaurant's `READY` request was answered in 300 ms, with no rider in the answer. The worker's offer was visible about 290 ms later.
- A rider's move reached the customer's stream in 260 to 340 ms.

## Diagram

```mermaid
flowchart TB
  subgraph Browser
    C[Customer] ~~~ K[Restaurant] ~~~ R[Rider] ~~~ O[Ops]
  end
  P[Payment provider]
  subgraph App[One Spring Boot app, any number of copies]
    API[Order, rider, support API]
    WH[Payment webhook]
    SSE[Tracking gateway]
    W[Dispatch worker]
  end
  PG[(PostgreSQL<br/>orders, offers, rider load,<br/>dispatch queue)]
  RD[(Redis<br/>rider positions, last seen,<br/>pub/sub, rate limits)]
  AI[Gemini or Claude, optional]

  Browser -->|HTTP| API
  SSE -->|live events| Browser
  P -->|signed webhook| WH
  API --> PG
  WH --> PG
  API -->|location pings| RD
  RD -->|pub/sub| SSE
  W -->|takes jobs, makes offers| PG
  W -->|nearest riders| RD
  API -->|support answers| AI
```

What happens to one order:

```mermaid
sequenceDiagram
  participant K as Restaurant
  participant A as API
  participant Q as Postgres (queue)
  participant W as Worker
  participant R as Rider
  K->>A: status READY
  A->>Q: save READY and the job, in one transaction
  A-->>K: 200
  W->>Q: take the job
  W->>W: nearest online riders (Redis)
  W->>Q: reserve a slot, create offer, set 30 s timer
  R->>A: GET offers, then accept
  A->>Q: lock order, check time, assign
  Note over W,Q: no answer in 30 s: free the slot, ask the next rider
```

## Data model

```mermaid
erDiagram
  users ||--o| customers : is
  users ||--o| restaurants : is
  users ||--o| riders : is
  restaurants ||--o{ menu_items : sells
  customers ||--o{ orders : places
  restaurants ||--o{ orders : receives
  riders |o--o{ orders : delivers
  orders ||--o{ offers : "is offered in"
  riders ||--o{ offers : gets
  orders ||--o| dispatch_jobs : "waits in"
  orders ||--o{ payment_events : "paid by"
  orders ||--o{ order_events : history
  orders {
    uuid id
    text status
    text payment_status
    jsonb items
    numeric total
    text idempotency_key
    timestamptz promised_at
  }
  riders {
    uuid id
    int capacity
    int active_load
    int reserved_load
  }
  offers {
    uuid id
    text status
    float distance_m
    timestamptz expires_at
  }
  dispatch_jobs {
    uuid order_id
    timestamptz run_at
    int round
    int misses
  }
  payment_events {
    text id
    text type
    numeric amount
  }
```

Redis keys: `riders:geo` (positions), `riders:seen` (time of last ping), `riders:seeded` (test riders who have not moved yet), `rl:*` (rate limits), and pub/sub channels for order and location changes. If Redis loses everything, riders reappear with their next ping.

## Order states

```
PLACED ──► ACCEPTED ──► READY ──► PICKED_UP ──► DELIVERED
   └───────────┴──────────┴──► CANCELLED
```

- `ACCEPTED`, `READY`: the restaurant. `ACCEPTED` needs a successful payment first (`409 PAYMENT_REQUIRED`).
- `PICKED_UP`, `DELIVERED`: only the assigned rider.
- `CANCELLED`: the customer before `READY`, the restaurant before `PICKED_UP`.
- Anything else: `409 ILLEGAL_TRANSITION`.

A rider accepting an offer does not change the status. The order stays `READY` and `rider_id` is filled in.

## The big questions

### How is double assignment prevented?

1. **One order, one thread.** Every step locks the order's row first (`SELECT … FOR UPDATE`). Two workers on the same order run one after the other, and the second sees what the first did.
2. **The slot is reserved when the offer is made.** One SQL statement checks and takes it: `UPDATE riders SET reserved_load = reserved_load + 1 WHERE id = ? AND active_load + reserved_load < capacity`. If two orders want a rider's last slot, one update changes 0 rows and that order looks for someone else. Accepting only turns a reserved slot into an active one, so it can never overload a rider.
3. **The database refuses mistakes.** Unique indexes allow one open offer and one accepted offer per order. A `CHECK` stops a rider's load passing their capacity. Even a bug in the Java code could not save a double assignment.

### What if a rider accepts after the timeout?

They get `409 OFFER_EXPIRED`. The accept locks the order, *then* compares `expires_at` with the database clock. So the answer is right even if the worker has not cleaned up the offer yet, or the request waited for the lock while the time ran out.

After 30 seconds the slot is given back and the next nearest rider is asked. When everyone nearby has been asked, a new round starts with those who only missed the time limit. A rider who declined is asked again only if nobody else can take the order, and not before 1 minute has passed.

### What if a rider accepts and then disappears?

Every 5 seconds `LostRiders` looks for orders that are `READY`, were accepted more than 3 minutes ago, and whose rider is offline (no ping for 60 seconds). It locks the order, checks again that nothing changed, gives the rider's slot back, marks the old offer `CANCELLED` and puts the order in the queue. If the old rider returns, they get `403` when they try to pick it up.

After `PICKED_UP` nothing is moved automatically, because the food is with the rider. Ops sees `RIDER_OFFLINE` and a person decides.

### How do location writes scale?

A ping never touches PostgreSQL. It is one Redis script that updates the position, the last-seen time, and publishes the move. Only the newest position is kept, so memory grows with the number of riders, not pings. 10,000 riders pinging every 5 seconds is 2,000 small writes per second, well within what one Redis is known to handle (not measured here).

Beyond that: give each city its own Redis keys, then its own Redis server. "Nearest rider" never needs two cities at once.

## Trade-offs

| Decision | Why | What it costs |
|---|---|---|
| **The queue is a Postgres table**, not Kafka or Redis | "Order is READY" and "job exists" are saved in one transaction, so a crash cannot lose an order | Lower top speed. 50,000 orders a day is under one per second on average, so there is plenty of room |
| **One deployable**, not microservices | One thing to deploy, and "order saved" and "job queued" can share one transaction | The packages call each other directly, so splitting them later takes work. The worker and the gateway would be the first to move out |
| **Positions only in Redis** | Fast, and Postgres stays quiet | No history of a rider's route |
| **SSE**, not WebSocket | Tracking only goes one way, browsers reconnect by themselves, plain HTTP | The browser cannot send a header, so the token is allowed in the URL for this one path |
| **Every event carries the full state** | A missed event does no harm | Slightly bigger messages |
| **Riders poll for offers** | The brief asks for `GET /offers`, and it is simple | Up to a second of delay, more requests |
| **ETA from straight-line distance** × 1.3 at 20 km/h | Free, instant, no map service | Knows nothing about traffic or a second stop |
| **Virtual threads, on Java 25** | Many open requests and streams stay cheap. Before Java 24, such threads could block each other, and a fresh server once stopped answering this way. Up to 200 normal threads on 1 CPU were tried, but the median wait for an offer went from 0.9 s to 8.2 s | The code is compiled for Java 21 and runs on 25, so the server and the build use different versions |
| **Prices from the menu on the server** | A customer cannot choose their own price | Test restaurants have no menu, so there the request's price counts |
| **Delay reasons by rules**, not AI | Same input, same answer, and it can be tested | New kinds of delay need new code |
| **AI only words the answer** | Facts about an order come from three tools with the caller's own rights. The answer is checked against them, and a template takes over if it does not match | Plainer answers sometimes |
| **Frontend without a framework** | No build step, served by the same app, one link | More hand-written code if it grows |

**Idempotent orders:** `UNIQUE (customer_id, idempotency_key)`. First request `201`, same key again `200` with the same order, same key with a different body `409`.

**Webhook:** the signature is checked on the raw bytes with a constant-time compare. Timestamps older than 5 minutes get `401`. A repeated event id gets `200` with `"duplicate": true` and changes nothing, because an error would make the provider resend forever.

## Running on Vercel's free plan

Vercel freezes the whole app whenever no request is running. That is a problem for a background worker and for a 30 second timer. This is how it is handled:

- **Nothing important lives in memory.** Jobs and timers are rows in Postgres, so a freeze or restart loses nothing.
- **`KeepAwake`.** While there is dispatch work and at least one rider online, the app holds one request to itself open. That request does no dispatching. It only prevents the freeze, and the worker runs as usual. When the work is done it closes, the app sleeps and uses no quota.
- **300 second limit.** Vercel ends every request after 5 minutes. Tracking streams close cleanly at 280 seconds, the browser reconnects, and the first event is a full snapshot.
- **After a freeze**, database and Redis connections may be dead, so they are renewed.
- **Faster start.** The Docker build records the loaded Java classes, and the real start reuses them.

Costs of this choice: the first visit after a quiet time waits for a cold start of several seconds, and the free limits cap how much traffic it can take. On an always-on server the same image runs with `SERVERLESS=false`, and none of this is active.

## Known limits

- A rider who disappears after pickup is not replaced. Ops sees `RIDER_OFFLINE`.
- On Vercel, the check for lost riders runs only while the app is awake.
- Refunds are marked, not paid out.
- The test hook and demo logins are public on purpose. Both must be off for real use.
