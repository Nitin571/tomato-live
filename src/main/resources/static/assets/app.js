import { $, api, busy, DEMO, DEMO_PASSWORD, esc, HOME, login, session, signUp, sleep, toast } from './core.js';
import { landing } from './landing.js';
import { shop, tracking } from './customer.js';
import { kitchen, ops, rider } from './staff.js';

const ROUTES = [
  [/^#\/order$/, 'CUSTOMER', shop], [/^#\/order\/([\w-]+)$/, 'CUSTOMER', tracking],
  [/^#\/kitchen$/, 'RESTAURANT', kitchen], [/^#\/ride$/, 'RIDER', rider], [/^#\/ops$/, 'ADMIN', ops],
];
const NAME = { CUSTOMER: 'Order food', RESTAURANT: 'Orders', RIDER: 'My shift', ADMIN: 'Operations' };
const DEMO_NAME = { CUSTOMER: 'Customer', RESTAURANT: 'Restaurant', RIDER: 'Rider', ADMIN: 'Operations' };
// Where a new customer's food is delivered. A real app would ask for the full address.
const AREAS = { 'C-Scheme': [26.9080, 75.8010], 'Bani Park': [26.9290, 75.7940], 'Bapu Nagar': [26.8890, 75.8070], 'Raja Park': [26.8960, 75.8270], 'Malviya Nagar': [26.8540, 75.8130] };
let leave = () => {}, wanted = null, config = {};

function nav() {
  const s = session.get();
  const name = s?.name ?? '';
  $('#nav').innerHTML = `${name ? `<span class="who" title="${esc(name)}">${s.role === 'RESTAURANT' ? esc(name) : `Hi, ${esc(name.split(' ')[0])}`}</span>` : ''}${s ? `<a href="${HOME[s.role]}">${NAME[s.role]}</a>` : ''}${s && !isDemo(s) ? '<button class="text" id="out">Log out</button>' : `${s ? '' : '<a class="wide" href="#/order">Order food</a>'}<a class="btn" href="#/login"${s ? ' aria-label="Switch account">Switch <span class="wide">account</span>' : '>Log in'}</a>`}`;
  if ($('#out')) $('#out').onclick = () => { session.clear(); location.hash = '#/'; nav(); };
  roleBar();
}

/** The demo site is open to everyone: each role has a sample account, and this bar moves between them. */
function roleBar() {
  const now = ROUTES.find(([pattern]) => pattern.test(location.hash))?.[1];
  $('#roles').hidden = !config.demo_accounts || !now;
  // Coming back as the customer opens the order you were watching.
  const watching = now !== 'CUSTOMER' && sessionStorage.getItem('watching');
  $('#roles').innerHTML = '<span class="soft small">View as</span>' + Object.keys(DEMO).map(r => `<a href="${r === 'CUSTOMER' && watching ? `#/order/${watching}` : HOME[r]}" ${r === now ? 'aria-current="page"' : ''}>${DEMO_NAME[r]}</a>`).join('');
}
const isDemo = s => !!s?.email?.endsWith('@tomato.demo');
const optional = () => config.demo_accounts ? '<p class="soft">An account is optional here. <a href="#/order">Continue without one</a></p>' : '';

/** The sample accounts, as in the README. The button types the login for you. */
const samples = () => !config.demo_accounts ? '' : `<section class="samples"><h2>Sample logins</h2><p class="soft">The password is always <span class="mono">${DEMO_PASSWORD}</span></p>
    <ul>${Object.entries(DEMO).map(([role, email]) => `<li><span><b>${DEMO_NAME[role]}</b><span class="mono">${email}</span></span><button class="quiet" data-sample="${email}" aria-label="Log in as ${DEMO_NAME[role]}">Log in</button></li>`).join('')}</ul></section>`;

function loginPage(main) {
  main.innerHTML = `<div class="login"><h1>Log in</h1>
    <form><label>Email<input name="email" type="email" autocomplete="username" required></label><label>Password<input name="password" type="password" autocomplete="current-password" required></label><button>Log in</button></form>
    <p>New here? <a href="#/signup">Create an account</a></p>${samples()}${optional()}</div>`;
  main.querySelectorAll('[data-sample]').forEach(b => b.onclick = () => {
    const f = $('form', main);
    f.email.value = b.dataset.sample;
    f.password.value = DEMO_PASSWORD;
    f.requestSubmit();
  });
  $('form', main).onsubmit = e => {
    e.preventDefault();
    busy($('button', e.target), async () => { await login(e.target.email.value.trim(), e.target.password.value); enter(); });
  };
  return () => {};
}

/** After a login: the page you first asked for, or the home page of your role. */
function enter() {
  const { role } = session.get(), next = wanted?.role === role ? wanted.hash : HOME[role];
  wanted = null;
  if (location.hash === next) show();              // same address: the browser would not redraw by itself
  else location.hash = next;
}

function signUpPage(main) {
  main.innerHTML = `<div class="login"><h1>Create your account</h1>
    <form><label>Your name<input name="name" autocomplete="name" maxlength="100" required></label><label>Email<input name="email" type="email" autocomplete="username" maxlength="200" required></label>
      <label>Password, at least 8 characters<input name="password" type="password" autocomplete="new-password" minlength="8" maxlength="72" required></label>
      <label>Deliver to<select name="area">${Object.keys(AREAS).map(a => `<option>${a}</option>`).join('')}</select></label><button>Create account</button></form>
    <p>Already have an account? <a href="#/login">Log in</a></p>${optional()}</div>`;
  $('form', main).onsubmit = e => {
    e.preventDefault();
    const f = e.target.elements, [lat, lng] = AREAS[f.area.value];
    busy($('button', e.target), async () => { await signUp(f.name.value.trim(), f.email.value.trim(), f.password.value, { lat, lng }); enter(); });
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
      // On the demo site, opening a page gives you the account you last used for that role, or else its sample account.
      try {
        if (!config.demo_accounts) throw new Error('Log in to see this page.');
        const last = session.last(role);
        if (last) session.set(last); else await login(DEMO[role], DEMO_PASSWORD);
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
  leave = hash === '#/login' ? loginPage(main) : hash === '#/signup' ? signUpPage(main) : landing(main, config);
}

// The free server sleeps when nobody visits and needs about 15 seconds to start. Say so, and try again if it is not ready.
const waking = setTimeout(() => { $('#main').innerHTML = '<p class="empty" role="status">Waking up the kitchen. The first visit can take about 15 seconds…</p>'; }, 1200);
for (let i = 1; i <= 10; i++) {
  try { config = await api('GET', '/api/config'); break; } catch (e) { if (i === 10) toast(e.message); else await sleep(2000); }
}
clearTimeout(waking);
addEventListener('hashchange', show);
addEventListener('session', nav);                  // the name at the top follows every login and logout
show();
