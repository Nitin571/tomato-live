// Dish pictures, drawn here so the site needs no photo files. Every plate is seen from above, lit from the top left.
const c = (x, y, r, fill, more = '') => `<circle cx="${x}" cy="${y}" r="${r}" fill="${fill}" ${more}/>`;
const e = (x, y, rx, ry, fill, turn = 0) => `<ellipse cx="${x}" cy="${y}" rx="${rx}" ry="${ry}" fill="${fill}" transform="rotate(${turn} ${x} ${y})"/>`;
const line = (d, stroke, w) => `<path d="${d}" fill="none" stroke="${stroke}" stroke-width="${w}" stroke-linecap="round" stroke-linejoin="round"/>`;
/** n small things spread evenly over a circle, always in the same places. */
const scatter = (n, R, draw, cx = 60, cy = 60) => Array.from({ length: n }, (_, i) => {
  const a = i * 2.4, r = R * Math.sqrt((i + .5) / n);
  return draw(cx + r * Math.cos(a), cy + r * Math.sin(a), i);
}).join('');
const plate = (rim = '#fff', well = '#f1ece6') => c(62, 65, 47, '#000', 'opacity=".14"') + c(60, 60, 47, rim) + c(60, 60, 37, well);
const steel = plate('#d9dcde', '#eceeef') + c(60, 60, 42, 'none', 'stroke="#b9bec1" stroke-width="1.5"');
const bowl = (rim, inside) => c(62, 66, 43, '#000', 'opacity=".14"') + c(60, 60, 43, rim) + c(60, 60, 36, inside);
const leaf = (x, y, turn, s = 1) => e(x, y, 7 * s, 3.4 * s, '#3c8a3f', turn) + e(x - .8, y - .8, 4.6 * s, 1.3 * s, '#6db35c', turn);
const cup = (x, y, r, fill, rim = '#c9ced1') => c(x + 1, y + 2, r, '#000', 'opacity=".15"') + c(x, y, r, rim) + c(x, y, r - 2.5, fill);
const pizza = (sauce, cheese, top) => plate('#c99258', '#b98148') + c(60, 60, 41, '#d99a4e') + c(60, 60, 40, '#e8b266') + c(60, 60, 34, sauce)
  + scatter(13, 29, (x, y, i) => e(x, y, 8, 6.4, cheese, i * 40)) + top
  + [0, 45, 90, 135].map(a => `<path d="M60 20V100" stroke="#a9612c" stroke-width="1" opacity=".55" transform="rotate(${a} 60 60)"/>`).join('');

