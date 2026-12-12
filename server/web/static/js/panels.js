// Окна: о чате, настройки, новый чат, пересылка, опрос, «Мои GIF», отложенные.
import { closeChat, drawHeader, openChat } from './chat.js';
import { api } from './net.js';
import { cropAvatar } from './crop.js';
import { logout, setMyAvatar, setMyName, start } from './main.js';
import { drawList } from './sidebar.js';
import { S, avatar, face, nameOf, rememberGuest, sorted, title } from './store.js';
import { ask, btn, confirm, copy, dayName, guard, h, hm, icon, iconBtn, localInput, modal, parseTime, setTheme, toast } from './ui.js';

function put(view) { S.rooms.set(view.id, { ...S.rooms.get(view.id), ...view }); drawList(); if (view.id === S.current) drawHeader(); }

// Новый чат

export const enter = (view) => { put(view); if (S.anon) rememberGuest(view.id); openChat(view.id); };
const field = (label, hint, input) => h('label', { class: 'field-row' }, h('span', {}, label, h('small', {}, hint)), input);

/** Вход и регистрация. why — зачем понадобился аккаунт, then — что сделать после входа. */
export function openLogin(why, then) {
  let registering = false;
  const login = h('input', { name: 'username', required: true, autocomplete: 'username', autocapitalize: 'none', maxlength: '32' });
  const password = h('input', { name: 'password', type: 'password', required: true, autocomplete: 'current-password' });
  const go = h('button', { class: 'btn primary' }, 'Войти');
  const swap = btn('Создать аккаунт', () => {
    registering = !registering;
    d.querySelector('h2').textContent = registering ? 'Новый аккаунт' : 'Вход';
    go.textContent = registering ? 'Создать аккаунт' : 'Войти';
    swap.textContent = registering ? 'У меня есть аккаунт' : 'Создать аккаунт';
    password.autocomplete = registering ? 'new-password' : 'current-password';
    login.focus();
  }, 'plain');
  const d = modal('Вход', h('form', { class: 'login', onsubmit: guard(async (e) => {
    e.preventDefault();
    go.disabled = true;
    try { await api('POST', registering ? '/auth/register' : '/auth/login', { username: login.value.trim(), password: password.value, web: true }); } finally { go.disabled = false; }
    d.close();
    await start();
    await then?.();
  }) }, why && h('p', {}, why), field('Логин', '3–32 символа', login), field('Пароль', 'от 4 символов', password),
  h('small', {}, 'Почта и телефон не нужны. Восстановить забытый пароль не получится.'), go, swap));
  login.focus();
}

export const newRoom = () => (S.anon ? openLogin('Чтобы создать комнату, нужен аккаунт.', newRoom) : ask('Новая комната', { label: 'Название', button: 'Создать', maxlength: '64' }, async (name) => enter(await api('POST', '/rooms', { name }))));

/** Что стоит знать гостю: один раз за сеанс. */
export function warnGuest() {
  if (sessionStorage.getItem('warned')) return;
  sessionStorage.setItem('warned', '1');
  const d = modal('Вы зашли без аккаунта', h('p', {}, `В чате вас зовут ${S.me}.`),
    h('p', {}, 'Вас всё равно могут узнать по манере письма или по тому, что вы расскажете о себе. IP-адрес виден серверу.'),
    btn('Понятно', () => d.close(), 'primary'));
}

/** Выбор чата с фильтром (пересылка). */
export function chooseRoom(name, done) {
  const box = h('div', { class: 'rooms' });
  const q = h('input', { type: 'search', placeholder: 'Найти чат', 'aria-label': 'Найти чат', oninput: () => draw() });
  const draw = () => box.replaceChildren(...sorted().filter((r) => !r.pending_invite && title(r).toLowerCase().includes(q.value.toLowerCase()))
    .map((r) => h('button', { type: 'button', class: 'row', onclick: () => { d.close(); done(r); } }, avatar(r), h('span', { class: 'name' }, title(r)))));
  q.addEventListener('keydown', (e) => { if (e.key === 'Enter') box.querySelector('button')?.click(); });
  const d = modal(name, q, box);
  draw();
}

// О чате

const toggle = (label, hint, checked, change) => {
  const box = h('input', { type: 'checkbox', checked, onchange: guard(async () => { try { await change(box.checked); } catch (e) { box.checked = !box.checked; throw e; } }) });
  return h('label', { class: 'check' }, box, h('span', {}, label, hint && h('small', {}, hint)));
};

