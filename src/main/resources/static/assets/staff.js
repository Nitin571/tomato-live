// The three working screens: kitchen, rider and ops.
import { $, api, busy, clock, DEMO_KITCHENS, DEMO_PASSWORD, DEMO_RIDERS, esc, every, FINAL, LABEL, LiveMap, login, minutes, money, path, session, short, sleep, toast } from './core.js';

const move = (id, status) => api('POST', `/api/orders/${id}/status`, { status });

export function kitchen(main, _, config) {
  const kitchens = config.demo_accounts ? Object.entries(DEMO_KITCHENS) : [];
  main.innerHTML = `<div class="page-head"><div><h1>Orders</h1><p class="soft">New orders appear by themselves. Mark one ready and the nearest rider is called.</p></div>
      ${kitchens.length ? `<div class="chips" role="group" aria-label="Which kitchen">${kitchens.map(([name, email]) => `<button data-kitchen="${email}" aria-pressed="false">${esc(name)}</button>`).join('')}</div>` : ''}</div>
    <div class="rail">${[['new', 'New'], ['cook', 'Cooking'], ['wait', 'Ready for pickup']].map(([k, t]) => `<section><header><h2>${t}</h2><span class="mono" id="n-${k}">0</span></header><div id="${k}"></div></section>`).join('')}</div>`;
  let seen = '';
  const mark = email => main.querySelectorAll('[data-kitchen]').forEach(b => b.setAttribute('aria-pressed', b.dataset.kitchen === email));
  mark(sessionStorage.getItem('kitchen') ?? DEMO_KITCHENS['Pyaaz & Co.']);
  main.querySelectorAll('[data-kitchen]').forEach(b => b.onclick = () => busy(b, async () => {
    await login(b.dataset.kitchen, DEMO_PASSWORD);
    sessionStorage.setItem('kitchen', b.dataset.kitchen);
    mark(b.dataset.kitchen);
    await load();
  }));
  const load = async () => {
    const { orders } = await api('GET', '/api/orders');
    const live = orders.filter(o => !FINAL.includes(o.status) && o.status !== 'PICKED_UP').reverse();
    const now = JSON.stringify(live.map(o => [o.id, o.status, o.payment_status, o.rider_id]));
    if (now === seen || !$('#new')) return;
    seen = now;
    const ticket = o => `<article class="receipt"><h3>${short(o.id)} <span class="soft small">${clock(o.created_at)}</span></h3>
      <ul>${o.items.map(i => `<li><span>${i.qty} ×</span><span>${esc(i.name)}</span></li>`).join('')}</ul><div class="sum"><span>${o.payment_status === 'PAID' ? 'Paid' : 'Not paid yet'}</span><span>${money(o.total)}</span></div>
      ${o.status === 'READY' ? `<p>${o.rider_id ? 'Rider is on the way' : 'Asking nearby riders…'}</p>` : `<div class="row">
        ${o.status === 'PLACED' ? `<button data-id="${o.id}" data-to="ACCEPTED" ${o.payment_status === 'PAID' ? '' : 'disabled'}>Accept</button>` : `<button class="go" data-id="${o.id}" data-to="READY">Food is ready</button>`}
        <button class="text" data-id="${o.id}" data-to="CANCELLED">${o.status === 'PLACED' ? 'Decline' : 'Cancel'}</button></div>`}</article>`;
    for (const [k, status, empty] of [['new', 'PLACED', 'No new orders.'], ['cook', 'ACCEPTED', 'Nothing on the stove.'], ['wait', 'READY', 'Nothing waiting.']]) {
      const list = live.filter(o => o.status === status);
      $('#n-' + k).textContent = list.length;
      $('#' + k).innerHTML = list.map(ticket).join('') || `<p class="empty">${empty}</p>`;
    }
    main.querySelectorAll('[data-to]').forEach(b => b.onclick = () => busy(b, async () => { await move(b.dataset.id, b.dataset.to); await load(); }));
  };
  return every(2500, load);
}

const metres = (a, b) => Math.hypot((a.lat - b.lat) * 111_320, (a.lng - b.lng) * 111_320 * Math.cos(a.lat * Math.PI / 180));

