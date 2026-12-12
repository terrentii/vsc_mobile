// Открытый чат: шапка, лента, закреп, выделение, отправка с очередью.
import { composer } from './composer.js';
import { renderMessage } from './message.js';
import { api, send as wsSend, upload } from './net.js';
import { chooseRoom, openRoomInfo, openScheduled } from './panels.js';
import { drawList, intro, searchIn } from './sidebar.js';
import { S, avatar, canPin, mediaUrl, nameOf, room, title } from './store.js';
import { confirm, copy, dayName, gestures, guard, h, icon, iconBtn, btn, menu, menuAt, parseTime, plural, sameDay, toast } from './ui.js';

const PAGE = 60;
export const pane = h('main', { class: 'chat', 'aria-label': 'Чат' });
const header = h('header', { class: 'top' });
const notice = h('div', { class: 'notice', hidden: true });
const pinBar = h('button', { type: 'button', class: 'pinbar', hidden: true });
const list = h('div', { class: 'list' });
const feed = h('div', { class: 'feed', tabindex: '-1', 'aria-live': 'polite' }, list);
const jumpBtn = iconBtn('down', 'К последним', () => toEnd(), 'jump');
jumpBtn.hidden = true;

let msgs = [], nodes = new Map(), older = false, newer = false, busy = false, stick = true, readLine = null, pins = [], pinAt = 0;
let selected = new Set(), anchor = null, opening = 0;
const outbox = new Map(); // roomId → неотправленные сообщения
const url = (id) => `/rooms/${id}/messages`;

// Открытие

export function closeChat(push = true) {
  if (S.current == null) return;
  composer.saveDraft();
  S.current = null;
  opening++;
  document.body.dataset.view = 'list';
  if (push) history.pushState(null, '', '/');
  drawEmpty();
  drawList();
}

export function drawEmpty() {
  const any = S.rooms.size > (S.anon ? 0 : 1); // «Избранное» есть у каждого с аккаунтом
  pane.replaceChildren(h('div', { class: 'empty' }, h('img', { src: '/static/img/mys.png', alt: '' }), S.anon && !any ? intro() : [
    h('h1', {}, any ? 'Выберите чат' : 'Чатов пока нет'),
    h('p', {}, any ? 'Чтобы войти в комнату по коду, введите его в поле под кнопкой «Новая комната».' : 'Создайте комнату или напишите кому-нибудь по логину.')]));
}

export const openChat = guard(async (id, { jump, push = true } = {}) => {
  const r = S.rooms.get(id);
  if (!r) return toast('Этот чат вам больше не доступен');
  if (S.current === id) { document.body.dataset.view = 'chat'; if (jump) await jumpTo(jump); return; }
  composer.saveDraft();
  const ticket = ++opening;
  S.current = id;
  msgs = []; nodes = new Map(); older = newer = false; stick = true; pins = []; pinAt = 0;
  readLine = r.unread ? r.last_read || 0 : null;
  clearSelection();
  if (push) history.pushState(null, '', '#' + id);
  document.body.dataset.view = 'chat';
  list.replaceChildren();
  pane.replaceChildren(header, notice, pinBar, h('div', { class: 'desk' + (r.is_dialog ? ' dialog' : '') }, h('div', { class: 'grid', 'aria-hidden': 'true' }), feed, jumpBtn), composer.el);
  drawHeader();
  drawList();
  composer.open(id);
  if (S.anon) wsSend({ type: 'watch', room_id: id });
  // Непрочитанного больше страницы — открываем с места, где остановились
  const from = jump || (r.unread > PAGE - 10 && r.last_read);
  const page = await api('GET', from ? `${url(id)}?around=${from}&limit=${PAGE}` : `${url(id)}?latest=1&limit=${PAGE}`);
  if (ticket !== opening) return; // пока грузили, открыли другой чат
  setPage(page);
  const target = jump ? nodes.get(jump) : list.querySelector('.unread');
  if (target) { stick = false; target.scrollIntoView({ block: jump ? 'center' : 'start' }); if (jump) flash(target); } else scrollEnd();
  onScroll();
  await loadPins();
});

