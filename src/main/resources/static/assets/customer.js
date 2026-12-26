import { $, api, busy, clock, esc, every, FINAL, LABEL, LiveMap, minutes, money, session, short, toast, track } from './core.js';
import { dish } from './food.js';

const unpaid = o => o.status === 'PLACED' && o.payment_status === 'PENDING';

/** Orders that still need something, the unpaid ones first. Draws again only if something changed. */
function openOrders(box, orders, title, refresh) {
  const open = orders.filter(o => !FINAL.includes(o.status)).sort((a, b) => unpaid(b) - unpaid(a));
  const html = open.length ? `<h2>${title}</h2><div class="open">${open.slice(0, 6).map(o => `<article class="job${unpaid(o) ? ' due' : ''}"><div><b>${esc(o.restaurant_name)} <span class="mono small soft">${short(o.id)}</span></b>
      <p class="soft small">${o.items.map(i => `${i.qty} × ${esc(i.name)}`).join(', ')}</p><p class="small">${unpaid(o) ? 'Not paid yet' : esc(headline(o, o))}</p></div>
      <div class="row">${unpaid(o) ? `<button data-pay="${o.id}">Pay ${money(o.total)}</button><button class="text" data-drop="${o.id}">Cancel</button>` : `<a class="btn go" href="#/order/${o.id}">Track</a>`}</div></article>`).join('')}</div>` : '';
  if (box.dataset.html === html) return;
  box.dataset.html = html;
  box.innerHTML = html;
  box.querySelectorAll('[data-pay]').forEach(b => b.onclick = () => busy(b, async () => {
    await api('POST', '/api/payments/mock/pay', { order_id: b.dataset.pay });
    toast('Paid. The kitchen has your order.');
    location.hash = '#/order/' + b.dataset.pay;
  }));
  box.querySelectorAll('[data-drop]').forEach(b => b.onclick = () => busy(b, async () => {
    await api('POST', `/api/orders/${b.dataset.drop}/status`, { status: 'CANCELLED', reason: 'Cancelled by customer' });
    toast('Order cancelled.');
    await refresh();
  }));
}

