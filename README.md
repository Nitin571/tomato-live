# Tomato Live

Food delivery with live tracking: take an order, find the nearest free rider in seconds, and watch the rider move on a map until the food arrives.

**Live:** https://tomato-live-beta.vercel.app · **API docs:** [/docs](https://tomato-live-beta.vercel.app/docs) · **How it works:** [ARCHITECTURE.md](ARCHITECTURE.md)

**Built with:** Java 21, Spring Boot 3.5, PostgreSQL, Redis, Server-Sent Events, plain HTML/CSS/JavaScript

## Try it

The free server sleeps when nobody uses it, so the first page can take about 15 seconds.

Press **Watch a live delivery** on the home page. One full order runs through the real API while you watch.

To play it yourself, open these in separate tabs. Each tab keeps its own login.

| Role | Page | Email | Password |
|---|---|---|---|
| Customer | `/#/order` | `customer@tomato.demo` | `tomato-demo` |
| Restaurant | `/#/kitchen` | `restaurant@tomato.demo` (also `pizza@`, `dosa@`) | `tomato-demo` |
| Rider | `/#/ride` | `rider@tomato.demo` | `tomato-demo` |
| Ops | `/#/ops` | `ops@tomato.demo` | `tomato-demo` |

1. **Customer:** add a dish, place the order, press Pay.
2. **Restaurant:** choose the same kitchen, accept, then press *Food is ready*.
3. **Rider:** go online, take the offer, ride to the kitchen, ride to the customer.
4. Watch the customer tab while the rider moves.

## Setup

You need Docker.

```bash
docker compose up --build
```

Open http://localhost:8090. The database, Redis and test logins are created for you.

Tests (Java 21 and Maven; they start their own Postgres and Redis in Docker):

```bash
mvn verify
```

Load simulator (Node 20+). It exits with an error if any rule is broken or an order is not delivered:

```bash
node simulator/simulate.mjs --riders 100 --orders 300 --seconds 60 --speed 200
```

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

## Feature status

| Feature | Status | Where |
|---|---|---|
| Orders, strict state machine, idempotency key | Done | `order` |
| Login and roles (customer, restaurant, rider, admin) | Done | `auth` |
| Rider locations, online/offline | Done | `rider` |
| Dispatch queue, 30 s offers, no double assignment | Done | `dispatch` |
| Live tracking (SSE) and ETA | Done | `tracking` |
| Signed payment webhook, replay protection | Done, provider is simulated | `payment` |
| Support answers from real data | Done. Claude wording is optional and tested only against a fake Claude server | `support` |
| Bonus: batching, surge, delay reasons, rate limits | Done | `dispatch`, `ops`, `auth` |
| Bonus: simulator | Done | `simulator` |
| Web pages for all four roles | Done | `src/main/resources/static` |
| Refunds | Only marked `REFUND_PENDING`, no money moves | `payment` |
| Moving an order when a rider disappears after accepting | Not done. Ops sees it as `RIDER_OFFLINE` | |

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

## Tests and checks

- `mvn verify` runs 23 tests over real HTTP with a real Postgres and Redis: races on one order, 10-way accepts, late accepts, rider capacity, webhook replay, tracking, support, and the job queue.
- Simulator, on one server limited to 1 CPU: 300 orders in 60 seconds with 100 riders, all 300 delivered, 0 rule violations, 0 request errors. Half of the riders saw their offer within 0.6 seconds of the food being ready (they ask once a second).
- A simulated Vercel freeze (the app is paused whenever no request runs): an ignored offer still expired and the next rider was asked at 30.3 seconds.
- The live link, checked on 26 December 2026: 27 checks over the public API passed, covering login, orders, payment, dispatch, the 30 second timeout, tracking and support. The load simulator was not run there.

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