export const openRoomInfo = guard(async (r) => {
  const box = h('div', { class: 'info' });
  let full = await api('GET', '/rooms/' + r.id);
  const apply = (view) => { put(view); return reload(); };
  const reload = async () => { full = await api('GET', '/rooms/' + r.id); put(full); draw(); };
  const call = (method, path, body) => guard(async () => apply(await api(method, `/rooms/${r.id}${path}`, body)));

  function draw() {
    const owner = full.role === 'godfather' && !S.anon, v = full, canAvatar = !S.anon && (v.is_dialog || owner);
    const photo = () => cropAvatar(async (form) => apply(await api('PUT', `/rooms/${r.id}/avatar`, form)));
    const rename = v.is_dialog ? () => ask('Название чата', { label: v.peer, value: v.title === nameOf(v.peer, v) ? '' : v.title, required: false }, async (t) => apply(await api('PATCH', `/rooms/${r.id}/me`, { title: t })))
      : owner && !v.is_direct ? () => ask('Название', { value: v.name || '', maxlength: '64' }, async (name) => apply(await api('PATCH', '/rooms/' + r.id, { name }))) : null;
    const link = `${location.origin}/room/${v.code}`;
    box.replaceChildren(...[
      h('div', { class: 'head' }, avatar(v, 'big'), h('div', {}, h('b', {}, title(v)), (v.is_dialog || v.pending_invite) && title(v) !== v.peer && h('small', {}, 'Логин: ' + v.peer), h('div', { class: 'links' },
        rename && btn('Переименовать', rename, 'plain'), canAvatar && btn(v.own_avatar ? 'Сменить картинку' : 'Поставить картинку', photo, 'plain'),
        canAvatar && v.own_avatar && btn('Убрать картинку', call('DELETE', '/avatar'), 'plain')),
        v.is_dialog && h('small', {}, 'Название и картинку видите только вы'))),
      !v.is_dialog && !v.is_direct && !v.pending_invite && h('div', { class: 'code' }, h('span', {}, v.code), btn('Код', () => copy(v.code, 'Код скопирован')), btn('Ссылка', () => copy(link, 'Ссылка скопирована'))),
      owner && !v.is_dialog && !v.is_direct && !v.pending_invite && toggle('Вход по коду', 'Если выключить, новые люди не войдут', v.is_open, async (is_open) => apply(await api('PATCH', '/rooms/' + r.id, { is_open }))),
      !v.is_direct && !v.is_dialog && h('section', {}, h('h3', {}, 'Участники'), v.member_list.map((m) => h('div', { class: 'member' }, face(m.login, v.avatars[m.login], 'small', nameOf(m.login, v)), h('span', { class: 'grow' }, nameOf(m.login, v), v.names[m.login] && h('small', {}, ' ' + m.login), m.login === S.me && h('small', {}, ' вы'), m.role === 'invited' && h('small', {}, ' приглашён')),
        owner && m.login !== S.me && !v.pending_invite && iconBtn('close', 'Убрать ' + m.login, guard(async () => { if (await confirm(`Убрать ${m.login} из комнаты?`, 'Убрать')) await call('DELETE', '/members/' + encodeURIComponent(m.login))(); })))),
      owner && !v.pending_invite && btn('Добавить участника', () => ask('Добавить участника', { label: 'Логин', button: 'Добавить' }, async (login) => apply(await api('POST', `/rooms/${r.id}/members`, { login }))))),
      !S.anon && !v.is_dialog && !v.is_direct && v.members === 2 && !v.dialog_proposed_by && btn('Предложить диалог', call('POST', '/dialog', { action: 'propose' })),
      v.is_dialog && btn('Сделать обычной комнатой', call('POST', '/dialog', { action: 'disable' })),
      owner && !v.is_direct && btn('Удалить чат', guard(async () => {
        if (!await confirm('Удалить чат? Переписка пропадёт у всех')) return;
        await api('DELETE', '/rooms/' + r.id); d.close(); gone(r.id);
      }), 'danger'),
      !owner && btn(S.anon ? 'Убрать из списка' : 'Выйти из чата', guard(async () => {
        if (!await confirm('Выйти из чата?', 'Выйти')) return;
        if (S.anon) rememberGuest(r.id, false); else await api('POST', `/rooms/${r.id}/leave`);
        d.close(); gone(r.id);
      }), 'danger'),
    ].filter(Boolean));
  }
  const d = modal('О чате', box);
  put(full);
  draw();
});

