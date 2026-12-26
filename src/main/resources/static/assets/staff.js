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

export function rider(main, _, config) {
  const riders = config.demo_accounts ? Object.entries(DEMO_RIDERS) : [];
  const me = session.get(), base = `/api/riders/${me.id}`;
  let pos = JSON.parse(sessionStorage.getItem('pos') ?? 'null') ?? (me.email === 'rider2@tomato.demo' ? { lat: 26.9300, lng: 75.8080 } : { lat: 26.9095, lng: 75.7955 });
  let online = sessionStorage.getItem('online') === '1', alive = true, riding = false, drawn = '';
  main.innerHTML = `<div class="page-head"><div><h1>Your shift</h1><p class="soft">Go online to receive offers. You have 30 seconds to take each one, and can carry two orders.</p></div>
      <div class="row">${riders.length ? `<div class="chips" role="group" aria-label="Which rider">${riders.map(([name, email]) => `<button data-rider="${email}" aria-pressed="${email === me.email}">${name}</button>`).join('')}</div>` : ''}<label class="switch"><input type="checkbox" role="switch" ${online ? 'checked' : ''}><span id="state"></span></label></div></div>
    <div class="ride"><div class="map" aria-label="Map with your position"></div><div class="side-col" id="work"></div></div>`;
  main.querySelectorAll('[data-rider]').forEach(b => b.onclick = () => busy(b, async () => {
    if (b.dataset.rider === me.email) return;
    await login(b.dataset.rider, DEMO_PASSWORD);
    sessionStorage.removeItem('pos');              // each rider starts from their own corner
    sessionStorage.removeItem('online');
    dispatchEvent(new Event('hashchange'));        // draw the page again for this rider
  }));
  const map = new LiveMap($('.map', main), [pos.lat, pos.lng], 14);
  const ping = async () => {
    sessionStorage.setItem('pos', JSON.stringify(pos));
    map.pin('rider', 'rider', pos, 'You');
    if (online) await api('POST', base + '/location', pos);
  };
  const setState = () => { $('#state').textContent = online ? 'Online' : 'Offline'; };
  $('.switch input').onchange = e => {
    online = e.target.checked;
    sessionStorage.setItem('online', online ? '1' : '0');
    setState();
    ping().catch(x => toast(x.message));
    refresh().catch(() => {});
  };
  setState();

  const rideTo = async to => {
    if (!online) throw new Error('Go online first, so the customer can see you move.');
    riding = true;
    try {
      for (const p of path(pos, to, 12)) { if (!alive) return; pos = p; await ping(); await sleep(1000); }
    } finally { riding = false; }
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
    if (!alive) return;
    const first = jobs[0] ?? details.find(Boolean);
    map.pin('shop', 'shop-pin', first?.restaurant_location, 'Restaurant');
    map.pin('home', 'home', first?.drop, 'Customer');
    if (first) { map.route([pos, ...(first.status === 'PICKED_UP' ? [] : [first.restaurant_location]), first.drop]); map.fit([pos, first.restaurant_location, first.drop]); }
    else map.route([]);
    $('#work').innerHTML = offers.map((o, i) => `<article class="offer"><h3>New offer: ${esc(details[i]?.restaurant_name ?? short(o.order_id))}</h3>
        <p>${Math.round(o.distance_m)} m to the kitchen</p><div class="bar"><i data-bar="${o.offer_id}"></i></div><span class="mono small" data-left="${o.offer_id}"></span>
        <div class="row"><button class="go" data-act="accept" data-offer="${o.offer_id}">Take it</button><button class="text" data-act="reject" data-offer="${o.offer_id}">Not this one</button></div></article>`).join('')
      + jobs.map(o => `<article class="job"><h3>${esc(o.restaurant_name)} <span class="mono small soft">${short(o.id)}</span></h3><p class="soft">${o.items.map(i => `${i.qty} × ${esc(i.name)}`).join(', ')}</p>
        ${o.status === 'READY' ? `<button data-ride="${o.id}" data-to="PICKED_UP">Ride to the kitchen and pick up</button>` : `<button class="go" data-ride="${o.id}" data-to="DELIVERED">Ride to the customer and deliver</button>`}</article>`).join('')
      || `<p class="empty">${online ? 'You are online. Offers will appear here.' : 'You are offline. Use the switch above to start.'}</p>`;
    offers.forEach(o => countdown($(`[data-bar="${o.offer_id}"]`), o));
    main.querySelectorAll('[data-offer]').forEach(b => b.onclick = () => busy(b, async () => { try { await api('POST', `${base}/offers/${b.dataset.offer}/${b.dataset.act}`); if (b.dataset.act === 'reject') toast('Passed to the next rider. If nobody else can take it, it comes back to you in about a minute.'); } finally { await refresh(); } }));
    main.querySelectorAll('[data-ride]').forEach(b => b.onclick = () => busy(b, async () => {
      const o = jobs.find(x => x.id === b.dataset.ride);
      b.textContent = 'Riding…';
      await rideTo(b.dataset.to === 'PICKED_UP' ? o.restaurant_location : o.drop);
      if (!alive) return;
      await move(o.id, b.dataset.to);
      toast(b.dataset.to === 'PICKED_UP' ? 'Picked up' : 'Delivered. Nice work.');
      await refresh();
    }).finally(() => { drawn = ''; }));
  };
  const countdown = (bar, o) => {
    const left = Math.max(0, (new Date(o.expires_at) - Date.now()) / 1000);
    bar.style.width = Math.min(100, left / 30 * 100) + '%';
    $(`[data-left="${o.offer_id}"]`).textContent = `${Math.ceil(left)} s left`;
  };
  const stops = [every(5000, async () => { if (!riding) await ping(); }, 10), every(1000, refresh, 10)];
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