function setPage(page) {
  msgs = page.messages; nodes = new Map();
  older = page.has_more; newer = !!page.has_newer;
  list.replaceChildren(...msgs.map(node), ...(outbox.get(S.current) || []).map(node));
  decorate();
}

const act = {
  reply: (m) => composer.reply(m), menu: messageMenu, jump: (id) => jumpTo(id), update: (m) => replace(m),
  retry: (m) => deliver(m), cancel: (m) => cancel(m),
};

function node(m) {
  const el = renderMessage(m, act);
  el.classList.toggle('sel', selected.has(m.id));
  nodes.set(m.id, el);
  return el;
}

function redraw(m) { const old = nodes.get(m.id); if (old) { old.replaceWith(node(m)); decorate(); } }

/** Заголовки дней, «Новые сообщения» и склейка сообщений одного автора. */
export function redrawAll() { for (const m of msgs) nodes.get(m.id)?.replaceWith(node(m)); decorate(); }
function decorate() {
  list.querySelectorAll('.day, .unread').forEach((x) => x.remove());
  let prev = null, marked = false;
  for (const m of [...msgs, ...(outbox.get(S.current) || [])]) {
    const el = nodes.get(m.id), at = parseTime(m.created_at);
    if (!el) continue;
    const newDay = !prev || !sameDay(parseTime(prev.created_at), at);
    const first = !marked && readLine != null && !m.pending && m.id > readLine && m.sender !== S.me;
    if (newDay) el.before(h('div', { class: 'day' }, dayName(at)));
    if (first) { marked = true; el.before(h('div', { class: 'unread' }, 'Новые сообщения')); }
    el.classList.toggle('first', newDay || first || prev.sender !== m.sender || at - parseTime(prev.created_at) > 3e5);
    prev = m;
  }
}

// Прокрутка

function scrollEnd() { feed.scrollTop = feed.scrollHeight; }
new ResizeObserver(() => { if (stick) scrollEnd(); }).observe(list);
new ResizeObserver(() => { if (stick) scrollEnd(); }).observe(feed);

async function toEnd() {
  if (newer) setPage(await api('GET', `${url(S.current)}?latest=1&limit=${PAGE}`));
  stick = true;
  scrollEnd();
  onScroll();
}

async function load(dir) {
  if (busy || !msgs.length) return;
  busy = true;
  const ticket = opening, id = S.current;
  try {
    if (dir === 'older') {
      const page = await api('GET', `${url(id)}?before=${msgs[0].id}&limit=${PAGE}`);
      if (ticket !== opening) return;
      const height = feed.scrollHeight, top = feed.scrollTop;
      older = page.has_more;
      msgs = [...page.messages, ...msgs];
      list.prepend(...page.messages.map(node));
      decorate();
      feed.scrollTop = top + feed.scrollHeight - height; // то, что читали, остаётся на месте
    } else {
      const page = await api('GET', `${url(id)}?after=${msgs.at(-1).id}&limit=${PAGE}`);
      if (ticket !== opening) return;
      newer = page.next_cursor != null;
      page.messages.forEach(insert);
      decorate();
    }
  } catch { /* связь вернётся — прокрутка попробует снова */ } finally { busy = false; }
}

function onScroll() {
  const left = feed.scrollHeight - feed.scrollTop - feed.clientHeight;
  stick = left < 40 && !newer;
  jumpBtn.hidden = left < 300 && !newer;
  if (feed.scrollTop < 400 && older) load('older');
  if (left < 400 && newer) load('newer');
  markRead();
}
feed.addEventListener('scroll', onScroll, { passive: true });
document.addEventListener('visibilitychange', markRead);
addEventListener('focus', markRead);

export const isReading = () => document.visibilityState === 'visible' && document.hasFocus();
let readSent = 0;
function markRead() {
  const r = room(), last = msgs.at(-1);
  if (!r || S.anon || !last || !stick || !isReading() || !r.unread && (r.last_read || 0) >= last.id) return;
  r.unread = 0; r.last_read = last.id;
  drawList();
  const sent = ++readSent;
  setTimeout(() => { if (sent === readSent) api('POST', `/rooms/${r.id}/read`, { message_id: last.id }).catch(() => {}); }, 250);
}

