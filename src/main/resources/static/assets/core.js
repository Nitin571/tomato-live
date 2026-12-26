// Shared by every screen: API calls, login, formatting, the map and the live stream.

export const $ = (sel, root = document) => root.querySelector(sel);
export const sleep = ms => new Promise(r => setTimeout(r, ms));
/** All text from the server goes through this before it becomes HTML. */
export const esc = v => String(v ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
export const money = v => '₹' + Number(v).toLocaleString('en-IN', { maximumFractionDigits: 2 });
export const clock = v => new Date(v).toLocaleTimeString('en-IN', { hour: '2-digit', minute: '2-digit', hour12: false });
export const short = id => '#' + String(id).slice(0, 5).toUpperCase();
export const minutes = s => Math.max(1, Math.ceil(s / 60));
export const FINAL = ['DELIVERED', 'CANCELLED'];
export const LABEL = { PLACED: 'Placed', ACCEPTED: 'Cooking', READY: 'Ready', PICKED_UP: 'On the way', DELIVERED: 'Delivered', CANCELLED: 'Cancelled' };
export const DEMO = { CUSTOMER: 'customer@tomato.demo', RESTAURANT: 'restaurant@tomato.demo', RIDER: 'rider@tomato.demo', ADMIN: 'ops@tomato.demo' };
export const DEMO_KITCHENS = { 'Pyaaz & Co.': 'restaurant@tomato.demo', 'Slow Oven': 'pizza@tomato.demo', 'Dosa Darshini': 'dosa@tomato.demo' };
export const DEMO_RIDERS = { 'Arjun, close by': 'rider@tomato.demo', 'Kabir, 3 km away': 'rider2@tomato.demo' };
export const DEMO_PASSWORD = 'tomato-demo';
export const HOME = { CUSTOMER: '#/order', RESTAURANT: '#/kitchen', RIDER: '#/ride', ADMIN: '#/ops' };

let toastTimer;
export function toast(text) {
  const t = $('#toast');
  t.textContent = text;
  t.classList.add('on');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.remove('on'), 4500);
}

// sessionStorage belongs to one tab, so you can be the customer in one tab and the rider in another.
export const session = {
  get: () => JSON.parse(sessionStorage.getItem('session') ?? 'null'),
  set: s => { sessionStorage.setItem('session', JSON.stringify(s)); sessionStorage.setItem('session.' + s.role, JSON.stringify(s)); dispatchEvent(new Event('session')); },
  last: role => JSON.parse(sessionStorage.getItem('session.' + role) ?? 'null'),
  clear: () => { sessionStorage.clear(); dispatchEvent(new Event('session')); },
};

export async function api(method, path, body, { token = session.get()?.token, headers = {} } = {}) {
  let res;
  try {
    res = await fetch(path, { method, body: body === undefined ? undefined : JSON.stringify(body),
      headers: { ...(body !== undefined && { 'Content-Type': 'application/json' }), ...(token && { Authorization: 'Bearer ' + token }), ...headers } });
  } catch {
    throw new Error('Could not reach the server. Check your connection and try again.');
  }
  const json = await res.json().catch(() => null);
  if (res.ok) return json;
  if (res.status === 401 && token && token === session.get()?.token) {
    session.clear();
    location.hash = '#/login';
  }
  throw Object.assign(new Error(json?.error?.details?.[0] ?? json?.error?.message ?? `The server answered ${res.status}. Try again in a moment.`), { status: res.status });
}

export async function login(email, password) {
  const s = await api('POST', '/api/auth/login', { email, password }, { token: null });
  session.set({ ...s, email });
  return s;
}

/** A new customer account. The address is where their orders are delivered. */
export async function signUp(name, email, password, location) {
  session.set({ ...await api('POST', '/api/auth/register', { role: 'CUSTOMER', name, email, password, location }, { token: null }), email });
}

/** Runs a button's action once at a time and shows what went wrong, if anything. */
export async function busy(button, action) {
  button.disabled = true;
  try { await action(); } catch (e) { toast(e.message); } finally { button.disabled = false; }
}

/** Repeats an action until the screen is left. Returns the function that stops it.
 *  A tab in the background goes on for a while and then rests, so a forgotten tab does not use up the free server. */
export function every(ms, action, backgroundMinutes = 0) {
  let on = true, seenAt = Date.now();
  (async () => { while (on) { if (!document.hidden) seenAt = Date.now(); if (!document.hidden || Date.now() - seenAt < backgroundMinutes * 60_000) await action().catch(e => on && console.warn(e.message)); await sleep(ms); } })();
  return () => { on = false; };
}

/** Live order updates. EventSource reconnects by itself, and every event carries the full state. */
export function track(orderId, token, onUpdate) {
  const source = new EventSource(`/api/orders/${orderId}/track?token=${encodeURIComponent(token)}`);
  const handle = e => {
    const u = JSON.parse(e.data);
    if (FINAL.includes(u.status)) source.close();
    onUpdate(u);
  };
  for (const type of ['snapshot', 'status', 'location', 'eta']) source.addEventListener(type, handle);
  return () => source.close();
}

const ICON = {
  'shop-pin': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="M7 3v7a2 2 0 0 0 4 0V3M9 12v9M17 3c-2 1-3 4-3 7 0 2 1 3 3 3v8"/></svg>',
  home: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linejoin="round"><path d="M4 11l8-7 8 7v9h-5v-6H9v6H4z"/></svg>',
  rider: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><circle cx="6" cy="17" r="3"/><circle cx="18" cy="17" r="3"/><path d="M9 17h6c0-4-1-7-2-10h3M4 12h6l2 3"/></svg>',
};

export class LiveMap {
  constructor(el, center = [26.9, 75.8], zoom = 14) {
    this.map = L.map(el, { zoomControl: false, attributionControl: true, scrollWheelZoom: false }).setView(center, zoom);
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>' }).addTo(this.map);
    this.map.attributionControl.setPrefix('<a href="https://leafletjs.com">Leaflet</a>');
    this.pins = {};
  }
  pin(name, kind, p, title) {
    if (!p) { this.pins[name]?.remove(); delete this.pins[name]; return; }
    const at = [p.lat, p.lng];
    if (this.pins[name]) { this.pins[name].setLatLng(at); return; }
    const size = kind === 'rider' ? 48 : 40;
    this.pins[name] = L.marker(at, { title, alt: title, keyboard: false, zIndexOffset: kind === 'rider' ? 1000 : 0,
      icon: L.divIcon({ className: kind === 'rider' ? 'glide' : '', iconSize: [size, size], html: `<div class="pin ${kind}" style="width:${size}px;height:${size}px">${ICON[kind]}</div>` }) }).addTo(this.map);
  }
  route(points) {
    this.line?.remove();
    this.line = L.polyline(points.filter(Boolean).map(p => [p.lat, p.lng]), { color: '#d63a21', weight: 4, dashArray: '2 10', lineCap: 'round' }).addTo(this.map);
  }
  fit(points, options = { padding: [60, 60] }) {
    this.map.fitBounds(points.filter(Boolean).map(p => [p.lat, p.lng]), { maxZoom: 15, animate: false, ...options });
  }
  destroy() { this.map.remove(); }
}

/** Points on a straight line from a to b. */
export const path = (a, b, steps) => Array.from({ length: steps }, (_, i) => {
  const f = (i + 1) / steps;
  return { lat: a.lat + (b.lat - a.lat) * f, lng: a.lng + (b.lng - a.lng) * f };
});
