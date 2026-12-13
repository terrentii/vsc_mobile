// Запуск: кто вошёл, первый экран, события сервера, клавиши, уведомления.
import { catchUp, clearSelection, closeChat, drawEmpty, drawHeader, isReading, onDeleted, onEdited, onMessage, onUpdated, openChat, pane, redrawAll } from './chat.js';
import { composer } from './composer.js';
import { ApiError, api, connect, disconnect, send } from './net.js';
import { enter, gone, openLogin, openSettings, warnGuest } from './panels.js';
import { buildSidebar, clearSearch, drawList, searchIn, sidebar, step } from './sidebar.js';
import { S, archived, face, guestRooms, nameOf, rememberGuest, room, title } from './store.js';
import { confirm, guard, h, icon, isDark, setTheme, toast } from './ui.js';

const app = document.getElementById('app');

// Рамка окна: строка меню сверху, строка состояния снизу

const status = h('span', { role: 'status' });
const setOffline = (on) => { status.className = on ? 'off' : ''; status.textContent = on ? 'Подключение…' : 'Подключено'; };
const ABOUT = 'https://about.soufos.ru';
const badge = h('button', { type: 'button', class: 'mb me', title: 'Настройки', onclick: () => openSettings() });
function drawBadge() { badge.replaceChildren(face(S.me, S.avatar, 'tiny', S.name || S.me), h('span', {}, S.name || S.me), icon('settings')); }
export function setMyAvatar(rev) { S.avatar = rev; drawBadge(); }
export function setMyName(name) { S.name = name; drawBadge(); }

const theme = h('button', { type: 'button', class: 'mb', onclick: () => setTheme(isDark() ? 'light' : 'dark') });
const drawTheme = () => theme.replaceChildren(icon(isDark() ? 'sun' : 'moon'), h('span', { class: 'wide' }, isDark() ? 'Светлая' : 'Тёмная'));
drawTheme();
addEventListener('theme', drawTheme);

function frame(...body) {
  if (S.me) drawBadge();
  app.replaceChildren(h('header', { class: 'menubar' }, h('img', { src: '/static/img/mys.png', alt: '' }), h('span', { class: 'brand' }, 'МЫС'), h('span', { class: 'grow' }),
    h('a', { class: 'mb', href: ABOUT, target: '_blank', rel: 'noopener', title: 'О проекте', 'aria-label': 'О проекте' }, icon('info'), h('span', { class: 'wide' }, 'О проекте')), theme,
    S.me && badge,
    S.anon ? h('button', { type: 'button', class: 'mb', onclick: () => openLogin() }, icon('user'), 'Войти') : h('button', { type: 'button', class: 'mb flat', onclick: guard(logout) }, 'Выход')),
  h('div', { class: 'frame' }, body),
  h('footer', { class: 'status' }, status, h('span', { class: 'wide keys' }, 'Ctrl+K поиск, Alt+', icon('up'), icon('down'), ' другой чат')));
}

// Safari на iPhone не уменьшает страницу, когда выезжает клавиатура, и поле ввода уходит под неё
window.visualViewport?.addEventListener('resize', () => {
  if (visualViewport.scale !== 1) return; // это масштаб щипком, а не клавиатура
  const covered = innerHeight - visualViewport.height > 80;
  if (covered) app.style.setProperty('--screen', visualViewport.height + 'px'); else app.style.removeProperty('--screen');
  if (covered) scrollTo(0, 0);
});

// Запуск

const join = (code) => api('POST', '/rooms/join', { code }).catch((e) => {
  if (e.status === 404) e.message = 'Комнаты с таким кодом нет';
  throw e;
});

/** Войти в комнату по коду. Гость получает имя AnonN только здесь, а не при открытии страницы. */
export async function joinRoom(code) {
  const r = await join(code);
  clearSearch();
  if (S.me) return enter(r);
  rememberGuest(r.id);
  history.replaceState(null, '', '/#' + r.id);
  await start();
}

