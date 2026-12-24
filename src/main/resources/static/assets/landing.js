import { $, api, busy, clock, DEMO, DEMO_PASSWORD, esc, HOME, LiveMap, login, minutes, money, path, sleep, toast, track } from './core.js';

const SEATS = [
  ['CUSTOMER', 'Order', 'Pick a dish, pay, and follow it to your door.', 'Enter as customer'],
  ['RESTAURANT', 'Cook', 'Accept tickets and call for a rider when it is hot.', 'Enter as restaurant'],
  ['RIDER', 'Ride', 'Go online, take offers within 30 seconds, deliver.', 'Enter as rider'],
  ['ADMIN', 'Run it', 'See demand, free riders and why orders run late.', 'Enter as ops'],
];

export function landing(main, config) {
  main.innerHTML = `
    <section class="hero">
      <div>
        <h1>Hot food, <em>on the move.</em></h1>
        <p class="lead">The nearest free rider gets your order in seconds. You watch every turn until it reaches your door.</p>
        <div class="row">
          ${config.test_hooks ? '<button id="play">Watch a live delivery</button>' : ''}
          <a class="btn quiet" href="#/order">Order food</a>
        </div>
      </div>
      <div class="stage">
        <div class="map" aria-label="Map of the delivery"></div>
        <div class="receipt"><h3>Order ticket</h3><ol id="log" aria-live="polite"><li><time>--:--</time><span>Waiting for an order</span></li></ol></div>
        <div class="eta-chip" hidden><span>Arrives in</span><b id="eta"></b></div>
      </div>
    </section>
    ${config.demo_accounts ? `<section aria-labelledby="seats"><h2 id="seats">Take a seat</h2>
      <p class="soft">Open each one in its own tab and pass an order between them.</p>
      <div class="seats">${SEATS.map(([role, title, text, cta]) => `<div class="seat"><h3>${title}</h3><p class="soft">${text}</p><button class="quiet" data-role="${role}">${cta}</button></div>`).join('')}</div></section>` : ''}`;

  const map = new LiveMap($('.stage .map'), [26.9124, 75.7873], 14);
  const life = { on: true, stop: [] };
  main.querySelectorAll('[data-role]').forEach(b => b.onclick = () => busy(b, async () => {
    await login(DEMO[b.dataset.role], DEMO_PASSWORD);
    location.hash = HOME[b.dataset.role];
  }));
  const play = $('#play');
  if (play) play.onclick = async () => {
    play.disabled = true;
    play.textContent = 'Delivering…';
    try { await deliver(map, life); } catch (e) { if (life.on) toast(e.message); }
    if (life.on) { play.disabled = false; play.textContent = 'Watch another one'; }
  };
  return () => { life.on = false; life.stop.forEach(f => f()); map.destroy(); };
}

/** One complete order through the real API: four people, one browser. Nothing on this screen is faked. */
async function deliver(map, life) {
  const log = $('#log'), chip = $('.eta-chip');
  log.innerHTML = '';
  const print = (text, detail) => {
    if (!life.on) return;
    log.insertAdjacentHTML('beforeend', `<li class="print"><time>${clock(Date.now())}</time><span>${esc(text)}</span>${detail ? `<small>${esc(detail)}</small>` : ''}</li>`);
    while (log.children.length > (innerWidth > 560 ? 8 : 4)) log.firstElementChild.remove();
  };
  const as = who => (method, url, body, headers) => {
    if (!life.on) throw new Error('left');
    return api(method, url, body, { token: who.token, headers });
  };

  // Somewhere in the south of Jaipur, away from the demo restaurants and from other visitors.
  const near = { lat: 26.70 + Math.random() * 0.1, lng: 75.72 + Math.random() * 0.16 };
  const cast = await api('POST', '/api/eval/actors', { riders: 1, restaurants: 1, customers: 1, near, rider_capacity: 2 }, { token: null });
  const [customer, kitchen, rider] = [cast.customers[0], cast.restaurants[0], cast.riders[0]].map(as);
  const riderPath = `/api/riders/${cast.riders[0].id}`;

  const order = await customer('POST', '/api/orders', { restaurant_id: cast.restaurants[0].id, items: [{ name: 'Masala dosa', qty: 2, price: 120 }, { name: 'Filter coffee', qty: 2, price: 50 }],
    drop: { lat: near.lat + 0.011, lng: near.lng + 0.012 } }, { 'Idempotency-Key': crypto.randomUUID() });
  if (!life.on) return;
  const shop = order.restaurant_location, home = order.drop;
  let pos = { lat: shop.lat - 0.008, lng: shop.lng + 0.006 };
  const wide = innerWidth > 560;
  map.pin('rider', 'rider', null);
  map.pin('shop', 'shop-pin', shop, 'Restaurant');
  map.pin('home', 'home', home, 'Customer');
  map.route([pos, shop, home]);
  map.fit([pos, shop, home], wide ? { paddingTopLeft: [50, 60], paddingBottomRight: [330, 60] } : { paddingTopLeft: [40, 80], paddingBottomRight: [40, 320] });
  print(`Order placed, ${money(order.total)}`, `POST /api/orders`);

  let last = '';
  life.stop.push(track(order.id, cast.customers[0].token, u => {
    if (!life.on) return;
    map.pin('rider', 'rider', u.rider_location, 'Rider');
    chip.hidden = u.status === 'DELIVERED';
    $('#eta').textContent = `${minutes(u.eta_seconds ?? 0)} min`;
    last = u.status;
  }));

  await rider('POST', `${riderPath}/location`, pos);
  await sleep(900);
  await customer('POST', '/api/payments/mock/pay', { order_id: order.id });
  print('Payment confirmed', 'signed webhook checked');
  await sleep(900);
  await kitchen('POST', `/api/orders/${order.id}/status`, { status: 'ACCEPTED' });
  print('Kitchen is cooking', 'status ACCEPTED');
  await sleep(1800);
  await rider('POST', `${riderPath}/location`, pos);
  const readyAt = performance.now();
  await kitchen('POST', `/api/orders/${order.id}/status`, { status: 'READY' });
  print('Food is ready', 'dispatch queue woken');

  let offer;
  for (let i = 0; !offer && i < 60; i++) {
    offer = (await rider('GET', `${riderPath}/offers`)).offers.find(o => o.order_id === order.id);
    if (!offer) await sleep(400);
  }
  if (!offer) throw new Error('No rider was offered this order. Try another one.');
  print('Nearest rider asked', `${offer.distance_m} m away, found in ${((performance.now() - readyAt) / 1000).toFixed(1)} s`);
  await sleep(900);
  await rider('POST', `${riderPath}/offers/${offer.offer_id}/accept`);
  print('Rider said yes');

  const ride = async (to, steps) => {
    for (const p of path(pos, to, steps)) { pos = p; await rider('POST', `${riderPath}/location`, p); await sleep(1000); }
  };
  await ride(shop, 7);
  await rider('POST', `/api/orders/${order.id}/status`, { status: 'PICKED_UP' });
  print('Picked up', 'status PICKED_UP');
  await ride(home, 13);
  await rider('POST', `/api/orders/${order.id}/status`, { status: 'DELIVERED' });
  for (let i = 0; last !== 'DELIVERED' && i < 20; i++) await sleep(150);
  print('Delivered. Enjoy!', "live stream closed");
}
