// Список чатов и поиск (он же быстрый переход по Ctrl+K).
import { openChat } from './chat.js';
import { api } from './net.js';
import { joinRoom } from './main.js';
import { enter, newRoom, openLogin, openRoomInfo } from './panels.js';
import { S, archived, avatar, invited, nameOf, sorted, title } from './store.js';
import { btn, gestures, guard, h, icon, iconBtn, isTouch, menu, parseTime, shortTime } from './ui.js';

let archiveOpen = false;
let scope = null, results = null, query = 0, nextBefore = null;
const search = h('input', { type: 'search', placeholder: 'Поиск', 'aria-label': 'Поиск по чатам и сообщениям', autocomplete: 'off' });
const chip = h('button', { type: 'button', class: 'chip', hidden: true, title: 'Искать везде', onclick: () => { scope = null; update(); search.focus(); } });
// Поле поиска появляется только на время поиска: по Ctrl+K или кнопке в чате
const findBar = h('div', { class: 'find', hidden: true }, h('div', { class: 'field' }, icon('search'), chip, search, iconBtn('close', 'Закрыть поиск', () => clearSearch())));
const items = h('nav', { class: 'rooms', 'aria-label': 'Чаты' });
const count = h('span', { class: 'count', title: 'Чатов' });
export const sidebar = h('aside', { class: 'side' });

export function buildSidebar() {
  sidebar.replaceChildren(h('header', {}, h('h2', {}, 'Чаты'), count, iconBtn('search', 'Поиск по всем чатам', () => searchIn(null))),
    findBar, items,
    h('footer', {}, btn([icon('plus'), 'Новая комната'], newRoom, 'primary'), h('form', { class: 'pair', onsubmit: guard(async (e) => {
      e.preventDefault();
      const to = who.value.trim();
      if (/^\d{10}$/.test(to)) { await joinRoom(to); who.value = ''; } // Логин из ровно 10 цифр отсюда не найти, он выглядит как код
      else if (S.anon) openLogin('Чтобы написать человеку по логину, нужен аккаунт. В комнату по коду можно войти и так.', write); else await write();
    }) }, who, h('button', { class: 'arrow', title: 'Открыть чат', 'aria-label': 'Открыть чат' }, icon('send')))));
  if (S.anon && !S.rooms.size && !isTouch()) setTimeout(() => who.focus());
}
const who = h('input', { placeholder: 'Логин или код комнаты', 'aria-label': 'Логин человека или код комнаты', maxlength: '32', required: true, autocomplete: 'off', autocapitalize: 'none' });
async function write() {
  enter(await api('POST', '/dialogs', { login: who.value.trim() }));
  who.value = '';
}

/** Первый экран гостя. */
export const intro = () => h('div', { class: 'intro' }, h('h1', {}, 'Можно без аккаунта'),
  h('p', {}, 'Введите код комнаты в поле под кнопкой «Новая комната» и сразу читайте и пишите.'),
  h('p', {}, 'С аккаунтом можно создавать свои комнаты и переписываться один на один.'), btn('Войти или создать аккаунт', () => openLogin(), 'plain'));

function row(r) {
  const last = r.last_message, mine = last?.sender === S.me;
  const preview = S.typing.get(r.id) ? 'печатает…' : r.pending_invite ? (invited(r) ? 'хочет написать вам' : 'приглашение отправлено')
    : last ? (mine ? 'Вы: ' : r.is_dialog || r.is_direct ? '' : nameOf(last.sender, r) + ': ') + last.body.split('\n')[0]  : r.is_direct ? 'заметки для себя' : r.is_dialog ? 'сообщений пока нет' : 'ID ' + r.code;
  return h('button', { type: 'button', class: 'row' + (r.id === S.current ? ' on' : '') + (r.is_direct || invited(r) ? ' mark' : ''), 'data-id': String(r.id), 'aria-current': r.id === S.current ? 'true' : null, onclick: () => openChat(r.id) },
    avatar(r), h('span', { class: 'tx' }, h('span', { class: 'l1' }, h('span', { class: 'name' }, title(r)), r.peer_online && h('span', { class: 'dot', title: 'В сети' }),
      r.pinned && icon('pin'), last && h('time', {}, shortTime(parseTime(r.updated_at)))),
    h('span', { class: 'l2' }, h('span', {}, preview), invited(r) && h('span', { class: 'num' }, 'новое'), r.unread > 0 && h('span', { class: 'num', 'aria-label': 'Непрочитанных: ' + r.unread }, r.unread > 99 ? '99+' : String(r.unread)))));
}

function found(m) {
  const r = S.rooms.get(m.room_id), q = search.value.trim().toLowerCase();
  const text = m.body || m.attachments.map((a) => a.name).join(', ');
  const at = Math.max(0, text.toLowerCase().indexOf(q)), from = Math.max(0, at - 24);
  return h('button', { type: 'button', class: 'row hit', onclick: () => openChat(m.room_id, { jump: m.id }) }, h('span', { class: 'tx' },
    h('span', { class: 'l1' }, h('span', { class: 'name' }, scope ? nameOf(m.sender, r) : r ? title(r) : ''), h('time', {}, shortTime(parseTime(m.created_at)))),
    h('span', { class: 'l2' }, h('span', {}, (from ? '…' : '') + text.slice(from, at), h('mark', {}, text.slice(at, at + q.length)), text.slice(at + q.length, at + 120)))));
}