export function shop(main) {
  main.innerHTML = '<p class="empty">Loading menus…</p>';
  sessionStorage.removeItem('watching');
  let cart = { restaurant: null, items: {} }, key = crypto.randomUUID(), alive = true, stop = () => {};

  Promise.all([api('GET', '/api/restaurants'), api('GET', '/api/orders')]).then(([{ restaurants }, { orders }]) => {
    if (!alive) return;
    main.innerHTML = `
      <div class="page-head"><div><h1>What are you eating today?</h1><p class="soft">Kitchens delivering in Jaipur right now</p></div></div>
      <section id="open"></section>
      <div class="finder"><input id="find" type="search" aria-label="Search dishes" placeholder="Search for a dish, like dosa or pizza">
        <div class="chips" role="group" aria-label="Kitchen"><button data-kitchen="" aria-pressed="true">All kitchens</button>${restaurants.map(r => `<button data-kitchen="${r.id}" aria-pressed="false">${esc(r.name)}</button>`).join('')}</div></div>
      <div class="shop"><div><p class="empty" id="none" hidden>No dish matches that. Try another word.</p>${restaurants.length ? restaurants.map(r => `
        <section class="rest" data-rest="${r.id}"><header><h2>${esc(r.name)}</h2><span class="soft">${esc(r.cuisine)}</span></header>
          <div class="dishes">${r.menu.map(d => `<div class="dish" data-text="${esc(`${d.name} ${d.description} ${r.name} ${r.cuisine}`.toLowerCase())}">${dish(d.name)}<div><b>${esc(d.name)}</b><p class="soft small">${esc(d.description)}</p><span class="price">${money(d.price)}</span></div><span class="pick" data-r="${r.id}" data-d="${esc(d.name)}"></span></div>`).join('')}</div></section>`).join('')
        : '<p class="empty">No kitchen is open right now. Please look again later.</p>'}
        ${orders.length ? `<h2>Your last orders</h2><div class="scroll"><table><thead><tr><th>Order</th><th>From</th><th>Total</th><th>Status</th></tr></thead><tbody>
          ${orders.slice(0, 8).map(o => `<tr><td><a class="mono" href="#/order/${o.id}">${short(o.id)}</a></td><td>${esc(o.restaurant_name)}</td><td class="mono">${money(o.total)}</td><td><span class="tag ${o.status}">${unpaid(o) ? 'Not paid' : LABEL[o.status]}</span></td></tr>`).join('')}</tbody></table></div>` : ''}
      </div><aside class="receipt cart" id="basket" aria-label="Your basket"></aside></div><button class="basket-bar" hidden></button>`;

    const draw = () => {
      const r = restaurants.find(x => x.id === cart.restaurant), lines = Object.entries(cart.items);
      const total = lines.reduce((s, [name, n]) => s + n * r.menu.find(d => d.name === name).price, 0);
      $('.cart').innerHTML = `<h3>Your basket</h3>${r ? `<p class="soft small">From ${esc(r.name)}</p>` : ''}${lines.length ? `<ul>${lines.map(([name, n]) => `<li><span>${n} × ${esc(name)}</span><span>${money(n * r.menu.find(d => d.name === name).price)}</span></li>`).join('')}</ul>
        <div class="sum"><span>Total</span><span>${money(total)}</span></div><button id="place">Place order</button>` : '<p class="soft">Your basket is empty. Add something tasty.</p>'}`;
      main.querySelectorAll('.pick').forEach(p => {
        const n = p.dataset.r === cart.restaurant ? cart.items[p.dataset.d] ?? 0 : 0, name = esc(p.dataset.d);
        if (p.dataset.n === String(n)) return;       // do not replace a button under someone's finger
        p.dataset.n = n;
        p.innerHTML = n ? `<button data-by="-1" aria-label="One less ${name}">−</button><b>${n}</b><button data-by="1" aria-label="One more ${name}">+</button>` : `<button data-by="1" aria-label="Add ${name}">Add</button>`;
      });
      const count = lines.reduce((s, [, n]) => s + n, 0), bar = $('.basket-bar');
      bar.hidden = !count;
      bar.textContent = `${count} ${count === 1 ? 'item' : 'items'}, ${money(total)}. View basket`;
      const place = $('#place');
      if (place) place.onclick = () => busy(place, async () => {
        const o = await api('POST', '/api/orders', { restaurant_id: cart.restaurant, items: Object.entries(cart.items).map(([name, qty]) => ({ name, qty })) }, { headers: { 'Idempotency-Key': key } });
        location.hash = '#/order/' + o.id;
      });
    };
    // A changed cart is a new order. An unchanged one keeps its key, so clicking twice cannot order twice.
    const changed = () => { key = crypto.randomUUID(); draw(); };
    $('.basket-bar').onclick = () => $('#basket').scrollIntoView({ behavior: 'smooth', block: 'center' });
    main.querySelectorAll('.pick').forEach(p => p.onclick = e => {
      const by = Number(e.target.dataset.by), { r, d } = p.dataset;
      if (!by) return;
      if (cart.restaurant !== r) {
        if (Object.keys(cart.items).length) toast('One kitchen per order, so your basket was started again.');
        cart = { restaurant: r, items: {} };
      }
      cart.items[d] = (cart.items[d] ?? 0) + by;
      if (cart.items[d] < 1) delete cart.items[d];
      changed();
    });
    let kitchen = '';
    const filter = () => {
      const words = $('#find').value.toLowerCase().split(/\s+/).filter(Boolean);
      let shown = 0;
      main.querySelectorAll('.rest').forEach(s => {
        let here = 0;
        s.querySelectorAll('.dish').forEach(d => { d.hidden = !words.every(w => d.dataset.text.includes(w)); here += !d.hidden; });
        s.hidden = !here || (kitchen && s.dataset.rest !== kitchen);
        if (!s.hidden) shown += here;
      });
      $('#none').hidden = shown > 0 || !restaurants.length;
    };
    $('#find').oninput = filter;
    main.querySelectorAll('[data-kitchen]').forEach(b => b.onclick = () => {
      kitchen = b.dataset.kitchen;
      main.querySelectorAll('[data-kitchen]').forEach(x => x.setAttribute('aria-pressed', x === b));
      filter();
    });
    draw();
    const refresh = async () => {
      const { orders } = await api('GET', '/api/orders');
      if (alive) openOrders($('#open'), orders, 'Your open orders', refresh);
    };
    openOrders($('#open'), orders, 'Your open orders', refresh);
    stop = every(8000, refresh);
  }).catch(e => { if (alive) main.innerHTML = `<p class="empty">${esc(e.message)}</p>`; });
  return () => { alive = false; stop(); };
}

const STEPS = ['PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED'];
const headline = (o, u) => ({
  PLACED: o.payment_status === 'PAID' ? 'Waiting for the kitchen to accept' : 'Pay to send it to the kitchen',
  ACCEPTED: `${o.restaurant_name} is cooking`,
  READY: u.rider_id ? 'Your rider is heading to the kitchen' : 'Finding the nearest rider',
  PICKED_UP: 'Your food is on the bike', DELIVERED: 'Delivered. Enjoy!',
  CANCELLED: o.payment_status === 'REFUND_PENDING' ? 'Cancelled, refund on its way' : 'This order was cancelled',
})[u.status];

