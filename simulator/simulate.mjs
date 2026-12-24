#!/usr/bin/env node
// A busy evening for Tomato Live. Needs Node 20+, no packages.
//   node simulator/simulate.mjs --url http://localhost:8090 --riders 100 --orders 200 --seconds 120
// It talks to the public API only, keeps its own record of who got what, and exits with code 1 if any rule was broken.
import { createHmac, randomUUID } from 'node:crypto';
import { parseArgs } from 'node:util';

const { values: a } = parseArgs({ options: {
  url: { type: 'string', default: 'http://localhost:8090' },
  riders: { type: 'string', default: '100' },
  orders: { type: 'string', default: '200' },
  seconds: { type: 'string', default: '120' },     // orders are spread over this time
  capacity: { type: 'string', default: '2' },
  speed: { type: 'string', default: '80' },         // rider speed in metres per second: faster than life, so riders come free again
  secret: { type: 'string', default: 'whsec_aiopen_r2_test' },
} });
const [RIDERS, ORDERS, SECONDS, CAPACITY, SPEED] = [a.riders, a.orders, a.seconds, a.capacity, a.speed].map(Number);
const CENTER = { lat: 12.9716, lng: 77.5946 };
const IGNORE = 0.03;            // share of offers a rider does not answer (they time out after 30 s)

const sleep = ms => new Promise(r => setTimeout(r, ms));
const problems = [], errors = {};
const readyAt = new Map(), offeredAt = new Map(), assignedTo = new Map(), delivered = new Set();
const load = new Map();
let sseEvents = 0, sseLocations = 0, pings = 0, ignored = 0, lateAccepts = 0;

async function api(method, path, token, body, headers = {}) {
  try {
    const res = await fetch(a.url + path, { method, signal: AbortSignal.timeout(20_000), body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
      headers: { 'Content-Type': 'application/json', ...(token && { Authorization: `Bearer ${token}` }), ...headers } });
    const json = await res.json().catch(() => null);
    if (res.status >= 500 || res.status === 429) errors[res.status] = (errors[res.status] ?? 0) + 1;
    return { status: res.status, json };
  } catch (e) {
    errors[e.name] = (errors[e.name] ?? 0) + 1;
    return { status: 0, json: null };
  }
}

const metres = (p, q) => Math.hypot((q.lat - p.lat) * 111_320, (q.lng - p.lng) * 111_320 * Math.cos(p.lat * Math.PI / 180));
const nearby = (p, m) => ({ lat: p.lat + (Math.random() - .5) * 2 * m / 111_320, lng: p.lng + (Math.random() - .5) * 2 * m / 111_320 });

function pay(order) {
  const body = JSON.stringify({ id: `evt_${randomUUID()}`, type: 'payment.succeeded', data: { order_id: order.id, amount: order.total } });
  const t = Math.floor(Date.now() / 1000);
  const v1 = createHmac('sha256', a.secret).update(`${t}.${body}`).digest('hex');
  const send = () => api('POST', '/api/payments/webhook', null, body, { 'X-Signature': `t=${t},v1=${v1}` });
  return Promise.all([send(), send()]);             // providers do send things twice
}

async function placeOrder(customer, restaurant) {
  const body = { restaurant_id: restaurant.id, items: [{ name: 'Biryani', qty: 1 + Math.floor(Math.random() * 3), price: 249.5 }], drop: nearby(CENTER, 2500) };
  const key = { 'Idempotency-Key': randomUUID() };
  const both = await Promise.all([api('POST', '/api/orders', customer.token, body, key), api('POST', '/api/orders', customer.token, body, key)]);
  const order = both.find(r => r.json?.id)?.json;
  if (!order) return;
  if (both.every(r => r.json?.id) && both[0].json.id !== both[1].json.id) problems.push(`duplicate order for one Idempotency-Key: ${order.id}`);
  if (Math.random() < 0.1) track(order.id, customer.token);
  await pay(order);
  await api('POST', `/api/orders/${order.id}/status`, restaurant.token, { status: 'ACCEPTED' });
  await sleep(500);
  const r = await api('POST', `/api/orders/${order.id}/status`, restaurant.token, { status: 'READY' });
  if (r.status === 200) readyAt.set(order.id, { at: Date.now(), token: customer.token });
}

async function track(id, token) {
  try {
    const res = await fetch(`${a.url}/api/orders/${id}/track`, { headers: { Authorization: `Bearer ${token}` } });
    const text = new TextDecoder();
    for await (const chunk of res.body) for (const line of text.decode(chunk, { stream: true }).split('\n')) {
      if (line.startsWith('event:')) sseEvents++;
      if (line.startsWith('event:location')) sseLocations++;
    }
  } catch { /* the server or the end of the run closed it */ }
}

