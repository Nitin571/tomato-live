# Tomato Live

**The backend of a food delivery app: it takes an order, finds the nearest free rider in seconds, and shows the rider moving on a map until the food arrives.**

**Live site:** https://tomato-live-beta.vercel.app · **API docs:** [/docs](https://tomato-live-beta.vercel.app/docs) · **Design in detail:** [ARCHITECTURE.md](ARCHITECTURE.md)

**Built with:** Java 21, Spring Boot 3.5, PostgreSQL, Redis, Server-Sent Events, plain HTML/CSS/JavaScript

**On this page:** [Problem statement](#problem-statement) · [Feature status](#feature-status) · [Try it](#try-it) · [How it works](#how-it-works) · [300 orders at once](#how-it-handles-300-orders-at-once) · [AI support](#ai-support) · [Run it](#run-it-on-your-computer) · [Tests](#tests-and-results) · [API](#api) · [Deploy](#deploy-for-free-vercel--neon--upstash) · [Known limits](#known-limits) · [AI usage log](#ai-usage-log)

## Problem statement

Tomato delivers 50,000 orders a day in one city. When food is ready, the nearest free rider must be assigned within seconds.

- No order may go to two riders.
- No rider may take more orders than they can carry.
- Customers must see the rider move live, with an arrival time (ETA).

The task was to build the backend for this. The web pages are an extra, so the whole flow can be seen and tried.

Four kinds of people use it:

| Who | What they do |
|---|---|
| **Customer** | Orders food, pays, watches the rider live, asks "where is my order?" |
| **Restaurant** | Accepts the order and marks the food as ready |
| **Rider** | Shares their location, accepts or declines offers, delivers |
| **Admin** (ops) | Sees late orders with the reason, and whether there are enough riders |

## Feature status

**Mandatory: all seven work on the live link.**

| | Requirement | How this project does it | Status | Code |
|---|---|---|---|---|
| **M1** | Login and roles | JWT login for customer, restaurant, rider and admin. Input is checked, and every error has the same shape | Done | [`auth`](src/main/java/com/tomato/live/auth), [`common`](src/main/java/com/tomato/live/common) |
| **M2** | Order state machine | `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. Skipping a step is refused, and there are rules for who can cancel and when. The same `Idempotency-Key` never makes a second order | Done | [`order`](src/main/java/com/tomato/live/order) |
| **M3** | Rider locations | Every ping goes to Redis GEO, never to PostgreSQL. A rider who is silent for 60 seconds goes offline | Done | [`rider`](src/main/java/com/tomato/live/rider) |
| **M4** | Dispatch | The nearest free rider gets an offer for 30 seconds, then the next rider is asked. Never two riders for one order, never more than a rider's capacity | Done | [`dispatch`](src/main/java/com/tomato/live/dispatch) |
| **M5** | Live tracking | The customer gets the status, rider position and a changing ETA over Server-Sent Events | Done | [`tracking`](src/main/java/com/tomato/live/tracking) |
| **M6** | Payments | A mock provider sends a signed webhook. Forged and old ones are refused, a repeated one changes nothing, and a restaurant can accept only a paid order | Done, no real money moves | [`payment`](src/main/java/com/tomato/live/payment) |
| **M7** | AI support | Answers "where is my order?" and "why is it late?" first, and general questions too. Every fact about an order comes from tools that read the real order. Late orders are sorted by reason for ops | Done. Google Gemini words the answers on the live site, see [AI support](#ai-support) | [`support`](src/main/java/com/tomato/live/support), [`ops`](src/main/java/com/tomato/live/ops) |

**Good to have and bonus**

| | Requirement | How this project does it | Status | Code |
|---|---|---|---|---|
| **G1** | Tests for dispatch races | Many orders, workers and accepts at the same moment, against a real PostgreSQL and Redis | Done | [`DispatchRaceTest`](src/test/java/com/tomato/live/DispatchRaceTest.java) |
| **G2** | Simulator | 100 moving riders and 200 orders by default, more if you ask | Done | [`simulate.mjs`](simulator/simulate.mjs) |
| **Bonus** | Batching | Two orders from one restaurant to the same area can share a rider | Done | [`dispatch`](src/main/java/com/tomato/live/dispatch) |
| **Bonus** | Surge | When orders outnumber free riders, the search starts wider and sharing is favoured more | Done | [`SurgeService`](src/main/java/com/tomato/live/dispatch/SurgeService.java) |
| **Bonus** | Rate limiting | Too many requests from one user get `429` | Done | [`RateLimitFilter`](src/main/java/com/tomato/live/auth/RateLimitFilter.java) |
| **Extra** | Replace a rider who disappears | If a rider accepts, goes offline and has not collected the food 3 minutes after accepting, the next rider is asked | Done | [`LostRiders`](src/main/java/com/tomato/live/dispatch/LostRiders.java) |
| **Extra** | Web pages | One page for each role, with a bar to switch between them. Login is optional, and customers can sign up. The menu has search, a kitchen filter and + / − buttons | Done | [`static`](src/main/resources/static) |

What is not done is listed under [Known limits](#known-limits).

**Expected architecture**

| Asked for | In this project |
|---|---|
| Order API | Spring Boot REST API |
| Async dispatch worker driven by a queue, never inside the HTTP request | Background workers that take jobs from a PostgreSQL queue |
| Rider location ingestion | One small Redis script per ping |
| Realtime gateway | Server-Sent Events at `GET /api/orders/:id/track` |

The rules behind this, such as "only the worker may dispatch", are checked by [`ArchitectureTest`](src/test/java/com/tomato/live/ArchitectureTest.java) on every build. Details are in [ARCHITECTURE.md](ARCHITECTURE.md).

## Try it

The free server sleeps when nobody uses it, so the first page can take about 15 seconds.

**Fastest way:** open the [live site](https://tomato-live-beta.vercel.app) and press **Watch a live delivery**. One full order runs through the real API while you watch. If the demo customer has a paid order on its way, that real order is shown there live by itself.

**No login needed:** press **Order food**. The bar at the top (Customer, Restaurant, Rider, Operations) switches the role in one click, so one tab is enough for a whole order. Every page still uses a real login behind the scenes, with these sample accounts. The API always needs a token.

**With your own account (optional):** press **Log in** (it says **Switch account** while you use a sample account), then **Create an account**. The login page also lists the sample logins with a button for each role. To type one yourself, use an email below with the password `tomato-demo`.

| Role | Page | Email |
|---|---|---|
| Customer | [`/#/order`](https://tomato-live-beta.vercel.app/#/order) | `customer@tomato.demo` |
| Restaurant | [`/#/kitchen`](https://tomato-live-beta.vercel.app/#/kitchen) | `restaurant@tomato.demo`, `pizza@tomato.demo` or `dosa@tomato.demo` |
| Rider | [`/#/ride`](https://tomato-live-beta.vercel.app/#/ride) | `rider@tomato.demo` (Arjun, close by) or `rider2@tomato.demo` (Kabir, 3 km away) |
| Ops | [`/#/ops`](https://tomato-live-beta.vercel.app/#/ops) | `ops@tomato.demo` |

1. **Customer:** add a dish, place the order, press Pay.
2. **Restaurant:** choose the same kitchen, accept, then press *Food is ready*.
3. **Rider:** go online, take the offer, ride to the kitchen, ride to the customer.
4. **Customer:** choose Customer in the bar while the rider is riding. The ride goes on, and you see the rider move live with a changing arrival time.

**See an order move to the next rider:** on the rider page, put Arjun online, then choose Kabir and put Kabir online too. Both stay online while you switch between them. When Arjun presses *Not this one*, or lets the 30 seconds run out, Kabir gets the offer. If nobody else can take it, Arjun is asked again after a minute.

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
| A rider accepts and then disappears | The order goes back into the queue, as long as the food is still in the kitchen | [`LostRiders`](src/main/java/com/tomato/live/dispatch/LostRiders.java) |
| All riders are full | The order waits in the queue and is tried again every 2 seconds | [`DispatchService`](src/main/java/com/tomato/live/dispatch/DispatchService.java) |

Several copies of the app can run side by side, because they share the same queue. [ARCHITECTURE.md](ARCHITECTURE.md) explains each decision and what it costs.

## AI support

1. The customer asks a question. "Where is my order?" and "Why is it late?" come first. It also answers "What did I order?", "Can I cancel?" and general questions.
2. Three tools read the real data: `get_order_status`, `get_delay_report` and `get_order_details`. They only show orders the caller is allowed to see.
3. If `GEMINI_API_KEY` or `ANTHROPIC_API_KEY` is set, Google Gemini or Claude calls these tools and writes the answer. The status, the minutes and the prices in its answer are then compared with the tool results. A general answer that used no tool must not say anything about the order, a time or a price.
4. If they do not match, the AI cannot be reached, or no key is set, a fixed template writes the answer from the same facts.

This check is there to stop an invented status from reaching the customer. It looks at words and numbers, so a general answer can still contain an ordinary mistake. `answered_by` in the response says who wrote it, and `tool_calls` shows the data behind it. The live site uses Gemini (`gemini-3.5-flash-lite`, free tier).

Delay reasons for ops come from fixed rules, not from AI: each step has a time limit, and the step that went furthest over it is the main reason.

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

**Automated tests:** `mvn verify` runs 37 tests. Three check the architecture rules. The others use a real PostgreSQL or Redis or go over HTTP: many accepts at the same moment, late accepts, a rider who disappears, rider limits, repeated payments, surge, rate limiting, tracking and support. GitHub runs them on every push.

**Live site**, 26 and 27 December 2026: 27 checks over the public API passed, covering login, orders, payment, dispatch, the 30 second timeout, tracking and support. A small run of 20 orders with 10 riders was fully delivered. Gemini answered real questions in English and Hindi with the correct status, and refused to call an order delivered when it was not. The three bonus features were checked there too: one rider carried two orders, 10 waiting orders for 8 free places were noticed as busy, and the 21st login try within a minute got `429`. The 300-order load was **not** run there, because Vercel does not allow load tests without permission.

**Vercel freeze:** Vercel pauses the app when no request runs. In a simulated pause, an ignored offer still expired and the next rider was asked after 30.3 seconds.

## API

| Method and path | Who | What |
|---|---|---|
| `POST /api/auth/register`, `POST /api/auth/login` | everyone | Get a login token. All calls below need it, except the restaurant list, the payment webhook and the test hook |
| `GET /api/restaurants` | everyone | Restaurants with their menus |
| `POST /api/orders` | customer | Create. Needs an `Idempotency-Key` header |
| `GET /api/orders` | anyone logged in | My latest 50 orders. An admin sees everyone's |
| `GET /api/orders/:id` | people on the order | One order |
| `POST /api/orders/:id/status` | restaurant, rider, customer, admin | Next step, or cancel |
| `GET /api/orders/:id/track` | people on the order | Live events (SSE) |
| `POST /api/riders/:id/location` | rider | Location ping |
| `GET /api/riders/:id` | rider, admin | Online or not, position, how many orders they carry and can carry |
| `GET /api/riders/:id/offers` | rider, admin | Open offers |
| `POST /api/riders/:id/offers/:offerId/accept` | rider | Accept |
| `POST /api/riders/:id/offers/:offerId/reject` | rider | Decline, so the next rider is asked at once |
| `POST /api/payments/webhook` | payment provider | Signed with `X-Signature: t=..,v1=..` |
| `POST /api/support/ask` | anyone logged in | Tools: `get_order_status`, `get_delay_report`, `get_order_details` |
| `GET /api/ops/delays`, `GET /api/ops/surge` | admin | Late orders with the reason, and whether there are enough riders |
| `POST /api/eval/actors` | test hook | Only with `EVAL_HOOKS_ENABLED=true` |

The full list with request bodies is at `/docs`.

**Payment webhook.** Body: `{"id", "type": "payment.succeeded", "data": {"order_id", "amount"}}`. Header: `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`.

**Test hook.** `POST /api/eval/actors` creates riders, restaurants and customers with login tokens:

```json
{"riders": 3, "restaurants": 1, "customers": 1, "near": {"lat": 12.9716, "lng": 77.5946}, "rider_capacity": 2}
```

**Live tracking.** `GET /api/orders/:id/track` first sends a `snapshot` event, then `status`, `location` and `eta` events. Each one carries the full current state.

**Errors** always look like this:

```json
{"error": {"code": "ILLEGAL_TRANSITION", "message": "An order cannot go from PLACED to READY", "details": [], "request_id": "..."}}
```

## Project folders

The Java code is in `src/main/java/com/tomato/live`:

| Folder | What is inside |
|---|---|
| `order` | Orders, their steps, idempotency |
| `dispatch` | The queue, the workers, offers to riders, surge |
| `rider` | Rider locations, online and offline |
| `tracking` | Live updates and arrival time |
| `payment` | Signed payment messages |
| `restaurant` | Restaurants and their menus |
| `support` | Answers to customer questions |
| `ops` | Late orders and their reasons |
| `auth` | Login, roles, rate limits |
| `serverless` | Keeps the app awake on Vercel while there is work |
| `eval`, `demo` | Test users and demo restaurants |
| `common`, `config` | Shared error format, distances, settings |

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

- **A rider who disappears after collecting the food** is not replaced, because the food is with them. Ops sees `RIDER_OFFLINE`.
- **On Vercel, a rider who disappears before collecting** is replaced only while the app is awake, for example while the customer has the tracking page open. When it sleeps, this waits for the next visit.
- **Payments are simulated.** The signed messages are real, but no money moves. Refunds are only marked `REFUND_PENDING`.
- **Support answers use a template** when no AI key is set, or when the free Gemini limit is reached. The Claude version was tested only against a fake Claude server.
- **Questions and order details go to Google** when Gemini answers. On the free tier Google may use them to improve its products, so real customers would need the paid tier.
- **Arrival times** use straight-line distance and know nothing about traffic.
- **Sign-up** does not check that an email address is real, and there is no "forgot password". The website signs up customers only; restaurants and riders can register through the API.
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
- **A freshly started server once stopped answering** when many first requests arrived at the same moment. Its virtual threads were blocking each other, a known weakness of Java before 24. The first fix, normal threads, made offers about 9 times slower under load, so the server now runs on Java 25 instead, where this is solved. The freeze happened once and could not be repeated on purpose, so the diagnosis rests on what the stuck threads showed.
- **Strange input was answered with `500`.** A zero byte in a text or a far too big payment amount reached the database, which refused it. Now it is a normal `400`.
- **A race test could hide its own failure** because it checked inside a background thread. Rewritten.