export function gone(id) { S.rooms.delete(id); if (S.current === id) closeChat(); drawList(); }

// Настройки

function openPassword() {
  const input = (autocomplete) => h('input', { type: 'password', required: true, autocomplete });
  const current = input('current-password'), fresh = input('new-password'), again = input('new-password');
  const go = h('button', { class: 'btn primary' }, 'Сменить пароль');
  const d = modal('Смена пароля', h('form', { class: 'login', onsubmit: guard(async (e) => {
    e.preventDefault();
    if (fresh.value !== again.value) { again.select(); throw Object.assign(new Error('Новые пароли не совпадают'), { code: 'mismatch' }); }
    go.disabled = true;
    try { await api('POST', '/me/password', { current: current.value, new: fresh.value }); } finally { go.disabled = false; }
    d.close();
    toast('Пароль изменён');
  }) }, h('input', { hidden: true, autocomplete: 'username', value: S.me }), // чтобы менеджер паролей обновил нужную запись
  field('Текущий пароль', '', current), field('Новый пароль', 'от 4 символов', fresh), field('Новый пароль ещё раз', '', again),
  h('small', {}, 'На других устройствах нужно будет войти заново. Восстановить забытый пароль не получится.'), go));
  current.focus();
}

const logoutOthers = guard(async () => {
  if (!await confirm('Выйти на других устройствах?', 'Выйти', 'Здесь вы останетесь в аккаунте, на остальных нужно будет войти заново.')) return;
  await api('POST', '/auth/logout-others');
  toast('На других устройствах вы вышли');
});

export const openSettings = guard(async () => {
  const me = S.anon ? null : await api('GET', '/me'), now = localStorage.getItem('theme') || 'system';
  const theme = (v, label) => h('label', { class: 'seg' }, h('input', { type: 'radio', name: 'theme', value: v, checked: now === v, onchange: () => setTheme(v) }), h('span', {}, label));
  const profile = h('div', { class: 'head' });
  const drawProfile = () => {
    if (!me) return profile.replaceChildren(face(S.me, 0, 'big'), h('b', {}, S.me));
    const rename = () => ask('Имя', { label: S.me, value: S.name || '', maxlength: '32', required: false }, async (name) => { setMyName((await api('PATCH', '/me', { name })).name); drawProfile(); });
    const change = (file) => cropAvatar(async (form) => { setMyAvatar((await api('PUT', '/me/avatar', form)).avatar_rev); drawProfile(); }, file);
    const pick = h('button', { type: 'button', class: 'photo', title: 'Выбрать фото', 'aria-label': 'Выбрать фото', onclick: () => change() }, face(S.me, S.avatar, 'big', S.name || S.me), icon('camera'));
    profile.ondragover = (e) => e.preventDefault();
    profile.ondrop = (e) => { e.preventDefault(); if (e.dataTransfer.files[0]) change(e.dataTransfer.files[0]); };
    profile.replaceChildren(pick, h('div', {}, h('b', {}, S.name || S.me), S.name && h('small', {}, 'Логин: ' + S.me), h('div', { class: 'links' }, btn(S.name ? 'Сменить имя' : 'Задать имя', rename, 'plain'), btn(S.avatar ? 'Сменить фото' : 'Поставить фото', () => change(), 'plain'),
      S.avatar > 0 && btn('Убрать', guard(async () => { setMyAvatar((await api('DELETE', '/me/avatar')).avatar_rev); drawProfile(); }), 'plain'))));
  };
  drawProfile();
  const d = modal('Настройки', h('div', { class: 'info' },
    profile,
    h('fieldset', { class: 'segs' }, h('legend', {}, 'Тема'), theme('system', 'Системная'), theme('light', 'Светлая'), theme('dark', 'Тёмная')),
    'Notification' in window && toggle('Уведомления', 'Когда вы в другой вкладке или программе', localStorage.getItem('notify') === '1' && Notification.permission === 'granted', async (on) => {
      if (on && await Notification.requestPermission() !== 'granted') throw Object.assign(new Error('Разрешите уведомления в настройках браузера'), { code: 'denied' });
      localStorage.setItem('notify', on ? '1' : '0');
    }),
    me && toggle('Отметки о прочтении', 'Собеседник в диалоге видит, что вы прочитали сообщение', me.share_read, (share_read) => api('PATCH', '/me', { share_read })),
    me && toggle('Показывать, когда я в сети', 'Только собеседникам в диалогах', me.share_online, (share_online) => api('PATCH', '/me', { share_online })),
    S.anon ? btn('Войти в аккаунт', () => { d.close(); openLogin(); }, 'primary') : [btn('Сменить пароль', openPassword), btn('Выйти на других устройствах', logoutOthers), btn('Выйти из аккаунта', guard(logout))]));
});

