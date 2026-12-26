import { $, api, busy, DEMO_PASSWORD, HOME, login, session, sleep, toast } from './core.js';
import { landing } from './landing.js';
import { shop, tracking } from './customer.js';
import { kitchen, ops, rider } from './staff.js';

const ROUTES = [
  [/^#\/order$/, 'CUSTOMER', shop], [/^#\/order\/([\w-]+)$/, 'CUSTOMER', tracking],
  [/^#\/kitchen$/, 'RESTAURANT', kitchen], [/^#\/ride$/, 'RIDER', rider], [/^#\/ops$/, 'ADMIN', ops],
];
const NAME = { CUSTOMER: 'Order food', RESTAURANT: 'Orders', RIDER: 'My shift', ADMIN: 'Operations' };
let leave = () => {}, wanted = null, config = {};

function nav() {
  const s = session.get();
  $('#nav').innerHTML = `${s ? `<a href="${HOME[s.role]}">${NAME[s.role]}</a>` : ''}${s ? '<button class="text" id="out">Log out</button>' : '<a class="wide" href="#/order">Order food</a><a class="btn" href="#/login">Log in</a>'}`;
  if ($('#out')) $('#out').onclick = () => { session.clear(); location.hash = '#/'; nav(); };
}

function loginPage(main) {
  main.innerHTML = `<div class="login"><h1>Log in</h1>${config.demo_accounts ? `<p class="soft">Test logins: <span class="mono">customer</span>, <span class="mono">restaurant</span>, <span class="mono">rider</span> or <span class="mono">ops</span> @tomato.demo, password <span class="mono">${DEMO_PASSWORD}</span></p>` : ''}
    <form><label>Email<input name="email" type="email" autocomplete="username" required></label><label>Password<input name="password" type="password" autocomplete="current-password" required></label><button>Log in</button></form></div>`;
  $('form', main).onsubmit = e => {
    e.preventDefault();
    busy($('button', e.target), async () => {
      const s = await login(e.target.email.value.trim(), e.target.password.value);
      const next = wanted?.role === s.role ? wanted.hash : HOME[s.role];
      wanted = null;
      if (location.hash === next) show();          // same address: the browser would not redraw by itself
      else location.hash = next;
    });
  };
  return () => {};
}

async function show() {
  leave();
  leave = () => {};
  const main = $('#main'), hash = location.hash || '#/';
  main.className = '';
  scrollTo(0, 0);
  for (const [pattern, role, page] of ROUTES) {
    const m = hash.match(pattern);
    if (!m) continue;
    if (session.get()?.role !== role) {
      // On the demo server, opening a screen logs you in as its test user.
      const email = { CUSTOMER: 'customer', RESTAURANT: 'restaurant', RIDER: 'rider', ADMIN: 'ops' }[role] + '@tomato.demo';
      try {
        const s = session.get();
        if (!config.demo_accounts || (s && !s.email?.endsWith('@tomato.demo'))) throw new Error('Log in to see this page.');
        await login(email, DEMO_PASSWORD);
        sessionStorage.removeItem('kitchen');       // left over from an earlier login
      } catch (e) {
        toast(session.get() ? `Log in as ${role.toLowerCase()} to see this page.` : e.message);
        wanted = { role, hash };
        nav();
        leave = loginPage(main);
        return;
      }
      if (location.hash !== hash) return;
    }
    nav();
    leave = page(main, m[1], config);
    return;
  }
  nav();
  leave = hash === '#/login' ? loginPage(main) : landing(main, config);
}

// The free server sleeps when nobody visits and needs about 15 seconds to start. Say so, and try again if it is not ready.
const waking = setTimeout(() => { $('#main').innerHTML = '<p class="empty" role="status">Waking up the kitchen. The first visit can take about 15 seconds…</p>'; }, 1200);
for (let i = 1; i <= 10; i++) {
  try { config = await api('GET', '/api/config'); break; } catch (e) { if (i === 10) toast(e.message); else await sleep(2000); }
}
clearTimeout(waking);
addEventListener('hashchange', show);
show();