/** Riders on duty in this tab: position, login and the online switch of each one. Logging out ends every shift. */
const shifts = () => JSON.parse(sessionStorage.getItem('shifts') ?? '{}');
const saveShift = (id, change) => { const all = shifts(); all[id] = { ...all[id], ...change }; sessionStorage.setItem('shifts', JSON.stringify(all)); };

// Every online rider sends a position every 5 seconds, also while you look at the other rider or another page.
// The clock runs in a worker, because browsers slow down the timers of a tab in the background.
// A tab nobody has looked at for 2 hours stops, so a forgotten one does not keep the free server awake.
let seenAt = Date.now();
new Worker(URL.createObjectURL(new Blob(['setInterval(() => postMessage(0), 5000)']))).onmessage = () => {
  if (!document.hidden) seenAt = Date.now();
  if (Date.now() - seenAt > 2 * 3600_000) return;
  for (const [id, s] of Object.entries(shifts())) if (s.online) api('POST', `/api/riders/${id}/location`, s.pos, { token: s.token }).catch(e => console.warn(e.message));
};

export function rider(main, _, config) {
  const riders = config.demo_accounts ? Object.entries(DEMO_RIDERS) : [];
  const me = session.get(), base = `/api/riders/${me.id}`;
  saveShift(me.id, { token: me.token, email: me.email });
  let pos = shifts()[me.id].pos ?? (me.email === 'rider2@tomato.demo' ? { lat: 26.9300, lng: 75.8080 } : { lat: 26.9095, lng: 75.7955 });
  let online = shifts()[me.id].online ?? false, alive = true, riding = false, drawn = '', ahead = [], pins = 0;
  main.innerHTML = `<div class="page-head"><div><h1>Your shift</h1><p class="soft">Go online to receive offers. You have 30 seconds to take each one, and can carry two orders.</p></div>
      <div class="row">${riders.length ? `<div class="chips" role="group" aria-label="Which rider">${riders.map(([name, email]) => `<button data-rider="${email}" aria-pressed="${email === me.email}">${name}<i></i></button>`).join('')}</div>` : ''}<label class="switch"><input type="checkbox" role="switch" ${online ? 'checked' : ''}><span id="state"></span></label></div></div>
    <div class="ride"><div class="map" aria-label="Map with your position"></div><div class="side-col" id="work"></div></div>`;
  main.querySelectorAll('[data-rider]').forEach(b => b.onclick = () => busy(b, async () => {
    if (b.dataset.rider === me.email) return;
    if (riding) throw new Error('Finish this ride first.');
    await login(b.dataset.rider, DEMO_PASSWORD);
    dispatchEvent(new Event('hashchange'));        // draw the page again for this rider
  }));
  const map = new LiveMap($('.map', main), [pos.lat, pos.lng], 14);
  const ping = async () => {
    saveShift(me.id, { pos });
    map.pin('rider', 'rider', pos, 'You');
    if (ahead.length) map.route([pos, ...ahead]);
    if (online) await api('POST', base + '/location', pos);
  };
  const setState = () => { $('#state').textContent = online ? 'Online' : 'Offline'; };
  $('.switch input').onchange = e => {
    online = e.target.checked;
    saveShift(me.id, { online });
    setState();
    chips();
    ping().catch(x => toast(x.message));
    refresh().catch(() => {});
  };
  setState();
  /** Shows on each rider's button whether they are online, and whether an offer is waiting for them. */
  const chips = async () => {
    const all = Object.entries(shifts());
    for (const b of main.querySelectorAll('[data-rider]')) {
      const [id, s] = all.find(([, x]) => x.email === b.dataset.rider) ?? [];
      const waiting = s?.online && id !== me.id ? (await api('GET', `/api/riders/${id}/offers`, undefined, { token: s.token })).offers.length : 0;
      if (!alive) return;
      b.classList.toggle('on-duty', !!s?.online);
      $('i', b).textContent = waiting ? ` ${waiting} new ${waiting === 1 ? 'offer' : 'offers'}` : s?.online ? ' online' : '';
    }
  };

  /** The stops still to make, nearest first: all kitchens, then all customers. Orders with the same address share a stop. */
  const plan = jobs => {
    const stops = [];
    let at = pos;
    const visit = (orders, place, to) => {
      const left = [];
      for (const o of orders) {
        const p = o[place], same = left.find(s => s.at.lat === p.lat && s.at.lng === p.lng);
        if (same) same.orders.push(o); else left.push({ at: p, to, orders: [o] });
      }
      while (left.length) {
        left.sort((a, b) => metres(at, a.at) - metres(at, b.at));
        stops.push(left.shift());
        at = stops.at(-1).at;
      }
    };
    visit(jobs.filter(o => o.status === 'READY'), 'restaurant_location', 'PICKED_UP');
    visit(jobs, 'drop', 'DELIVERED');
    return stops;
  };
  const rideTo = async to => {
    if (riding) throw new Error('Finish this ride first.');
    if (!online) throw new Error('Go online first, so the customer can see you move.');
    riding = true;                                   // until the order is updated too, see the button below
    for (const p of path(pos, to, 12)) { if (!alive) return; pos = p; await ping(); await sleep(1000); }
  };

  const refresh = async () => {
    if (riding) return;
    const [{ offers }, { orders }] = await Promise.all([online ? api('GET', base + '/offers') : { offers: [] }, api('GET', '/api/orders')]);
    if (!alive || riding) return;
    const jobs = orders.filter(o => !FINAL.includes(o.status)).reverse();
    for (const o of offers) { const bar = $(`[data-bar="${o.offer_id}"]`); if (bar) countdown(bar, o); }
    const now = JSON.stringify([online, offers.map(o => o.offer_id), jobs.map(o => [o.id, o.status])]);
    if (now === drawn) return;
    drawn = now;
    const details = await Promise.all(offers.map(o => api('GET', '/api/orders/' + o.order_id).catch(() => null)));
    if (!alive || riding) return;
    const stops = plan(jobs.length ? jobs : details.filter(Boolean).slice(0, 1));
    for (let i = 0; i < Math.max(pins, stops.length); i++) {
      const s = stops[i];
      map.pin('stop' + i);                             // a stop can change from kitchen to customer, so draw it new
      if (s) map.pin('stop' + i, s.to === 'PICKED_UP' ? 'shop-pin' : 'home', s.at, s.to === 'PICKED_UP' ? s.orders[0].restaurant_name : 'Customer');
    }
    pins = stops.length;
    ahead = stops.map(s => s.at);
    map.route(stops.length ? [pos, ...ahead] : []);
    if (stops.length) map.fit([pos, ...ahead]);
    // What can be done now: collect food that is ready, or deliver food that is on the bike.
    const next = jobs.length ? stops.map(s => ({ ...s, orders: s.orders.filter(o => o.status === (s.to === 'PICKED_UP' ? 'READY' : 'PICKED_UP')) })).filter(s => s.orders.length) : [];
    $('#work').innerHTML = offers.map((o, i) => `<article class="offer"><h3>New offer: ${esc(details[i]?.restaurant_name ?? short(o.order_id))}</h3>
        <p>${Math.round(o.distance_m)} m to the kitchen</p><div class="bar"><i data-bar="${o.offer_id}"></i></div><span class="mono small" data-left="${o.offer_id}"></span>
        <div class="row"><button class="go" data-act="accept" data-offer="${o.offer_id}">Take it</button><button class="text" data-act="reject" data-offer="${o.offer_id}">Not this one</button></div></article>`).join('')
      + next.map((s, i) => `<article class="job">${next.length > 1 ? `<span class="small soft">${i ? 'After that' : 'Go here first'}</span>` : ''}<h3>${s.to === 'PICKED_UP' ? 'Pick up at ' + esc(s.orders[0].restaurant_name) : 'Deliver to the customer'}</h3>
        ${s.orders.map(o => `<p class="soft"><span class="mono small">${short(o.id)}</span> ${esc(o.restaurant_name)}: ${o.items.map(i => `${i.qty} × ${esc(i.name)}`).join(', ')}</p>`).join('')}
        <button class="${s.to === 'PICKED_UP' ? '' : 'go'}" data-ride="${i}">${s.to === 'PICKED_UP' ? 'Ride to the kitchen and pick up' : 'Ride to the customer and deliver'}${s.orders.length > 1 ? ` ${s.orders.length} orders` : ''}</button></article>`).join('')
      || `<p class="empty">${online ? 'You are online. Offers will appear here.' : 'You are offline. Use the switch above to start.'}</p>`;
    offers.forEach(o => countdown($(`[data-bar="${o.offer_id}"]`), o));
    main.querySelectorAll('[data-offer]').forEach(b => b.onclick = () => busy(b, async () => { try { await api('POST', `${base}/offers/${b.dataset.offer}/${b.dataset.act}`); if (b.dataset.act === 'reject') toast('Passed to the next rider. If nobody else can take it, it comes back to you in about a minute.'); } finally { await refresh(); } }));
    const rides = [...main.querySelectorAll('[data-ride]')];
    rides.forEach(b => b.onclick = () => busy(b, async () => {
      const s = next[b.dataset.ride];
      rides.forEach(x => { x.disabled = true; });      // one bike, one ride at a time
      b.textContent = 'Riding…';
      ahead = [s.at, ...stops.filter(x => x.at !== s.at).map(x => x.at)];
      await rideTo(s.at);
      if (!alive) return;
      for (const o of s.orders) await move(o.id, s.to);
      toast(s.to === 'PICKED_UP' ? 'Picked up' : 'Delivered. Nice work.');
    }).finally(() => { riding = false; drawn = ''; if (alive) refresh().catch(() => {}); }));
  };
  const countdown = (bar, o) => {
    const left = Math.max(0, (new Date(o.expires_at) - Date.now()) / 1000);
    bar.style.width = Math.min(100, left / 30 * 100) + '%';
    $(`[data-left="${o.offer_id}"]`).textContent = `${Math.ceil(left)} s left`;
  };
  ping().catch(x => toast(x.message));
  const stops = [every(3000, chips), every(1000, refresh, 10)];
  return () => { alive = false; stops.forEach(s => s()); map.destroy(); };
}

