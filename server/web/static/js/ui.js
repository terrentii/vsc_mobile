// Мелочи интерфейса: создание узлов, иконки, меню, окна, форматирование.

// Один стиль на все значки: сетка 20×20, рисунок в поле 3…17, только прямые и углы 45°,
// вместо кругов восьмиугольники, точка — квадрат. Толщина линии как у рамок (.i в app.css).
const OCT = 'M7 3h6l4 4v6l-4 4H7l-4-4V7z';
const ICONS = {
  plus: 'M10 3v14M3 10h14', close: 'M4 4l12 12M16 4L4 16', back: 'M13 3l-7 7 7 7', next: 'M7 3l7 7-7 7',
  send: 'M3 10h14M11 4l6 6-6 6', down: 'M10 3v14M4 11l6 6 6-6', up: 'M10 17V3M4 9l6-6 6 6',
  reply: 'M8 4L3 9l5 5M3 9h11l3 3v4', forward: 'M12 4l5 5-5 5M17 9H6l-3 3v4',
  search: 'M6.5 3h4L14 6.5v4L10.5 14h-4L3 10.5v-4zM12.25 12.25L17 17',
  more: 'M9.25 3.25h1.5v1.5h-1.5zM9.25 9.25h1.5v1.5h-1.5zM9.25 15.25h1.5v1.5h-1.5z',
  settings: 'M3 6h6M14 6h3M9 3.5h5v5H9zM3 14h3M11 14h6M6 11.5h5v5H6z',
  // скрепка: шаг проволоки везде ровно 3, загибы — половины правильных восьмиугольников шириной 9, 6 и 3
  archive: 'M3 4h14v4H3zM4.5 8v9h11V8M8 11.5h4',
  clip: 'M14.5 6V14.364L11.864 17H8.136L5.5 14.364V4.757L7.257 3H9.743L11.5 4.757V13.121L10.621 14H9.379L8.5 13.121V6',
  mic: 'M8 3h4v8H8zM5 9v2l3 3h4l3-3V9M10 14v3M7 17h6',
  pin: 'M7 3h6v6l3 3H4l3-3zM10 12v5', edit: 'M3 17v-4L13 3l4 4L7 17zM10.5 5.5l4 4', copy: 'M7 7h10v10H7zM13 7V3H3v10h4',
  trash: 'M3 6h14M7 6V3h6v3M5 6v11h10V6M8.5 9.5v4M11.5 9.5v4', save: 'M10 3v9M6 8l4 4 4-4M3 13v4h14v-4',
  check: 'M3 10l5 5 9-9', checks: 'M1 10l4.5 4.5L13 7M10 14l.5.5L18 7', select: 'M3 3h14v14H3zM6 10l3 3 5-5',
  file: 'M4 3h8l4 4v10H4zM12 3v4h4', image: 'M3 4h14v12H3zM3 13l4-4 4 4 2-2 4 4M12.5 6.5H14V8h-1.5z',
  gif: 'M3 4h14v12H3zM8 8H5.5v4H8v-2M10 8v4M12.5 12V8H15M12.5 10h2', camera: 'M3 6h3l2-2h4l2 2h3v10H3zM8.5 8.5h3L13 10v2l-1.5 1.5h-3L7 12v-2z',
  play: 'M7 3l7 7-7 7z', pause: 'M5 4h3v12H5zM12 4h3v12h-3z', poll: 'M4 17v-7M10 17V3M16 17V7',
  clock: OCT + 'M10 6v4l3 3', info: OCT + 'M10 9.5v4M10 6.5v.2', user: 'M8 3h4l2 2v3l-2 2H8L6 8V5zM3 17v-2l2-2h10l2 2v2',
  sun: 'M8.5 6.5h3l2 2v3l-2 2h-3l-2-2v-3zM10 2v1.5M10 16.5V18M2 10h1.5M16.5 10H18M4.3 4.3l1 1M15.7 4.3l-1 1M4.3 15.7l1-1M15.7 15.7l-1-1',
  moon: 'M9 3H7L3 7v6l4 4h6l4-4v-2h-5L9 8z',
};