function flash(el) { el.classList.remove('flash'); void el.offsetWidth; el.classList.add('flash'); }

const jumpTo = guard(async (id) => {
  if (!nodes.has(id)) {
    const page = await api('GET', `${url(S.current)}?around=${id}&limit=${PAGE}`);
    if (!page.messages.some((m) => m.id === id)) return toast('Сообщение удалено');
    setPage(page);
  }
  stick = false;
  nodes.get(id).scrollIntoView({ block: 'center' });
  flash(nodes.get(id));
});

// События сервера

function insert(m) {
  const box = outbox.get(m.room_id), mine = m.client_msg_id && box?.find((x) => x.client_msg_id === m.client_msg_id);
  if (mine) drop(mine);
  if (m.room_id !== S.current || nodes.has(m.id)) return;
  let i = msgs.length; // ответ на отправку и событие могут прийти не по порядку
  while (i && msgs[i - 1].id > m.id) i--;
  const before = msgs[i] ? nodes.get(msgs[i].id) : nodes.get((box || [])[0]?.id);
  msgs.splice(i, 0, m);
  if (before) before.before(node(m)); else list.append(node(m));
}

export function onMessage(m) {
  if (m.room_id !== S.current || newer) { if (m.room_id !== S.current) insert(m); return; }
  if (m.sender !== S.me && !stick && readLine == null) readLine = m.id - 1;
  insert(m);
  decorate();
  if (m.sender === S.me) { stick = true; readLine = null; decorate(); }
  if (stick) scrollEnd();
  onScroll();
}

const find = (id) => msgs.find((m) => m.id === id);
export function onEdited(e) { const m = e.room_id === S.current && find(e.id); if (m) { m.body = e.body; m.edited = true; redraw(m); } }
export function onDeleted(e) {
  if (e.room_id !== S.current) return;
  msgs = msgs.filter((m) => m.id !== e.id);
  nodes.get(e.id)?.remove(); nodes.delete(e.id);
  for (const m of msgs) if (m.reply_to?.id === e.id) { m.reply_to = null; redraw(m); }
  if (selected.delete(e.id)) drawHeader();
  decorate();
  if (pins.some((p) => p.id === e.id)) loadPins();
}
function replace(m) {
  const old = find(m.id);
  if (!old) return;
  if (m.poll && !m.poll.mine) m.poll.mine = old.poll?.mine || [];
  const pinChanged = old.pinned !== m.pinned;
  Object.assign(old, m);
  redraw(old);
  if (pinChanged) loadPins();
}
export function onUpdated(m) { if (m.room_id === S.current) replace(m); }

/** Связь восстановилась: дочитываем пропущенное, в том числе правки и удаления. */
export const catchUp = guard(async (first) => {
  if (S.current == null) return;
  if (S.anon) wsSend({ type: 'watch', room_id: S.current });
  if (first || !stick) return load('newer'); // чат мог открыться раньше, чем поднялось соединение
  const ticket = opening, page = await api('GET', `${url(S.current)}?latest=1&limit=${PAGE}`);
  if (ticket !== opening) return;
  setPage(page);
  scrollEnd();
  onScroll();
});

// Шапка