let running = true;
function startRider(rider) {
  const me = { ...rider, pos: nearby(CENTER, 2000), jobs: [], seen: new Set() };
  load.set(me.id, 0);
  const path = `/api/riders/${me.id}`;
  (async () => {                                    // GPS: every 5 seconds
    await sleep(Math.random() * 1000);
    while (running) { await api('POST', `${path}/location`, me.token, me.pos); pings++; await sleep(5000); }
  })();
  (async () => {                                    // looks for offers every second
    await sleep(Math.random() * 1000);
    while (running) {
      for (const o of (await api('GET', `${path}/offers`, me.token)).json?.offers ?? []) {
        if (me.seen.has(o.offer_id)) continue;
        me.seen.add(o.offer_id);
        if (!offeredAt.has(o.order_id)) offeredAt.set(o.order_id, Date.now());
        const accept = () => api('POST', `${path}/offers/${o.offer_id}/accept`, me.token);
        if (Math.random() < IGNORE) {
          ignored++;
          setTimeout(async () => { if (running) { lateAccepts++; if ((await accept()).status === 200) problems.push(`accept worked after the timeout: ${o.offer_id}`); } }, 31_000);
          continue;
        }
        // count the slot before asking, and send the accept twice at the same moment
        const won = (await Promise.all([accept(), accept()])).some(r => r.status === 200);
        if (!won) continue;
        if (assignedTo.has(o.order_id)) problems.push(`order ${o.order_id} went to ${assignedTo.get(o.order_id).rider} and ${me.id}`);
        assignedTo.set(o.order_id, { rider: me.id, at: Date.now() });
        load.set(me.id, load.get(me.id) + 1);
        if (load.get(me.id) > me.capacity) problems.push(`rider ${me.id} holds ${load.get(me.id)} orders, capacity ${me.capacity}`);
        me.jobs.push(o.order_id);
      }
      await sleep(1000);
    }
  })();
  const go = async to => {                          // moves in half-second steps
    while (running && metres(me.pos, to) > SPEED / 2) {
      const f = SPEED / 2 / metres(me.pos, to);
      me.pos = { lat: me.pos.lat + (to.lat - me.pos.lat) * f, lng: me.pos.lng + (to.lng - me.pos.lng) * f };
      await sleep(500);
    }
  };
  (async () => {                                    // rides
    while (running) {
      const id = me.jobs.shift();
      if (!id) { await sleep(300); continue; }
      const order = (await api('GET', `/api/orders/${id}`, me.token)).json;
      if (!order?.drop) { me.jobs.push(id); await sleep(500); continue; }
      await go(order.restaurant_location);
      await api('POST', `/api/orders/${id}/status`, me.token, { status: 'PICKED_UP' });
      await go(order.drop);
      load.set(me.id, load.get(me.id) - 1);
      const done = await api('POST', `/api/orders/${id}/status`, me.token, { status: 'DELIVERED' });
      if (done.status === 200) delivered.add(id);
    }
  })();
}

const pct = (list, p) => list.length ? (list.sort((x, y) => x - y)[Math.min(list.length - 1, Math.floor(list.length * p))] / 1000).toFixed(2) + ' s' : '-';

const setup = await api('POST', '/api/eval/actors', null, { riders: RIDERS, restaurants: 10, customers: 50, near: CENTER, rider_capacity: CAPACITY });
if (setup.status !== 200) { console.error('Could not create test users. Is EVAL_HOOKS_ENABLED=true on the server?', setup); process.exit(2); }
const { riders, restaurants, customers } = setup.json;
riders.forEach(startRider);
await sleep(1500);
console.log(`${RIDERS} riders online. Sending ${ORDERS} orders in ${SECONDS} s to ${a.url}`);

const start = Date.now(), placing = [];
for (let i = 0; i < ORDERS; i++) {
  await sleep(Math.max(0, start + i * SECONDS * 1000 / ORDERS - Date.now()));
  placing.push(placeOrder(customers[i % customers.length], restaurants[i % restaurants.length]));
  if (i % 50 === 49) console.log(`  ${i + 1} placed, ${assignedTo.size} assigned, ${delivered.size} delivered, ${problems.length} problems`);
}
await Promise.all(placing);
const deadline = Date.now() + 90_000;               // time for the last deliveries
while (delivered.size < readyAt.size && Date.now() < deadline) await sleep(500);
running = false;

// Compare our own record with what the server says.
const entries = [...readyAt.entries()];
for (let i = 0; i < entries.length; i += 20) await Promise.all(entries.slice(i, i + 20).map(async ([id, { token }]) => {
  const o = (await api('GET', `/api/orders/${id}`, token)).json;
  if (assignedTo.has(id) && o?.rider_id !== assignedTo.get(id).rider) problems.push(`order ${id}: server says ${o?.rider_id}, we saw ${assignedTo.get(id).rider}`);
}));

const waits = (map, f = x => x) => entries.filter(([id]) => map.has(id)).map(([id, r]) => Math.max(0, f(map.get(id)) - r.at));
console.log(`
orders READY / assigned / delivered : ${readyAt.size} / ${assignedTo.size} / ${delivered.size} of ${ORDERS}
READY -> rider sees offer (polls 1 s): median ${pct(waits(offeredAt), .5)}, 95% ${pct(waits(offeredAt), .95)}
READY -> rider assigned              : median ${pct(waits(assignedTo, x => x.at), .5)}, 95% ${pct(waits(assignedTo, x => x.at), .95)}
ignored offers / late accepts tried  : ${ignored} / ${lateAccepts}
location pings                       : ${pings}
tracking events (locations)          : ${sseEvents} (${sseLocations})
request errors                       : ${JSON.stringify(errors)}
rule violations                      : ${problems.length}`);
problems.slice(0, 20).forEach(p => console.log('  - ' + p));
if (delivered.size < ORDERS) console.log(`${ORDERS - delivered.size} orders were not delivered before the run ended. Riders may need more time or --speed.`);
process.exit(problems.length || delivered.size < ORDERS ? 1 : 0);