function archiveRow(away) {
  const unread = away.filter((r) => r.unread).length;
  return h('button', { type: 'button', class: 'archive', 'aria-expanded': String(archiveOpen), onclick: () => { archiveOpen = !archiveOpen; drawList(); items.querySelector('.archive')?.focus(); } },
    icon('archive'), h('span', {}, 'Архив'), h('span', { class: 'n', title: unread ? 'Чатов с новыми сообщениями: ' + unread : 'Чатов в архиве' }, unread ? `${unread} / ${away.length}` : String(away.length)), icon(archiveOpen ? 'up' : 'down'));
}

export function drawList() {
  const q = search.value.trim().toLowerCase();
  const rooms = scope ? [] : sorted().filter((r) => !q || title(r).toLowerCase().includes(q));
  const top = items.scrollTop;
  const scopeRoom = scope && S.rooms.get(scope);
  chip.hidden = !scopeRoom;
  if (scopeRoom) chip.replaceChildren(h('span', {}, title(scopeRoom)), icon('close'));
  const away = [...S.rooms.values()].filter(archived);
  if (!away.length) archiveOpen = false;
  count.textContent = String(S.rooms.size - away.length).padStart(2, '0');
  const calls = rooms.filter(invited);
  if (S.anon && !S.rooms.size && !q) items.replaceChildren(intro()); // видно только на телефоне: там пустой области чата нет
  else items.replaceChildren(...(calls.length ? [h('h3', {}, 'Приглашения'), ...calls.map(row), h('h3', {}, 'Все чаты')] : []), ...rooms.filter((r) => !invited(r) && (q || !archived(r))).map(row), ...(q || scope || !away.length ? [] : [archiveRow(away), ...(archiveOpen ? rooms.filter(archived).map(row) : [])]), ...(results ? [h('h3', {}, results.length ? 'Сообщения' : rooms.length ? '' : 'Ничего не найдено'), ...results.map(found),
    nextBefore ? h('button', { type: 'button', class: 'btn plain', onclick: guard(() => find(nextBefore)) }, 'Показать ещё') : ''] : []));
  items.scrollTop = top;
  const unread = [...S.rooms.values()].reduce((s, r) => s + (archived(r) ? 0 : r.unread), 0);
  document.title = unread ? `(${unread}) МЫС` : 'МЫС';
}

async function find(before) {
  const q = search.value.trim(), ticket = ++query;
  if (q.length < 2 || (S.anon && !scope)) { results = null; nextBefore = null; return drawList(); }
  const p = new URLSearchParams({ q, ...(scope && { room_id: scope }), ...(before && { before }) });
  const out = await api('GET', '/search?' + p);
  if (ticket !== query) return; // набрали дальше — этот ответ уже не нужен
  results = before ? [...results, ...out.messages] : out.messages;
  nextBefore = out.next_before;
  drawList();
}

let timer;
function update() { clearTimeout(timer); results = null; drawList(); timer = setTimeout(guard(() => find()), 250); }
search.addEventListener('input', update);
search.addEventListener('keydown', (e) => {
  if (e.key === 'Enter') items.querySelector('.row')?.click();
  if (e.key === 'ArrowDown') { e.preventDefault(); items.querySelector('.row')?.focus(); }
});
items.addEventListener('keydown', (e) => {
  const to = { ArrowDown: 'nextElementSibling', ArrowUp: 'previousElementSibling' }[e.key];
  if (to) { e.preventDefault(); document.activeElement[to]?.focus(); }
});

export function searchIn(r) { document.body.dataset.view = 'list'; scope = r?.id || null; findBar.hidden = false; search.focus(); search.select(); update(); }
/** Закрыть поиск; false — он и не был открыт. */
export function clearSearch() {
  if (findBar.hidden) return false;
  findBar.hidden = true;
  search.value = ''; scope = null; results = null; nextBefore = null; query++;
  clearTimeout(timer);
  search.blur();
  drawList();
  return true;
}
/** Соседний чат: Alt+↑/↓. */
export function step(by) {
  const all = sorted().filter((r) => archiveOpen || !archived(r) || r.id === S.current), i = all.findIndex((r) => r.id === S.current);
  const next = all[i < 0 ? 0 : i + by];
  if (next) openChat(next.id);
}

// Действия с чатом

const pin = guard(async (r) => { Object.assign(r, await api('PATCH', `/rooms/${r.id}/me`, { pinned: !r.pinned })); drawList(); });
const archive = guard(async (r) => { Object.assign(r, await api('PATCH', `/rooms/${r.id}/me`, { archived: !r.archived })); drawList(); });
const read = guard(async (r) => { await api('POST', `/rooms/${r.id}/read`, {}); r.unread = 0; r.last_read = r.last_message?.id ?? r.last_read; drawList(); });
const roomOf = (el) => S.rooms.get(+el.dataset.id);
const rowMenu = (r, x, y) => menu(x, y, [
  !S.anon && ['pin', r.pinned ? 'Открепить' : 'Закрепить', () => pin(r)],
  !S.anon && r.unread > 0 && ['check', 'Отметить прочитанным', () => read(r)], ['user', 'О чате', () => openRoomInfo(r)],
  !S.anon && !invited(r) && ['archive', r.archived ? 'Вернуть из архива' : 'В архив', () => archive(r)],
]);
items.addEventListener('contextmenu', (e) => {
  const el = e.target.closest('[data-id]');
  if (!el) return;
  e.preventDefault();
  if (e.pointerType !== 'touch') rowMenu(roomOf(el), e.clientX, e.clientY);
});
gestures(items, {
  pick: (t) => t.closest('[data-id]'), hold: (el, x, y) => rowMenu(roomOf(el), x, y),
  swipe: { left: (el) => !S.anon && read(roomOf(el)), right: (el) => !S.anon && pin(roomOf(el)) },
});