export function drawHeader() {
  const r = room();
  if (!r) return;
  if (selected.size) {
    const all = chosen(), own = all.every((m) => m.sender === S.me);
    return header.replaceChildren(iconBtn('close', 'Снять выделение', clearSelection), h('span', { class: 'name' }, plural(selected.size, 'сообщение', 'сообщения', 'сообщений')),
      iconBtn('copy', 'Копировать', () => { copy(all.map((m) => m.body).filter(Boolean).join('\n\n')); clearSelection(); }),
      iconBtn('forward', 'Переслать', () => forward(all)), own && iconBtn('trash', 'Удалить', () => remove(all)) || '');
  }
  const typing = S.typing.get(r.id);
  header.replaceChildren(iconBtn('back', 'К списку чатов', () => closeChat(), 'narrow'),
    h('button', { type: 'button', class: 'title', onclick: () => openRoomInfo(r), title: 'О чате' }, avatar(r, 'small'), h('span', { class: 'name' }, title(r)),
      r.peer_online && h('span', { class: 'dot', role: 'img', 'aria-label': 'В сети', title: 'В сети' }), typing && h('span', { class: 'typing' }, 'печатает…'),
      !r.is_dialog && !r.is_direct && !r.pending_invite && h('span', { class: 'id' }, h('i', {}, 'ID'), r.code)),
    iconBtn('search', 'Найти в чате', () => searchIn(r)),
    iconBtn('more', 'Ещё', (e) => menuAt(e.currentTarget, [['user', 'О чате', () => openRoomInfo(r)], ['select', 'Выбрать сообщения', () => selectMode()],
      ['clock', 'Отложенные', () => openScheduled(r)]])));
  pane.querySelector('.desk')?.classList.toggle('dialog', r.is_dialog);
  drawNotice(r);
  composer.enable(!r.pending_invite);
}

function drawNotice(r) {
  const by = r.dialog_proposed_by, answer = (action) => guard(async () => {
    const out = await api('POST', `/rooms/${r.id}/dialog`, { action });
    if (out.deleted) { S.rooms.delete(r.id); closeChat(); } else { S.rooms.set(r.id, { ...r, ...out }); drawHeader(); }
    drawList();
  });
  notice.hidden = !by;
  if (!by) return;
  const mine = by === S.me, who = nameOf(by, r) === by ? by : `${nameOf(by, r)} (${by})`;
  const text = r.pending_invite ? (mine ? `Приглашение отправлено. ${nameOf(r.peer, r)} увидит его в списке чатов` : `${who} хочет написать вам`)
    : mine ? 'Вы предложили перейти в диалог' : `${who} предлагает перейти в диалог`;
  notice.replaceChildren(h('span', {}, text), btn(mine ? 'Отменить' : 'Отклонить', answer('decline')), mine ? '' : btn('Принять', answer('accept'), 'primary'));
}

const loadPins = guard(async () => {
  const ticket = opening, { messages } = await api('GET', `/rooms/${S.current}/pins`);
  if (ticket !== opening) return;
  pins = messages; pinAt = 0;
  drawPins();
});
function drawPins() {
  const p = pins[pinAt];
  pinBar.hidden = !p;
  if (p) pinBar.replaceChildren(icon('pin'), h('span', {}, p.body.replaceAll('```', '').replace(/\s+/g, ' ') || p.attachments[0]?.name || ''), pins.length > 1 ? h('small', {}, `${pinAt + 1} из ${pins.length}`) : '');
}
pinBar.addEventListener('click', () => { jumpTo(pins[pinAt].id); pinAt = (pinAt + 1) % pins.length; drawPins(); });

// Действия с сообщениями

const chosen = () => msgs.filter((m) => selected.has(m.id));
let selecting = false;
function selectMode(m) { selecting = true; pane.classList.add('selecting'); if (m) toggle(m); else toast('Нажмите на нужные сообщения'); }
export function clearSelection() {
  if (!selecting) return false;
  selecting = false; anchor = null;
  pane.classList.remove('selecting');
  for (const id of selected) nodes.get(id)?.classList.remove('sel');
  selected.clear();
  drawHeader();
  return true;
}
function toggle(m, range) {
  const [from, to] = [msgs.indexOf(range && anchor || m), msgs.indexOf(m)].sort((a, b) => a - b);
  const ids = msgs.slice(from, to + 1).map((x) => x.id);
  for (const id of ids) { if (!range && selected.has(id)) selected.delete(id); else selected.add(id); nodes.get(id).classList.toggle('sel', selected.has(id)); }
  anchor = m;
  if (selected.size) drawHeader(); else clearSelection();
}