export function icon(name) {
  const t = document.createElement('template'); // путь — константа выше, пользовательских данных тут нет
  t.innerHTML = `<svg class="i" viewBox="0 0 20 20" aria-hidden="true"><path d="${ICONS[name]}"/></svg>`;
  return t.content.firstChild;
}

/** h('div', {class: 'a', onclick: f}, 'текст', узел, null) — текст всегда остаётся текстом. */
export function h(tag, props = {}, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'class') el.className = v;
    else if (k === 'vars') for (const [n, x] of Object.entries(v)) el.style.setProperty('--' + n, x);
    else if (k in el && typeof v !== 'string') el[k] = v;
    else el.setAttribute(k, v === true ? '' : v);
  }
  el.append(...kids.flat(Infinity).filter((x) => x != null && x !== false));
  return el;
}

export const iconBtn = (name, label, onclick, cls = '') =>
  h('button', { type: 'button', class: 'ib ' + cls, title: label, 'aria-label': label, onclick }, icon(name));
export const btn = (label, onclick, cls = '') => h('button', { type: 'button', class: 'btn ' + cls, onclick }, label);

export function toast(text) {
  document.querySelector('.toast')?.remove();
  const t = h('div', { class: 'toast', role: 'status' }, text);
  (document.querySelector('dialog[open]:last-of-type') || document.body).append(t); // окно перекрывает страницу
  setTimeout(() => t.remove(), 3500);
}

/** Обёртка обработчика: ошибка сервера становится понятным сообщением, а не тишиной. */
export const guard = (fn) => async (...a) => {
  try { return await fn(...a); } catch (e) {
    if (e.name === 'AbortError') return;
    if (!e.code) console.error(e);
    toast(e.code ? e.message : 'Не получилось. Попробуйте ещё раз');
  }
};

// Окна и меню

/** Окно на нативном <dialog>: фокус внутри, Esc и щелчок мимо закрывают. */
export function modal(title, ...body) {
  const d = h('dialog', { class: 'modal', 'aria-label': title },
    h('header', {}, h('h2', { tabindex: '-1', autofocus: true }, title), iconBtn('close', 'Закрыть', () => d.close())), h('div', { class: 'body' }, body));
  let downOutside = false; // выделение текста, законченное мимо окна, закрывать его не должно
  d.addEventListener('pointerdown', (e) => { downOutside = e.target === d; });
  d.addEventListener('click', (e) => { if (e.target === d && downOutside) d.close(); });
  d.addEventListener('close', () => d.remove());
  document.body.append(d);
  d.showModal();
  return d;
}

export const confirm = (text, yes = 'Удалить', hint = '') => new Promise((done) => {
  const d = modal(text, hint && h('p', {}, hint), h('div', { class: 'actions' }, btn('Отмена', () => d.close()),
    btn(yes, () => { done(true); d.close(); }, hint ? 'primary' : 'danger')));
  d.addEventListener('close', () => done(false));
});

/** Окно с одним полем. submit(value) может бросить ошибку — окно останется. */
export function ask(title, { label, value = '', button = 'Готово', type = 'text', ...attrs }, submit) {
  const input = h('input', { type, value, required: true, autocomplete: 'off', 'aria-label': label || title, placeholder: label, ...attrs });
  const d = modal(title, h('form', {
    onsubmit: guard(async (e) => { e.preventDefault(); await submit(input.value.trim()); d.close(); }),
  }, input, h('div', { class: 'actions' }, h('button', { class: 'btn primary' }, button))));
  input.focus();
  input.select?.();
}