const REASON = { PAYMENT_PENDING: 'Payment pending', RESTAURANT_SLOW_TO_ACCEPT: 'Slow to accept', KITCHEN_SLOW: 'Kitchen slow', NO_RIDER_AVAILABLE: 'No rider nearby', RIDERS_NOT_RESPONDING: 'Riders not answering',
  RIDER_OFFLINE: 'Rider went offline', RIDER_SLOW_TO_PICK_UP: 'Slow pickup', SLOW_ON_THE_ROAD: 'Slow on the road', SMALL_DELAYS: 'Many small delays' };

export function ops(main) {
  main.innerHTML = '<div class="page-head"><div><h1>Jaipur right now</h1><p class="soft">Refreshes every 5 seconds.</p></div></div><div id="body"><p class="empty">Counting…</p></div>';
  return every(5000, async () => {
    const [s, d] = await Promise.all([api('GET', '/api/ops/surge'), api('GET', '/api/ops/delays')]);
    if (!$('#body')) return;
    const reasons = Object.entries(d.by_reason).sort((a, b) => b[1] - a[1]), max = reasons[0]?.[1] ?? 1;
    const level = { NORMAL: 'Calm', BUSY: 'Busy', SURGE: 'Surge' }[s.level];
    $('#body').innerHTML = `<div class="figures">${[[level, 'demand'], [s.online_riders, 'riders online'], [s.free_slots, 'free delivery slots'], [s.waiting_orders, 'orders without a rider'], [d.late, 'orders running late']].map(([n, t]) => `<div><b>${n}</b><span class="soft">${t}</span></div>`).join('')}</div>
      <h2>Why orders slow down</h2>${reasons.length ? `<div class="bars">${reasons.map(([r, n]) => `<div><span>${REASON[r] ?? esc(r)}</span><i style="width:${n / max * 100}%"></i><span class="mono">${n}</span></div>`).join('')}</div>
      <h2>Orders to look at</h2><div class="scroll"><table><thead><tr><th>Order</th><th>Restaurant</th><th>Status</th><th>Late by</th><th>What happened</th></tr></thead><tbody>
      ${d.orders.slice(0, 30).map(o => `<tr><td class="mono">${short(o.order_id)}</td><td>${esc(o.restaurant)}</td><td><span class="tag ${o.status}">${LABEL[o.status]}</span></td><td>${o.delay.late ? `<span class="tag late">${minutes(o.delay.late_by_seconds)} min</span>` : 'On time'}</td><td>${esc(o.delay.findings.map(f => f.explanation).join('; '))}</td></tr>`).join('')}</tbody></table></div>` : '<p class="empty">Nothing is running slow.</p>'}`;
  });
}