const forward = (all) => chooseRoom('Переслать', guard(async (target) => {
  const ids = all.map((m) => m.id);
  clearSelection();
  await api('POST', '/messages/forward', { ids, room_id: target.id });
  openChat(target.id);
}));

const remove = guard(async (all) => {
  if (!await confirm(all.length > 1 ? `Удалить ${plural(all.length, 'сообщение', 'сообщения', 'сообщений')} у всех?` : 'Удалить сообщение у всех?')) return;
  clearSelection();
  for (const m of all) { await api('POST', `/messages/${m.id}/delete`); onDeleted({ room_id: m.room_id, id: m.id }); }
});

function saveFiles(m) {
  const a = m.attachments;
  const href = a.length > 1 ? `/api/messages/${m.id}/album.zip` : mediaUrl(m.room_id, a[0], '?download=1');
  h('a', { href, download: '' }).click();
}

function messageMenu(m, x, y) {
  const own = m.sender === S.me, r = room(), n = m.attachments.filter((a) => !a.missing).length;
  const gif = !S.anon && m.attachments.find((a) => ['gif', 'video'].includes(a.kind) && a.size < 20 * 2 ** 20);
  menu(x, y, [
    !r.pending_invite && ['reply', 'Ответить', () => composer.reply(m)],
    own && !m.poll && ['edit', 'Изменить', () => composer.edit(m)],
    m.body && ['copy', 'Копировать', () => copy(m.body)],
    n > 0 && ['save', n > 1 ? 'Сохранить альбом' : 'Сохранить', () => saveFiles(m)],
    gif && ['gif', 'Добавить в мои GIF', guard(async () => { await api('POST', '/gifs', { message_id: m.id, file: gif.file }); toast('Добавлено в «Мои GIF»'); })],
    ['forward', 'Переслать', () => forward([m])],
    canPin(r) && ['pin', m.pinned ? 'Открепить' : 'Закрепить', guard(() => api('POST', `/messages/${m.id}/pin`, { pinned: !m.pinned }))],
    own && m.poll && !m.poll.closed && ['poll', 'Закрыть опрос', guard(async () => replace(await api('POST', `/messages/${m.id}/close-poll`)))],
    ['select', 'Выбрать', () => selectMode(m)],
    own && ['trash', 'Удалить', () => remove([m]), 'danger'],
  ]);
}

const msgOf = (target) => { const el = target.closest?.('.msg:not(.pending)'); return el && find(+el.dataset.id); };
list.addEventListener('contextmenu', (e) => {
  const m = msgOf(e.target);
  if (!m || (e.target.closest('a') && !e.target.closest('.file')) || String(getSelection())) return; // у ссылки и выделенного текста — меню браузера
  e.preventDefault();
  if (e.pointerType !== 'touch') messageMenu(m, e.clientX, e.clientY);
});
list.addEventListener('click', (e) => {
  const m = msgOf(e.target);
  if (!m || (!selecting && !e.shiftKey)) return;
  e.preventDefault(); e.stopPropagation();
  getSelection().removeAllRanges();
  if (!selecting) selectMode(m); else toggle(m, e.shiftKey);
}, true);
list.addEventListener('dblclick', (e) => { const m = msgOf(e.target); if (m && !selecting && !e.target.closest('.text, button, a, audio, video')) composer.reply(m); });
gestures(list, {
  pick: (t) => t.closest('.msg:not(.pending)'),
  hold: (el, x, y) => { const m = find(+el.dataset.id); if (m && !selecting) messageMenu(m, x, y); },
  tap2: (el) => { const m = find(+el.dataset.id); if (m && !selecting) composer.reply(m); },
  swipe: { left: (el) => { const m = find(+el.dataset.id); if (m) composer.reply(m); } },
});

export function editLast() { const m = msgs.findLast((x) => x.sender === S.me && !x.poll); if (m) composer.edit(m); }

// Отправка

