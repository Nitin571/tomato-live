import { $, api, busy, clock, DEMO, DEMO_PASSWORD, esc, HOME, LiveMap, login, minutes, money, path, sleep, toast, track } from './core.js';
import { dish } from './food.js';

const SEATS = [
  ['RESTAURANT', 'For restaurants', 'Accept orders, cook, and a rider is called the moment the food is ready.', 'Open the kitchen'],
  ['RIDER', 'For riders', 'Go online when you like. The nearest orders come to you, with 30 seconds to say yes.', 'Start a shift'],
  ['ADMIN', 'Operations', 'Demand, free riders, and the reason behind every late order.', 'Open the dashboard'],
];
const COVER = { 'Dosa Darshini': 'Masala dosa', 'Pyaaz & Co.': 'Dal baati churma', 'Slow Oven': 'Margherita' };

export function landing(main, config) {
  main.className = 'home';
  main.innerHTML = `
    <section class="hero"><div>
      <div><h1>Hungry? Jaipur is cooking.</h1>
        <p class="lead">Kachori, dosa or a wood-fired pizza. Order in a minute and follow your rider all the way to the door.</p>
        <div class="row"><a class="btn light" href="#/order">Order food</a>${config.test_hooks ? '<button class="ghost" id="see">See how delivery works</button>' : ''}</div></div>
      <div class="spread">${['Margherita', 'Masala dosa', 'Dal baati churma', 'Tomato soup'].map(dish).join('')}</div>
    </div></section>
    <section class="band" id="near" hidden><h2>Kitchens near you</h2><div class="kitchens"></div></section>
    <section class="band" id="live"><div class="page-head"><div><h2>Follow every turn</h2><p class="soft">We ask the nearest free rider first. From then on, the map moves when your rider moves.</p></div>
        ${config.test_hooks ? '<button id="play">Watch a live delivery</button>' : ''}</div>
      <div class="stage">
        <div class="map" aria-label="Map of the delivery"></div>
        <div class="receipt"><h3>Order updates</h3><ol id="log" aria-live="polite"><li><span>Press “Watch a live delivery” to send a sample order across the city.</span></li></ol></div>
        <div class="eta-chip" hidden><span>Arrives in</span><b id="eta"></b></div>
      </div></section>
    ${config.demo_accounts ? `<section class="band" aria-labelledby="seats"><h2 id="seats">Work with Tomato Live</h2>
      <div class="seats">${SEATS.map(([role, title, text, cta]) => `<div class="seat"><h3>${title}</h3><p class="soft">${text}</p><button class="quiet" data-role="${role}">${cta}</button></div>`).join('')}</div>
      <p class="soft small note">These open with a sample account. Use a separate tab for each one.</p></section>` : ''}`;

  api('GET', '/api/restaurants', undefined, { token: null }).then(({ restaurants }) => {
    if (!life.on || !restaurants.length) return;
    $('.kitchens').innerHTML = restaurants.map(r => `<a class="kitchen" href="#/order"><span class="cover">${dish(COVER[r.name] ?? r.menu[0]?.name)}</span>
      <b>${esc(r.name)}</b><span class="soft">${esc(r.cuisine)}</span><span class="soft small">Dishes from ${money(Math.min(...r.menu.map(d => d.price)))}</span></a>`).join('');
    $('#near').hidden = false;
  }).catch(() => {});

  const map = new LiveMap($('.stage .map'), [26.9124, 75.7873], 14);
  const life = { on: true, stop: [] };
  main.querySelectorAll('[data-role]').forEach(b => b.onclick = () => busy(b, async () => {
    await login(DEMO[b.dataset.role], DEMO_PASSWORD);
    location.hash = HOME[b.dataset.role];
  }));
  const play = $('#play');
  if ($('#see')) $('#see').onclick = () => $('#live').scrollIntoView({ behavior: 'smooth' });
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
  print('Order placed', `Masala dosa and filter coffee, ${money(order.total)}`);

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
  print('Payment confirmed');
  await sleep(900);
  await kitchen('POST', `/api/orders/${order.id}/status`, { status: 'ACCEPTED' });
  print('The kitchen is cooking');
  await sleep(1800);
  await rider('POST', `${riderPath}/location`, pos);
  const readyAt = performance.now();
  await kitchen('POST', `/api/orders/${order.id}/status`, { status: 'READY' });
  print('Food is ready', 'Looking for the nearest rider');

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
  print('Picked up', 'On the way to the customer');
  await ride(home, 13);
  await rider('POST', `/api/orders/${order.id}/status`, { status: 'DELIVERED' });
  for (let i = 0; last !== 'DELIVERED' && i < 20; i++) await sleep(150);
  print('Delivered. Enjoy!');
}
