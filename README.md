# Tomato Live

**The backend of a food delivery app: it takes an order, finds the nearest free rider in seconds, and shows the rider moving on a map until the food arrives.**

**Live site:** https://tomato-live-beta.vercel.app · **API docs:** [/docs](https://tomato-live-beta.vercel.app/docs) · **Design in detail:** [ARCHITECTURE.md](ARCHITECTURE.md)

**Built with:** Java 21, Spring Boot 3.5, PostgreSQL, Redis, Server-Sent Events, plain HTML/CSS/JavaScript

**On this page:** [What it does](#what-it-does) · [Features](#features) · [Try it](#try-it) · [How it works](#how-it-works) · [300 orders at once](#how-it-handles-300-orders-at-once) · [Run it](#run-it-on-your-computer) · [Tests](#tests-and-results) · [API](#api) · [Deploy](#deploy-for-free-vercel--neon--upstash) · [Known limits](#known-limits) · [AI usage log](#ai-usage-log)

## What it does

On a busy evening hundreds of orders become ready within minutes, and every one needs a rider. The hard part is not showing a menu. It is this:

- Two riders must never get the same order.
- A rider who does not answer must not block an order.
- A customer who taps "Order" twice must get one order, not two.
- Riders send their position every few seconds, and that must not slow the database down.

Tomato Live is built around those four problems. Four kinds of people use it:

| Who | What they do |
|---|---|
| **Customer** | Orders food, pays, watches the rider live, asks "where is my order?" |
| **Restaurant** | Accepts the order and marks the food as ready |
| **Rider** | Shares their location, accepts or declines offers, delivers |
| **Ops** (admin) | Sees late orders with the reason, and whether there are enough riders |

## Features

**Orders and payment**
- An order moves in fixed steps: `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. Skipping a step is refused.
- Sending the same order twice creates only one order (idempotency key).
- The restaurant can accept only after the payment is confirmed. Fake, old or repeated payment messages change nothing.

**Finding a rider**
- The nearest online rider with free space is asked first, and has 30 seconds to answer.
- No answer, or "no": the next nearest rider is asked.
- One order can never go to two riders, and a rider never gets more orders than they can carry.
- A rider who sends no location for 60 seconds counts as offline.

**Live tracking**
- The customer sees every status change and rider move without refreshing the page.
- The arrival time is recalculated as the rider moves.

**Support**
- "Where is my order?" and "Why is it late?" are answered from the real order data, never guessed.

**Extras**
- Two orders from one restaurant to the same area can share a rider.
- When orders outnumber riders, the search starts wider.
- Late orders are sorted by reason, such as a slow kitchen or no free rider.
- Rate limits stop one user from flooding the server.
- A load simulator plays 100 riders and 300 orders.

## Try it

The free server sleeps when nobody uses it, so the first page can take about 15 seconds.

**Fastest way:** open the [live site](https://tomato-live-beta.vercel.app) and press **Watch a live delivery**. One full order runs through the real API while you watch.

**Play it yourself:** open these in separate tabs. Each tab keeps its own login. The password is always `tomato-demo`.

| Role | Page | Email |
|---|---|---|
| Customer | [`/#/order`](https://tomato-live-beta.vercel.app/#/order) | `customer@tomato.demo` |
| Restaurant | [`/#/kitchen`](https://tomato-live-beta.vercel.app/#/kitchen) | `restaurant@tomato.demo`, `pizza@tomato.demo` or `dosa@tomato.demo` |
| Rider | [`/#/ride`](https://tomato-live-beta.vercel.app/#/ride) | `rider@tomato.demo` |
| Ops | [`/#/ops`](https://tomato-live-beta.vercel.app/#/ops) | `ops@tomato.demo` |

1. **Customer:** add a dish, place the order, press Pay.
2. **Restaurant:** choose the same kitchen, accept, then press *Food is ready*.
3. **Rider:** go online, take the offer, ride to the kitchen, ride to the customer.
4. Watch the customer tab while the rider moves.

## How it works

```mermaid
flowchart LR
  C[Customer] -->|order, pay| API[Spring Boot app]
  K[Restaurant] -->|food is ready| API
  API -->|order + job| PG[(PostgreSQL<br/>orders, offers, queue)]
  PG -->|next job| W[Dispatch workers]
  RD[(Redis<br/>rider positions)] -->|who is nearest?| W
  W -->|offer, 30 s| R[Rider]
  R -->|location| RD
  RD -->|live updates| C
```

1. The customer orders and pays. The restaurant cooks and marks the food `READY`.
2. "Food is ready" and "this order needs a rider" are saved together, so an order cannot get lost in between.
3. A worker takes the order from the queue, asks Redis who is nearest, and makes that rider an offer.
4. The rider accepts and rides. Each location update goes to Redis and straight on to the customer's map.

PostgreSQL keeps what must never be lost: orders, payments, offers. Redis keeps what is only true right now: where riders are.

## How it handles 300 orders at once

Orders never go straight to riders. They wait in a queue, and a few workers take them out safely.

| Problem | Solution | Code |
|---|---|---|
| 300 orders become ready together | They wait in a PostgreSQL queue. 8 workers take them, longest-waiting first | [`DispatchQueue`](src/main/java/com/tomato/live/dispatch/DispatchQueue.java), [`DispatchWorker`](src/main/java/com/tomato/live/dispatch/DispatchWorker.java) |
| Two workers take the same order | `FOR UPDATE SKIP LOCKED`: a worker skips rows another worker holds | [`DispatchQueue`](src/main/java/com/tomato/live/dispatch/DispatchQueue.java) |
| Two riders get the same order | Every step locks the order first | [`DispatchService`](src/main/java/com/tomato/live/dispatch/DispatchService.java) |
| A rider gets too many orders | A place is reserved when the offer is *made*, not when it is accepted | [`OfferRepository`](src/main/java/com/tomato/live/dispatch/OfferRepository.java) |
| A rider accepts after 30 seconds | The time is checked again after the lock. They get `409 OFFER_EXPIRED` | [`DispatchService`](src/main/java/com/tomato/live/dispatch/DispatchService.java) |
| The Java code has a bug | Database rules still refuse a second rider or an overloaded one | [`V1__init.sql`](src/main/resources/db/migration/V1__init.sql) |
| Many location updates | They go only to Redis, never to PostgreSQL | [`LocationStore`](src/main/java/com/tomato/live/rider/LocationStore.java) |
| All riders are full | The order waits in the queue and is tried again every 2 seconds | [`DispatchService`](src/main/java/com/tomato/live/dispatch/DispatchService.java) |

Several copies of the app can run side by side, because they share the same queue. [ARCHITECTURE.md](ARCHITECTURE.md) explains each decision and what it costs.

## Run it on your computer

You need [Docker](https://www.docker.com/products/docker-desktop/).

```bash
git clone https://github.com/Nitin571/tomato-live
cd tomato-live
docker compose up --build
```

Open http://localhost:8090. The database, Redis and test logins are created for you.

**See 300 orders run.** In a second terminal, in the same folder (needs Node 20 or newer):

```bash
node simulator/simulate.mjs --riders 100 --orders 300 --seconds 60 --speed 200
```

It takes about a minute and a half. At the end, look for `300 / 300 / 300 of 300` and `rule violations : 0`. If a rule is broken or an order is not delivered, it ends with an error.

**Run the tests** (needs Java 21 and Maven; they start their own PostgreSQL and Redis in Docker):

```bash
mvn verify
```

## Tests and results

**Load simulator**, 26 December 2026, on one local server limited to 1 CPU and 2 GB, 100 riders who can carry 2 orders each:

| | 300 orders in 60 seconds | 300 orders in 1 second |
|---|---|---|
| Got a rider | 300 | 300 |
| Delivered before the test ended | 300 | 291, the other 9 were on their way |
| Orders given to two riders | 0 | 0 |
| Riders over their limit | 0 | 0 |
| Failed requests | 0 | 0 |
| Ready until the rider sees the offer, median | 0.6 s | 1.8 s |

In the 1 second test, 100 riders can carry only 200 orders at a time, so the rest had to wait for a free rider, some for about a minute.

**Automated tests:** `mvn verify` runs 23 tests against a real PostgreSQL and Redis, most of them over HTTP: many accepts at the same moment, late accepts, rider limits, repeated payments, tracking and support. GitHub runs them on every push.

**Live site**, 26 December 2026: 27 checks over the public API passed, covering login, orders, payment, dispatch, the 30 second timeout, tracking and support. A small run of 20 orders with 10 riders was fully delivered. The 300-order load was **not** run there, because Vercel does not allow load tests without permission.

**Vercel freeze:** Vercel pauses the app when no request runs. In a simulated pause, an ignored offer still expired and the next rider was asked after 30.3 seconds.

## API

| Method and path | Who | What |
|---|---|---|
| `POST /api/orders` | customer | Create. Needs an `Idempotency-Key` header |
| `GET /api/orders` | anyone logged in | My latest 50 orders |
| `GET /api/orders/:id` | people on the order | One order |
| `POST /api/orders/:id/status` | restaurant, rider, customer | Next step |
| `GET /api/orders/:id/track` | people on the order | Live events (SSE) |
| `POST /api/riders/:id/location` | rider | Location ping |
| `GET /api/riders/:id/offers` | rider | Open offers |
| `POST /api/riders/:id/offers/:offerId/accept` | rider | Accept |
| `POST /api/payments/webhook` | payment provider | Signed with `X-Signature: t=..,v1=..` |
| `POST /api/support/ask` | customer | Tools: `get_order_status`, `get_delay_report` |
| `POST /api/eval/actors` | test hook | Only with `EVAL_HOOKS_ENABLED=true` |

The full list with request bodies is at `/docs`.

## Project folders

The Java code is in `src/main/java/com/tomato/live`:

| Folder | What is inside |
|---|---|
| `order` | Orders, their steps, idempotency |
| `dispatch` | The queue, the workers, offers to riders, surge |
| `rider` | Rider locations, online and offline |
| `tracking` | Live updates and arrival time |
| `payment` | Signed payment messages |
| `support` | Answers to customer questions |
| `ops` | Late orders and their reasons |
| `auth` | Login, roles, rate limits |
| `serverless` | Keeps the app awake on Vercel while there is work |
| `eval`, `demo` | Test users and demo restaurants |

Outside it: web pages in `src/main/resources/static`, database tables in `src/main/resources/db/migration`, tests in `src/test`, the load test in `simulator`.

## Settings

All of them are in [.env.example](.env.example) with an explanation. Locally you need none.

## Deploy for free: Vercel + Neon + Upstash

Vercel runs the app from the `Dockerfile`. It has no database of its own, so Postgres and Redis come from two other free services.

1. **[Vercel](https://vercel.com/new)**: import this repository. `vercel.json` already sets the project type to *Container*.
2. In the project, open **Storage** and add **Neon**: region Washington, D.C., Free plan, Auth off. Connect it to the project and leave the connection name empty. It adds `DATABASE_URL` and `DATABASE_URL_UNPOOLED`.
3. In **Storage**, add **Upstash > Redis** with the same region and the Free plan. It adds `REDIS_URL`.
4. In **Environment Variables**, add the other variables marked "Needed" in `.env.example`. `PUBLIC_URL` is the address under *Domains*, and Vercel only accepts it as type *Config*. Without `JWT_SECRET` the app does not start.
5. **Deployments > Redeploy**. New settings only work after this.
6. Open the link in a private window and press **Watch a live delivery**.

Free limits to know: Vercel includes 4 hours of CPU time a month and Upstash 500,000 commands a month. Normal use fits. Run the load simulator locally, not against the live link: Vercel does not allow load tests without permission.

## Known limits

- **A rider who accepts and then disappears** is not replaced automatically. Ops sees `RIDER_OFFLINE`, and the restaurant can cancel.
- **Payments are simulated.** The signed messages are real, but no money moves. Refunds are only marked `REFUND_PENDING`.
- **Support answers use a template** unless an Anthropic API key is set. The Claude version was tested only against a fake Claude server.
- **Arrival times** use straight-line distance and know nothing about traffic.
- **The demo logins and the test hook are public on purpose.** Turn both off for real use.

## AI usage log

This project was built with Claude Code (Anthropic's Claude Opus 5.6).

| Part | Who did it |
|---|---|
| Project brief | Given |
| Choice of Java, Vercel, free services, and the look of the site | Me |
| Architecture, Java code, SQL, web pages, tests, simulator, docs | Written by Claude at my request |
| Running tests and load simulations, finding and fixing the bugs below | Claude |

Problems found by testing AI-written code, and fixed:

- **The dispatch queue could take more jobs than it asked for.** Postgres sometimes ran the inner query once per row (asked for 2, got 21), and the worker stopped. A repeated load run found it. Now fixed, with a test that recreates it.
- **Offers froze on Vercel.** When no request was running, the 30 second timeout did not happen. Found by pausing the app the way Vercel does.
- **One rider lookup used hundreds of Redis commands.** Now four, so it fits the free plan.
- **A race test could hide its own failure** because it checked inside a background thread. Rewritten.