let localId = -1;
/** Показать сразу, отправлять в фоне. draft: {body, files, as_file, voice, reply, gif, poll} */
export function submit(draft) {
  const id = S.current;
  const m = {
    id: localId--, room_id: id, sender: S.me, body: draft.poll ? draft.poll.question : draft.body || (draft.gif ? 'GIF' : ''), created_at: new Date().toISOString(),
    client_msg_id: Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join(''),
    reply_to: draft.reply ? { id: draft.reply.id, sender: draft.reply.sender, body: draft.reply.body.slice(0, 60) } : null,
    attachments: (draft.files || []).map((f) => localFile(f, draft)), pending: true, draft, done: [],
  };
  outbox.set(id, [...(outbox.get(id) || []), m]);
  list.append(node(m));
  readLine = null;
  decorate();
  if (newer) toEnd(); else { stick = true; scrollEnd(); }
  deliver(m);
}

function localFile(f, d) {
  const kind = d.voice ? 'voice' : d.as_file ? 'file' : f.type.startsWith('image/') ? 'image' : f.type.startsWith('video/') ? 'video' : 'file';
  return { file: f.name, name: f.name, mime: f.type || 'application/octet-stream', size: f.size, kind, local: URL.createObjectURL(f), ...d.voice };
}

/** Габариты видео: сервер их сам не узнает, а ленте они нужны до загрузки файла. */
const videoSize = (a) => new Promise((done) => {
  const v = document.createElement('video');
  const end = () => done(v.videoWidth ? { w: v.videoWidth, h: v.videoHeight } : {});
  v.onloadedmetadata = v.onerror = end;
  setTimeout(end, 3000);
  v.preload = 'metadata'; v.muted = true; v.src = a.local;
});

function drop(m) {
  outbox.set(m.room_id, (outbox.get(m.room_id) || []).filter((x) => x !== m));
  if (m.room_id === S.current) { nodes.get(m.id)?.remove(); nodes.delete(m.id); }
  m.attachments.forEach((a) => URL.revokeObjectURL(a.local));
}
function cancel(m) { m.abort?.abort(); drop(m); decorate(); }

async function deliver(m) {
  const d = m.draft, files = d.files || [], total = files.reduce((s, f) => s + f.size, 0) || 1;
  m.failed = null; m.abort = new AbortController();
  if (nodes.has(m.id)) redraw(m);
  try {
    let before = m.done.reduce((s, _, i) => s + files[i].size, 0);
    for (const f of files.slice(m.done.length)) { // повтор не загружает заново то, что уже ушло
      const a = m.attachments[m.done.length], size = a.kind === 'video' ? await videoSize(a) : {};
      const meta = await upload(m.room_id, f, { as_file: !!d.as_file, ...d.voice, ...size }, (p) => {
        m.progress = (before + p * f.size) / total;
        const bar = nodes.get(m.id)?.querySelector('progress');
        if (bar) bar.value = m.progress;
      }, m.abort.signal);
      m.done.push(meta.file);
      before += f.size;
    }
    const out = await api('POST', '/messages', {
      room_id: m.room_id, body: d.body || '', client_msg_id: m.client_msg_id, attachments: m.done,
      reply_to: d.reply?.id, gif: d.gif, poll: d.poll, send_at: d.send_at,
    });
    if (out.scheduled) { drop(m); decorate(); return toast('Сообщение отложено'); }
    onMessage(out); // событие могло прийти раньше — тогда это уже ничего не изменит
  } catch (e) {
    if (e.name === 'AbortError') return;
    m.failed = e.code ? e.message : 'Не отправлено';
    if (nodes.has(m.id)) redraw(m); else toast('Сообщение не отправлено');
  }
}
addEventListener('beforeunload', (e) => { if ([...outbox.values()].some((x) => x.length)) e.preventDefault(); });

// Перетаскивание файлов
pane.addEventListener('dragover', (e) => { if (e.dataTransfer.types.includes('Files') && room()) { e.preventDefault(); pane.classList.add('drop'); } });
pane.addEventListener('dragleave', (e) => { if (!pane.contains(e.relatedTarget)) pane.classList.remove('drop'); });
pane.addEventListener('drop', (e) => { pane.classList.remove('drop'); if (e.dataTransfer.files.length && room()) { e.preventDefault(); composer.attach([...e.dataTransfer.files]); } });