/** Ссылка /room/<код>. Спрашиваем, потому что на неё мог перебросить чужой сайт, чтобы узнать логин. */
const joinByLink = guard(async (code) => {
  const known = [...S.rooms.values()].some((r) => r.code === code);
  if (known || S.anon || await confirm(`Войти в комнату ${code}?`, 'Войти', `Участники увидят ваш логин: ${S.me}` + (S.name ? ` и имя: ${S.name}` : ''))) await joinRoom(code);
});

export async function logout() {
  await api('POST', '/auth/logout');
  document.querySelectorAll('dialog[open]').forEach((d) => d.close());
  history.replaceState(null, '', '/');
  await start();
}

async function loadRooms() {
  const list = S.anon
    ? (await Promise.all(guestRooms().map((id) => api('GET', '/rooms/' + id).catch((e) => { if (e.status) rememberGuest(id, false); return null; })))).filter(Boolean)
    : (await api('GET', '/rooms')).rooms;
  S.rooms = new Map(list.map((r) => [r.id, r]));
  if (S.current != null && !S.rooms.has(S.current)) closeChat();
  drawList();
}

/** Собрать экран заново: при открытии страницы, после входа и выхода. Без аккаунта экран тот же. */
export async function start() {
  const code = location.pathname.match(/^\/room\/(\d{10})$/)?.[1];
  if (code) history.replaceState(null, '', '/');
  const who = await api('GET', '/session');
  disconnect();
  closeChat(false);
  clearSearch();
  Object.assign(S, { me: who.login, name: who.name, anon: who.anon, avatar: who.avatar_rev });
  await loadRooms();
  buildSidebar();
  document.body.dataset.view = 'list';
  frame(sidebar, pane);
  drawEmpty();
  if (S.me) { setOffline(true); connect(onEvent); } else { status.className = ''; status.textContent = 'Вы без аккаунта'; }
  const id = +location.hash.slice(1);
  if (S.rooms.has(id)) openChat(id, { push: false }); else if (id) history.replaceState(null, '', '/');
  if (S.anon && S.rooms.size) warnGuest();
  if (code) joinByLink(code);
}

// События

const refreshRoom = guard(async (id) => {
  try {
    const look = (x) => JSON.stringify([x?.avatars, x?.names]), old = look(S.rooms.get(id)), r = { ...S.rooms.get(id), ...await api('GET', '/rooms/' + id) };
    S.rooms.set(id, r);
    drawList();
    if (id === S.current) { drawHeader(); if (look(r) !== old) redrawAll(); }
    if (r.avatars[S.me] && r.avatars[S.me] !== S.avatar) setMyAvatar(r.avatars[S.me]); // сменили в другой вкладке
    if (!S.anon && (r.names[S.me] || null) !== S.name) setMyName(r.names[S.me] || null);
  } catch (e) {
    if (e instanceof ApiError && (e.status === 403 || e.status === 404)) { if (S.rooms.has(id)) gone(id); } else throw e;
  }
});

let first = true;
const typingTimers = new Map();
const typing = (id, on) => {
  clearTimeout(typingTimers.get(id));
  if (on) { S.typing.set(id, true); typingTimers.set(id, setTimeout(() => typing(id, false), 4000)); } else if (!S.typing.delete(id)) return;
  drawList();
  if (id === S.current) drawHeader();
};

// «В сети» собеседник видит, только пока на страницу смотрят
const look = () => send({ type: 'active', on: isReading() });
for (const t of ['focus', 'blur']) addEventListener(t, look);
document.addEventListener('visibilitychange', look);