// Опрос, GIF, отложенные

export function openPoll(done) {
  const question = h('input', { placeholder: 'Вопрос', 'aria-label': 'Вопрос', required: true, maxlength: '300' });
  const options = h('div', { class: 'options' });
  const add = () => { const n = options.children.length + 1; if (n <= 10) options.append(h('input', { placeholder: 'Вариант ' + n, 'aria-label': 'Вариант ' + n, maxlength: '100', required: n <= 2 })); };
  options.addEventListener('input', () => { if (options.lastChild.value) add(); }); // новое поле появляется само
  add(); add();
  const multiple = h('input', { type: 'checkbox' });
  const d = modal('Опрос', h('form', { onsubmit: (e) => {
    e.preventDefault();
    done({ question: question.value.trim(), options: [...options.children].map((x) => x.value.trim()).filter(Boolean), multiple: multiple.checked });
    d.close();
  } }, question, options, h('label', { class: 'check' }, multiple, h('span', {}, 'Можно выбрать несколько')), h('div', { class: 'actions' }, h('button', { class: 'btn primary' }, 'Отправить'))));
  question.focus();
}

export const openGifs = guard(async (done) => {
  const grid = h('div', { class: 'gifs' });
  const file = h('input', { type: 'file', accept: 'image/gif,video/mp4,video/webm', hidden: true, onchange: guard(async () => {
    const f = new FormData(); f.append('file', file.files[0]); await api('POST', '/gifs/upload', f); await load();
  }) });
  const load = async () => {
    const { gifs } = await api('GET', '/gifs');
    grid.replaceChildren(...(gifs.length ? gifs.map((g) => h('div', { class: 'gif' }, h('button', { type: 'button', 'aria-label': 'Отправить ' + g.name, onclick: () => { d.close(); done(g.id); } },
      g.mime.startsWith('video/') ? h('video', { src: `/api/gifs/${g.id}/file`, muted: true, autoplay: true, loop: true, playsInline: true }) : h('img', { src: `/api/gifs/${g.id}/file`, alt: g.name, loading: 'lazy' })),
    iconBtn('close', 'Удалить из моих GIF', guard(async () => { await api('DELETE', '/gifs/' + g.id); await load(); })))) : [h('p', { class: 'muted' }, 'Пока пусто. Загрузите GIF с устройства или добавьте из переписки через меню сообщения.')]));
  };
  const d = modal('Мои GIF', grid, file, h('div', { class: 'actions' }, btn('Загрузить', () => file.click())));
  await load();
});

export function pickTime(name, value, done) {
  const soon = new Date(Date.now() + 36e5);
  ask(name, { type: 'datetime-local', value: localInput(value || soon), min: localInput(new Date()), button: 'Готово' }, async (v) => {
    const at = new Date(v);
    if (at <= new Date()) throw Object.assign(new Error('Это время уже прошло'), { code: 'bad_time' });
    await done(at.toISOString());
  });
}

export const openScheduled = guard(async (r) => {
  const box = h('div', { class: 'info' });
  const load = async () => {
    const { scheduled } = await api('GET', `/rooms/${r.id}/scheduled`);
    const patch = (s, body) => api('PATCH', '/scheduled/' + s.id, body).then(load);
    box.replaceChildren(...(scheduled.length ? scheduled.map((s) => { const at = parseTime(s.send_at); return h('div', { class: 'sched' },
      h('div', {}, h('small', {}, `${dayName(at)}, ${hm(at)}`), h('span', {}, s.poll ? 'Опрос' : s.body || (s.attachments ? 'Вложение' : ''))),
      iconBtn('clock', 'Изменить время', () => pickTime('Время отправки', at, (send_at) => patch(s, { send_at }))),
      !s.poll && iconBtn('edit', 'Изменить текст', () => ask('Текст сообщения', { value: s.body }, (body) => patch(s, { body }))),
      iconBtn('trash', 'Отменить отправку', guard(async () => { await api('DELETE', '/scheduled/' + s.id); await load(); }))); })
      : [h('p', { class: 'muted' }, 'Отложенных сообщений нет.')]));
  };
  await load();
  modal('Отложенные', box);
});