const DISH = {
  'Masala dosa': () => steel + `<g transform="rotate(-24 60 60)"><rect x="17" y="47" width="86" height="25" rx="12.5" fill="#b8651f"/><rect x="17" y="45" width="86" height="23" rx="11.5" fill="#dd9238"/><rect x="22" y="48" width="76" height="6" rx="3" fill="#f0b563"/>${line('M30 60h12M50 62h16M74 59h14', '#b8651f', 1.6)}</g>` + cup(45, 86, 11, '#f2f4e6') + cup(80, 82, 11, '#cf5a22') + scatter(4, 5, (x, y) => c(x, y, .9, '#3c8a3f'), 45, 86),
  'Podi idli': () => steel + [[45, 47], [75, 47], [45, 75], [75, 75]].map(([x, y]) => c(x + 1, y + 2, 14, '#000', 'opacity=".13"') + c(x, y, 14, '#fbf4e4') + c(x - 2, y - 2, 10, '#fffdf6') + scatter(16, 12, (a, b, i) => c(a, b, 1.3, i % 3 ? '#c4501e' : '#8a3412'), x, y)).join('') + leaf(60, 60, 30),
  'Curd rice': () => bowl('#b7743f', '#fdfbf3') + scatter(46, 33, (x, y, i) => e(x, y, 3.1, 1.3, i % 2 ? '#efe9d9' : '#fff', i * 50)) + scatter(12, 25, (x, y) => c(x, y, 1.2, '#3a2a20')) + leaf(48, 52, -30) + leaf(70, 66, 25) + leaf(62, 44, 70) + scatter(6, 20, (x, y) => c(x, y, 2.5, '#c8242f'), 63, 63) + line('M40 73q6-7 12-2', '#a8261a', 3.4),
  'Filter coffee': () => c(62, 65, 42, '#000', 'opacity=".14"') + c(60, 60, 42, '#c3c8cb') + c(60, 60, 36, '#e4e7e8') + c(60, 60, 33, '#d2d6d8') + c(62, 63, 25, '#000', 'opacity=".16"') + c(60, 60, 25, '#eef0f1') + c(60, 60, 21.5, '#8a4f28') + c(60, 60, 18, '#c08a56') + scatter(22, 17, (x, y, i) => c(x, y, 1.2 + i % 3 * .7, '#ecd2ae')) + line('M46 46a20 20 0 0 1 14-6', '#fff', 2.4),
  'Pyaaz kachori': () => plate('#e9e0cf', '#f8f3e8') + [[45, 48], [74, 50], [59, 77]].map(([x, y]) => c(x + 1, y + 2.5, 17, '#000', 'opacity=".15"') + c(x, y, 17, '#b96a24') + c(x - 1, y - 1, 15, '#d8923f') + e(x - 4, y - 5, 8, 5, '#eab469', -30) + line(`M${x - 6} ${y + 6}q6 4 12 0M${x + 2} ${y - 4}q5 1 6 5`, '#a65a1c', 1.4)).join('') + cup(88, 78, 10, '#6e2415', '#e4c9a4') + leaf(33, 74, 60),
  'Dal baati churma': () => plate('#b9793a', '#d79a57') + cup(42, 50, 19, '#e2a01f', '#f0e3cf') + scatter(9, 12, (x, y, i) => c(x, y, 1.4, i % 2 ? '#b3341c' : '#3c8a3f'), 42, 50) + [[76, 41], [83, 64]].map(([x, y]) => c(x + 1, y + 2, 13.5, '#000', 'opacity=".18"') + c(x, y, 13.5, '#a86428') + c(x - 1.5, y - 1.5, 11, '#cf9450') + line(`M${x - 7} ${y}h13M${x} ${y - 7}v13`, '#8a4c1a', 1.8)).join('') + cup(53, 84, 13.5, '#d9a552', '#f0e3cf') + scatter(16, 9.5, (x, y, i) => c(x, y, 1.6, i % 3 ? '#b97f33' : '#f1d39b'), 53, 84),
  'Gatte ki sabzi': () => bowl('#6f3a20', '#d98a2b') + c(60, 60, 33, '#e39a37') + scatter(11, 27, (x, y) => c(x + 1, y + 1.5, 7, '#000', 'opacity=".16"') + c(x, y, 7, '#e9c673') + c(x - 1, y - 1, 4.8, '#f6dd98')) + scatter(9, 30, (x, y) => c(x, y, 1.5, '#b3341c')) + leaf(52, 45, 20) + leaf(72, 73, -40),
  'Masala chaas': () => bowl('#a9562c', '#fbfaf2') + c(60, 60, 30, '#fffefa') + line('M40 60a20 20 0 0 1 36-11M80 62a20 20 0 0 1-33 13', '#ece8d8', 3) + scatter(20, 22, (x, y, i) => c(x, y, 1.1, i % 2 ? '#7a5a2c' : '#a8803e')) + leaf(58, 57, -20, 1.3) + leaf(67, 63, 40, 1.3) + leaf(56, 68, 95, 1.1),
  'Margherita': () => pizza('#cf3a20', '#fff3da', leaf(48, 46, 20, 1.2) + leaf(74, 54, -45, 1.2) + leaf(56, 76, 80, 1.2) + scatter(5, 26, (x, y) => c(x, y, 3.6, '#e2452b') + c(x - 1, y - 1, 1.3, '#f58a6c'))),
  'Burnt garlic & chilli': () => pizza('#b82f18', '#f6d489', scatter(15, 29, (x, y, i) => i % 2 ? e(x, y, 4.2, 2, '#7a4417', i * 60) : line(`M${x - 4} ${y}q4-5 8 0`, '#d3261a', 2.6)) + scatter(4, 20, (x, y) => leaf(x, y, x * 3, .7))),
  'Paneer tikka pizza': () => pizza('#cf5a1f', '#fbe3a8', scatter(9, 27, (x, y, i) => `<rect x="${x - 5}" y="${y - 5}" width="10" height="10" rx="2" fill="#e8842b" transform="rotate(${i * 33} ${x} ${y})"/><rect x="${x - 4}" y="${y - 4}" width="6" height="4" rx="1.5" fill="#fff0d2" transform="rotate(${i * 33} ${x} ${y})"/>`) + line('M42 72q8-7 15 0M68 40q8 2 9 10M66 80q7-1 11-7', '#c23a78', 2.6)),
  'Tomato soup': () => bowl('#fff', '#d63f1d') + c(60, 60, 33, '#e4532c') + e(50, 48, 14, 7, '#ee7449', -30) + line('M45 66q8 9 17 2t15-3', '#ffe6cf', 3.4) + leaf(62, 55, 20, 1.3) + leaf(70, 59, 70, 1.1) + scatter(7, 24, (x, y) => c(x, y, 1, '#5b1d0e')),
};
const plain = () => plate() + c(60, 60, 26, '#e2a24a') + c(56, 56, 19, '#efbd6d') + leaf(66, 62, -30, 1.2) + leaf(54, 68, 40);

/** The picture of one dish. Decoration only: the name is always written next to it. */
export const dish = name => `<svg class="food" viewBox="8 8 104 104" aria-hidden="true">${(DISH[name] ?? plain)()}</svg>`;