export function tracking(main, id) {
  let alive = true, map, stop = () => {}, order;
  const token = session.get().token;
  main.innerHTML = '<p class="empty">Opening your order…</p>';

  api('GET', '/api/orders/' + id).then(o => {
    if (!alive) return;
    order = o;
    sessionStorage.setItem('watching', id);
    main.innerHTML = `
      <div class="page-head"><div><h1 id="headline" aria-live="polite"></h1><p class="soft">Order <span class="mono">${short(o.id)}</span> from ${esc(o.restaurant_name)}</p></div><div class="row" id="actions"></div></div>
      <section id="open"></section>
      <ol class="steps">${STEPS.map(s => `<li data-s="${s}">${LABEL[s]}</li>`).join('')}</ol>
      <div class="track"><div class="map" aria-label="Map with your rider"></div>
        <div class="side-col"><div class="big-eta"><span id="eta-label"></span><b id="eta"></b><span id="eta-at"></span></div>
          <div class="receipt"><h3>${esc(o.restaurant_name)}</h3><ul>${o.items.map(i => `<li><span>${i.qty} ×</span><span>${esc(i.name)}, ${money(i.qty * i.price)}</span></li>`).join('')}</ul><div class="sum"><span>Total</span><span>${money(o.total)}</span></div></div>
          <section class="chat" aria-label="Help"><h3>Help with this order</h3><div class="log" aria-live="polite"></div>
            <div class="chips"><button data-q="Where is my order?">Where is it?</button><button data-q="Why is my order late?">Why is it late?</button><button data-q="What did I order, and can I still cancel it?">Order details</button></div>
            <form><input name="q" aria-label="Your question" placeholder="Ask anything" maxlength="1000" required><button>Ask</button></form></section></div></div>`;
    map = new LiveMap($('.map', main));
    map.pin('shop', 'shop-pin', o.restaurant_location, o.restaurant_name);
    map.pin('home', 'home', o.drop, 'You');
    map.route([o.restaurant_location, o.drop]);
    map.fit([o.restaurant_location, o.drop, o.rider_location]);
    show({ ...o, late: false });
    // An order you forgot to pay must not get lost behind this one.
    const others = async () => {
      const { orders } = await api('GET', '/api/orders');
      if (alive) openOrders($('#open'), orders.filter(x => x.id !== id && unpaid(x)), 'Also waiting for your payment', others);
    };
    others().catch(() => {});
    if (!FINAL.includes(o.status)) stop = track(id, token, async u => {
      if (u.type !== 'location' && u.type !== 'eta') order = await api('GET', '/api/orders/' + id).catch(() => order);
      if (alive) show(u);
    });
    const ask = async q => {
      const log = $('.chat .log');
      log.insertAdjacentHTML('beforeend', `<p class="me">${esc(q)}</p>`);
      log.scrollTop = log.scrollHeight;
      const a = await api('POST', '/api/support/ask', { question: q, order_id: id });
      log.insertAdjacentHTML('beforeend', `<p>${esc(a.answer)}<small>${a.answered_by === 'template' ? 'Automatic reply' : 'AI assistant'}</small></p>`);
      log.scrollTop = log.scrollHeight;
    };
    main.querySelectorAll('[data-q]').forEach(b => b.onclick = () => busy(b, () => ask(b.dataset.q)));
    $('.chat form').onsubmit = e => {
      e.preventDefault();
      const input = e.target.q, q = input.value.trim();
      if (q) busy($('button', e.target), async () => { await ask(q); input.value = ''; });
    };
  }).catch(e => { if (alive) main.innerHTML = `<p class="empty">${esc(e.message)} <a href="#/order">Back to the menus</a></p>`; });

  function show(u) {
    const at = STEPS.indexOf(u.status), done = u.status === 'DELIVERED', off = u.status === 'CANCELLED';
    $('#headline').textContent = headline(order, u);
    main.querySelectorAll('.steps li').forEach((li, i) => { li.className = off ? '' : i < at || done ? 'done' : i === at ? 'now' : ''; });
    map.pin('rider', 'rider', FINAL.includes(u.status) ? null : u.rider_location, 'Your rider');
    $('.big-eta').className = 'big-eta' + (done ? ' done' : off ? ' off' : '');
    $('#eta-label').textContent = done ? 'Arrived at' : off ? 'Order closed' : 'Arrives in about';
    $('#eta').textContent = done ? clock(order.delivered_at ?? Date.now()) : off ? 'No delivery' : `${minutes(u.eta_seconds)} min`;
    $('#eta-at').textContent = done || off ? '' : `Around ${clock(u.eta_at)}${u.late ? ', later than promised' : ''}`;
    const actions = [];
    if (u.status === 'PLACED' && order.payment_status === 'PENDING') actions.push(`<span class="soft small">Test payment, no money is taken</span><button id="pay">Pay ${money(order.total)}</button>`);
    if (['PLACED', 'ACCEPTED'].includes(u.status)) actions.push('<button class="quiet" id="cancel">Cancel order</button>');
    if (FINAL.includes(u.status)) actions.push('<a class="btn" href="#/order">Order again</a>');
    const html = actions.join('');
    if ($('#actions').dataset.html === html) return;      // do not replace a button under someone's finger
    $('#actions').dataset.html = html;
    $('#actions').innerHTML = html;
    if ($('#pay')) $('#pay').onclick = e => busy(e.currentTarget, () => api('POST', '/api/payments/mock/pay', { order_id: id }));
    if ($('#cancel')) $('#cancel').onclick = e => busy(e.currentTarget, () => api('POST', `/api/orders/${id}/status`, { status: 'CANCELLED', reason: 'Cancelled by customer' }));
  }
  return () => { alive = false; stop(); map?.destroy(); };
}