/** Контекстное меню у точки; на узком экране — лист снизу (решает CSS). items: [иконка, подпись, действие, класс]. */
export function menu(x, y, items) {
  const list = items.filter(Boolean);
  if (!list.length) return;
  const d = h('dialog', { class: 'menu' }, h('div', { role: 'menu' }, list.map(([ic, label, run, cls = '']) =>
    h('button', { type: 'button', role: 'menuitem', class: cls, onclick: () => { d.close(); run(); } }, icon(ic), label))));
  d.addEventListener('click', (e) => { if (e.target === d) d.close(); });
  d.addEventListener('contextmenu', (e) => { e.preventDefault(); if (e.target === d) d.close(); });
  d.addEventListener('close', () => d.remove());
  d.addEventListener('keydown', (e) => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    e.preventDefault();
    const all = [...d.querySelectorAll('button')];
    all.at((all.indexOf(document.activeElement) + (e.key === 'ArrowDown' ? 1 : -1)) % all.length).focus();
  });
  document.body.append(d);
  d.showModal();
  const box = d.firstChild.getBoundingClientRect();
  d.firstChild.style.setProperty('--x', Math.max(8, Math.min(x, innerWidth - box.width - 12)) + 'px');
  d.firstChild.style.setProperty('--y', Math.max(8, Math.min(y, innerHeight - box.height - 12)) + 'px');
}

export function menuAt(el, items) {
  const r = el.getBoundingClientRect();
  menu(r.left, r.bottom + 6, items);
}

// Форматирование

const pad = (n) => String(n).padStart(2, '0');
export const parseTime = (s) => new Date(s.endsWith('Z') ? s : s + 'Z'); // сервер отдаёт UTC без пояса
export const hm = (d) => pad(d.getHours()) + ':' + pad(d.getMinutes());
export const sameDay = (a, b) => a.toDateString() === b.toDateString();

export function dayName(d) {
  const now = new Date(), y = new Date(now);
  y.setDate(now.getDate() - 1);
  if (sameDay(d, now)) return 'Сегодня';
  if (sameDay(d, y)) return 'Вчера';
  return d.toLocaleDateString('ru', { day: 'numeric', month: 'long', ...(d.getFullYear() !== now.getFullYear() && { year: 'numeric' }) });
}

export function shortTime(d) {
  const now = new Date();
  if (sameDay(d, now)) return hm(d);
  if (now - d < 6 * 864e5) return d.toLocaleDateString('ru', { weekday: 'short' });
  return d.toLocaleDateString('ru', { day: '2-digit', month: '2-digit', ...(d.getFullYear() !== now.getFullYear() && { year: '2-digit' }) });
}