const onEvent = guard(async (e) => {
  const r = S.rooms.get(e.room_id);
  switch (e.type) {
    case 'ready':
      look();
      setOffline(false);
      if (first) { first = false; await catchUp(true); } else { await loadRooms(); await catchUp(); drawHeader(); }
      break;
    case 'closed': setOffline(true); break;
    case 'error': // сеанс больше не действует: аккаунт удалён или вышли со всех устройств
      if ((await api('GET', '/session')).login === S.me) { setOffline(true); break; }
      if (!S.anon) toast('Вы вышли из аккаунта');
      await start();
      break;
    case 'message': {
      const { type, ...m } = e;
      if (!r) return refreshRoom(e.room_id);
      const mine = m.sender === S.me;
      r.updated_at = m.created_at;
      r.last_message = { id: m.id, sender: m.sender, body: snippet(m) };
      if (mine) { r.unread = 0; r.last_read = m.id; } else r.unread++;
      if (!mine) typing(r.id, false);
      onMessage(m);
      drawList();
      if (!mine && !isReading() && !archived(r)) notify(r, m);
      break;
    }
    case 'message_edited': if (r?.last_message?.id === e.id) { r.last_message.body = e.body.slice(0, 60); drawList(); } onEdited(e); break;
    case 'message_deleted': onDeleted(e); if (r) refreshRoom(r.id); break;
    case 'message_updated': onUpdated(e.message); break;
    case 'room_updated': await refreshRoom(e.room_id); break;
    case 'room_removed': if (r) { if (S.current === r.id) toast('Чат удалён'); gone(r.id); } break;
    case 'read':
      if (!r) break;
      if (e.login === S.me) refreshRoom(r.id);
      else { const from = r.peer_read || 0; r.peer_read = Math.max(from, e.message_id); if (r.id === S.current) markPeerRead(); }
      break;
    case 'typing': if (r && e.login !== S.me) typing(r.id, true); break;
    case 'presence': if (r && e.login === r.peer) { r.peer_online = e.online; drawList(); if (r.id === S.current) drawHeader(); } break;
  }
});

function markPeerRead() { // только галочки: перерисовывать ради них сообщения незачем
  for (const el of document.querySelectorAll('.msg.own:not(.pending)')) if (+el.dataset.id <= room().peer_read) el.querySelector('.meta .i:last-child')?.replaceWith(icon('checks'));
}

function snippet(m) {
  if (m.body) return m.body.slice(0, 60);
  const a = m.attachments;
  if (a.length > 1) return `Альбом, ${a.length}`;
  return { image: 'Изображение', gif: 'GIF', voice: 'Голосовое сообщение', video: 'Видео' }[a[0]?.kind] || a[0]?.name || '';
}

// Уведомления

const worker = navigator.serviceWorker?.register('/sw.js').catch(() => null);
navigator.serviceWorker?.addEventListener('message', (e) => { if (e.data.open) openChat(e.data.open); });
async function notify(r, m) {
  if (localStorage.getItem('notify') !== '1' || !('Notification' in window) || Notification.permission !== 'granted') return;
  const reg = await worker;
  reg?.showNotification(title(r), { body: (r.is_dialog ? '' : nameOf(m.sender, r) + ': ') + snippet(m), tag: 'room' + r.id, icon: '/static/img/mys.png', data: { room: r.id } });
}

// Клавиши и «назад»

addEventListener('keydown', (e) => {
  if (document.querySelector('dialog[open]')) return;
  const ctrl = e.ctrlKey || e.metaKey;
  if (ctrl && e.code === 'KeyK') { e.preventDefault(); searchIn(null); } // code, а не key: раскладка может быть русской
  else if (ctrl && e.code === 'KeyF' && S.current != null) { e.preventDefault(); searchIn(room()); } else if (e.altKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) { e.preventDefault(); step(e.key === 'ArrowUp' ? -1 : 1); } else if (e.key === 'Escape') {
    if (!(clearSelection() || composer.cancel() || clearSearch())) closeChat();
  }
});
addEventListener('popstate', () => {
  const id = +location.hash.slice(1);
  if (S.rooms.has(id)) openChat(id, { push: false }); else closeChat(false);
});

start().catch((e) => {
  frame(h('div', { class: 'empty' }, h('h1', {}, 'Ошибка'), h('p', {}, e.code ? e.message : 'Страница не загрузилась'), h('button', { class: 'btn primary', onclick: () => location.reload() }, 'Повторить')));
});