/** Значение для <input type="datetime-local"> в местном времени. */
export const localInput = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${hm(d)}`;

export function bytes(n) {
  const units = ['Б', 'КБ', 'МБ', 'ГБ'];
  let i = 0;
  while (n >= 1024 && i < 3) { n /= 1024; i++; }
  return (i && n < 10 ? n.toFixed(1) : Math.round(n)) + ' ' + units[i];
}

export const duration = (s) => `${Math.floor((s || 0) / 60)}:${pad(Math.floor((s || 0) % 60))}`;

export function plural(n, one, few, many) {
  const d = n % 10, t = n % 100;
  return `${n} ${d === 1 && t !== 11 ? one : d >= 2 && d <= 4 && (t < 12 || t > 14) ? few : many}`;
}

let hljs;
function highlight(el) {
  hljs ||= new Promise((done) => {
    document.head.append(h('script', { src: '/static/vendor/highlight.min.js', onload: () => done(window.hljs), onerror: () => done(null) }));
  });
  hljs.then((lib) => lib?.highlightElement(el));
}

/** Текст сообщения: ссылки, `код` и ```блоки кода```. */
export function richText(text) {
  const out = document.createDocumentFragment();
  for (const part of text.split(/(```[\s\S]+?```\n?|`[^`\n]+`|https?:\/\/[^\s<>"'`]+)/gi)) {
    if (!part) continue;
    const block = part.trimEnd();
    if (block.startsWith('```') && block.endsWith('```') && block.length > 6) {
      const [, lang, code] = block.slice(3, -3).match(/^(?:([\w+#-]+)\n)?([\s\S]*)$/);
      const el = h('code', { class: lang ? 'language-' + lang : null }, code.replace(/^\n|\n$/g, ''));
      highlight(el);
      out.append(h('pre', {}, h('div', { class: 'bar' }, h('span', {}, '//// ', lang || 'code'), h('button', { type: 'button', onclick: () => copy(el.textContent) }, 'Копировать')), el));
    } else if (/^`[^`]+`$/.test(part)) out.append(h('code', {}, part.slice(1, -1)));
    else if (/^https?:\/\//i.test(part)) {
      const url = part.replace(/[.,;:!?)\]}»]+$/, '');
      out.append(h('a', { href: url, target: '_blank', rel: 'noopener noreferrer' }, url), part.slice(url.length));
    } else out.append(part);
  }
  return out;
}

export async function copy(text, done = 'Скопировано') {
  try { await navigator.clipboard.writeText(text); toast(done); } catch { toast('Не получилось скопировать'); }
}

// Жесты

/**
 * Касания на списке (делегированно): долгое нажатие, двойной тап, сдвиг строки.
 * pick(target) → элемент строки; swipe = {left, right} — действия; мышь не трогаем.
 */
export function gestures(root, { pick, hold, tap2, swipe = {} }) {
  let el, x0, y0, dx, timer, axis, held, lastTap = 0, lastEl;
  const reset = () => {
    clearTimeout(timer);
    if (el) { el.classList.remove('dragging'); el.style.removeProperty('--dx'); }
    el = null;
  };
  root.addEventListener('touchstart', (e) => {
    reset();
    if (e.touches.length > 1 || !(el = pick(e.target))) return;
    ({ clientX: x0, clientY: y0 } = e.touches[0]);
    dx = 0; axis = null; held = false;
    const target = el;
    timer = setTimeout(() => { held = true; navigator.vibrate?.(10); reset(); hold?.(target, x0, y0); }, 450);
  }, { passive: true });
  root.addEventListener('touchmove', (e) => {
    if (!el) return;
    const mx = e.touches[0].clientX - x0, my = e.touches[0].clientY - y0;
    if (!axis && Math.hypot(mx, my) > 10) { clearTimeout(timer); axis = Math.abs(mx) > Math.abs(my) * 1.5 ? 'x' : 'y'; }
    if (axis !== 'x') return;
    if (!swipe[mx < 0 ? 'left' : 'right']) { dx = 0; return el.style.setProperty('--dx', '0px'); }
    dx = Math.max(-80, Math.min(80, mx));
    el.classList.add('dragging');
    el.style.setProperty('--dx', dx + 'px');
  }, { passive: true });
  root.addEventListener('touchend', (e) => {
    if (held) { e.preventDefault(); held = false; return; } // долгое нажатие — не щелчок
    if (!el) return;
    const target = el, moved = axis, shift = dx;
    reset();
    if (moved === 'x' && Math.abs(shift) > 55) swipe[shift < 0 ? 'left' : 'right'](target);
    if (moved) return;
    const now = Date.now();
    if (tap2 && now - lastTap < 300 && lastEl === target) { lastTap = 0; tap2(target); } else { lastTap = now; lastEl = target; }
  });
  root.addEventListener('touchcancel', reset);
}

export const isDark = () => (document.documentElement.dataset.theme || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light')) === 'dark';
export function setTheme(v) {
  if (v === 'system') { localStorage.removeItem('theme'); delete document.documentElement.dataset.theme; } else { localStorage.setItem('theme', v); document.documentElement.dataset.theme = v; }
  dispatchEvent(new Event('theme'));
}
export const isTouch = () => matchMedia('(pointer: coarse)').matches;
