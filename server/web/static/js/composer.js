// Поле ввода: текст, ответ и правка, вложения, голосовые, отложенная отправка.
import { editLast, submit } from './chat.js';
import { api, send as wsSend } from './net.js';
import { openGifs, openPoll, pickTime } from './panels.js';
import { S, nameOf, room } from './store.js';
import { bytes, duration, guard, h, icon, iconBtn, isTouch, menu, menuAt, modal, toast } from './ui.js';

let roomId = null, replyTo = null, editing = null, typingAt = 0, enabled = true;
const input = h('textarea', { rows: '1', placeholder: 'Сообщение…', 'aria-label': 'Сообщение', maxlength: '100000' });
const strip = h('div', { class: 'strip', hidden: true });
const clip = iconBtn('clip', 'Прикрепить', (e) => attachMenu(e.currentTarget), 'clip');
const main = iconBtn('mic', 'Голосовое сообщение', () => {}, 'go');
const line = h('div', { class: 'line' }, clip, input, main);
const el = h('footer', { class: 'composer' }, strip, line);
const draftKey = () => `draft:${S.me}:${roomId}`;

function refresh() {
  input.style.height = 'auto';
  input.style.height = input.scrollHeight + 4 + 'px'; // + рамка
  const text = !!input.value.trim() || editing;
  const name = editing ? 'check' : text ? 'send' : 'mic';
  if (main.dataset.name === name) return;
  main.dataset.name = name;
  main.replaceChildren(...(name === 'send' ? [h('span', {}, 'Отправить'), icon('send')] : [icon(name)]));
  main.title = editing ? 'Сохранить' : text ? 'Отправить. Правая кнопка: отправить позже' : 'Голосовое сообщение';
  main.setAttribute('aria-label', editing ? 'Сохранить' : text ? 'Отправить' : 'Голосовое сообщение');
}

function drawStrip() {
  const m = editing || replyTo;
  strip.hidden = !m;
  if (m) strip.replaceChildren(icon(editing ? 'edit' : 'reply'), h('span', {}, h('b', {}, editing ? 'Изменить сообщение' : nameOf(m.sender)),
    h('span', {}, m.body.split('\n')[0] || m.attachments?.[0]?.name || '')), iconBtn('close', 'Отменить', () => composer.cancel()));
}

function take() { // забрать текст и ответ, поле очистить
  const out = { body: input.value.trim(), reply: replyTo };
  input.value = ''; replyTo = null;
  localStorage.removeItem(draftKey());
  drawStrip(); refresh();
  return out;
}

const sendText = guard(async (extra = {}) => {
  if (!enabled || !input.value.trim()) return;
  if (editing) {
    const m = editing, body = input.value.trim();
    if (body !== m.body) await api('POST', `/messages/${m.id}/edit`, { body });
    return composer.cancel();
  }
  submit({ ...take(), ...extra });
});

export const composer = {
  el,
  open(id) {
    roomId = id; replyTo = editing = null;
    input.value = localStorage.getItem(draftKey()) || '';
    drawStrip(); refresh();
    if (!isTouch()) input.focus();
  },
  saveDraft() {
    if (roomId == null || editing) return;
    const v = input.value;
    if (v.trim()) localStorage.setItem(draftKey(), v); else localStorage.removeItem(draftKey());
  },
  enable(on) { enabled = on; input.placeholder = on ? 'Сообщение…' : 'Приглашение ещё не приняли'; for (const x of [input, clip, main]) x.disabled = !on; },
  reply(m) { if (!enabled) return; if (editing) this.cancel(); replyTo = m; drawStrip(); input.focus(); },
  edit(m) { this.saveDraft(); editing = m; replyTo = null; input.value = m.body; drawStrip(); refresh(); input.focus(); },
  /** Отменить правку или ответ; false — отменять было нечего. */
  cancel() {
    if (!editing && !replyTo) return false;
    if (editing) { editing = null; input.value = localStorage.getItem(draftKey()) || ''; }
    replyTo = null;
    drawStrip(); refresh();
    return true;
  },
  attach: (files) => preview(files),
  focus: () => input.focus(),
};

input.addEventListener('input', () => {
  refresh();
  if (room()?.is_dialog && Date.now() - typingAt > 2500 && input.value.trim()) { typingAt = Date.now(); wsSend({ type: 'typing', room_id: roomId }); }
});
input.addEventListener('keydown', (e) => {
  if (e.isComposing) return;
  if (e.key === 'Enter' && !e.shiftKey && !isTouch()) { e.preventDefault(); sendText(); }
  if (e.key === 'ArrowUp' && !input.value && !editing) { e.preventDefault(); editLast(); }
});
input.addEventListener('paste', (e) => { if (e.clipboardData.files.length) { e.preventDefault(); preview([...e.clipboardData.files]); } });
addEventListener('pagehide', () => composer.saveDraft());

const schedule = () => {
  if (!input.value.trim()) return toast('Сначала напишите сообщение');
  pickTime('Отправить позже', null, (send_at) => sendText({ send_at }));
};
main.addEventListener('contextmenu', (e) => { e.preventDefault(); if (input.value.trim() && !editing) menu(e.clientX, e.clientY, [['clock', 'Отправить позже', schedule]]); });

// Вложения

function pick(accept, as_file) {
  const f = h('input', { type: 'file', multiple: true, accept, onchange: () => preview([...f.files], as_file) });
  f.click();
}

function attachMenu(at) {
  menuAt(at, [
    ['image', 'Фото или видео', () => pick('image/*,video/*')], ['file', 'Файл', () => pick('', true)],
    !S.anon && ['gif', 'Мои GIF', () => openGifs((id) => submit({ gif: id, reply: take().reply }))],
    ['poll', 'Опрос', () => openPoll((poll) => submit({ poll }))],
    ['clock', 'Отправить позже', schedule],
  ]);
}

/** Окно перед отправкой: что уйдёт, подпись, сжимать ли. */
function preview(files, asFile = false) {
  if (!enabled) return;
  let all = files.filter((f) => f.size > 0);
  if (!all.length) return toast('Файл пустой');
  if (all.length > 10) { all = all.slice(0, 10); toast('За раз можно отправить до 10 файлов'); }
  const urls = [], grid = h('div', { class: 'attach' });
  const caption = h('textarea', { rows: '2', placeholder: 'Подпись', 'aria-label': 'Подпись' });
  caption.value = input.value;
  const raw = h('input', { type: 'checkbox', checked: asFile });
  const isPhoto = (f) => f.type.startsWith('image/');
  const draw = () => {
    if (!all.length) return d.close();
    grid.replaceChildren(...all.map((f) => {
      const thumb = isPhoto(f) ? h('img', { src: URL.createObjectURL(f), alt: '' }) : icon('file');
      if (thumb.src) urls.push(thumb.src);
      return h('div', { class: 'item' }, thumb, h('span', { class: 'tx' }, h('b', {}, f.name), h('small', {}, bytes(f.size))),
        iconBtn('close', 'Убрать ' + f.name, () => { all = all.filter((x) => x !== f); draw(); }));
    }));
  };
  const form = h('form', { onsubmit: (e) => {
    e.preventDefault();
    const { reply } = take();
    submit({ body: caption.value.trim(), files: all, as_file: raw.checked, reply });
    sent = true;
    d.close();
  } }, grid, all.some(isPhoto) && h('label', { class: 'check' }, raw, h('span', {}, 'Отправить как файл', h('small', {}, 'Без сжатия'))),
  caption, h('div', { class: 'actions' }, h('button', { class: 'btn primary' }, 'Отправить')));
  let sent = false;
  const d = modal('Отправить', form);
  d.addEventListener('close', () => { urls.forEach(URL.revokeObjectURL); if (!sent) { input.value = caption.value; refresh(); } });
  caption.addEventListener('keydown', (e) => { if (e.key === 'Enter' && !e.shiftKey && !isTouch()) { e.preventDefault(); form.requestSubmit(); } });
  draw();
  caption.focus();
}

// Голосовые

let rec = null;

async function startRecording() {
  if (!navigator.mediaDevices?.getUserMedia || !window.MediaRecorder) return toast('Этот браузер не умеет записывать звук');
  const me = rec = { wanted: true, levels: [] };
  let stream;
  try { stream = await navigator.mediaDevices.getUserMedia({ audio: true }); } catch { rec = null; return toast('Разрешите доступ к микрофону в браузере'); }
  if (!me.wanted) { rec = null; return stream.getTracks().forEach((t) => t.stop()); } // отпустили раньше, чем включился микрофон
  const type = ['audio/webm;codecs=opus', 'audio/ogg;codecs=opus', 'audio/mp4'].find((t) => MediaRecorder.isTypeSupported(t));
  const ctx = new AudioContext(), an = ctx.createAnalyser(), buf = new Uint8Array(an.fftSize), chunks = [];
  ctx.createMediaStreamSource(stream).connect(an);
  const time = h('span', { class: 'time' }, '0:00'), live = h('div', { class: 'live', 'aria-hidden': 'true' });
  Object.assign(me, { start: Date.now(), recorder: new MediaRecorder(stream, type ? { mimeType: type } : {}), hint: h('span', { class: 'hint' }, me.touch && [icon('back'), 'отменить', icon('up'), 'не держать']) });
  me.timer = setInterval(() => {
    an.getByteTimeDomainData(buf);
    const loud = buf.reduce((max, v) => Math.max(max, Math.abs(v - 128)), 0) / 128;
    const peak = Math.round(100 * Math.sqrt(loud)); // корень: тихую речь тоже видно
    me.levels.push(peak);
    live.append(h('i', { vars: { p: Math.max(8, peak) + '%' } }));
    if (live.children.length > 500) live.firstChild.remove();
    time.textContent = duration((Date.now() - me.start) / 1000);
  }, 80);
  me.recorder.ondataavailable = (e) => chunks.push(e.data);
  me.recorder.onstop = () => {
    clearInterval(me.timer); ctx.close(); stream.getTracks().forEach((t) => t.stop());
    bar.replaceWith(line);
    rec = null;
    refresh();
    const seconds = (Date.now() - me.start) / 1000;
    if (me.cancelled) return;
    if (seconds < 0.7) return toast('Запись слишком короткая');
    const mime = me.recorder.mimeType.split(';')[0], ext = { 'audio/webm': 'weba', 'audio/ogg': 'ogg', 'audio/mp4': 'm4a' }[mime] || 'weba';
    const n = 48, peaks = Array.from({ length: n }, (_, i) => Math.max(0, ...me.levels.slice(Math.floor((i * me.levels.length) / n), Math.floor(((i + 1) * me.levels.length) / n) + 1)));
    submit({ files: [new File(chunks, 'Голосовое.' + ext, { type: mime })], voice: { peaks, duration: Math.round(seconds * 10) / 10 }, reply: take().reply });
  };
  const bar = me.bar = h('div', { class: 'line recording' }, iconBtn('trash', 'Отменить запись', () => stopRecording(true)), h('span', { class: 'dot', role: 'img', 'aria-label': 'Идёт запись' }), time, live, me.hint,
    iconBtn('send', 'Отправить голосовое', () => stopRecording(false), 'go'));
  line.replaceWith(bar);
  me.recorder.start();
}
function stopRecording(cancelled) {
  if (!rec) return;
  rec.wanted = false; rec.cancelled = cancelled;
  if (rec.recorder?.state === 'recording') rec.recorder.stop();
}

// Мышь: щелчок начинает запись. Палец: держать; влево — отмена, вверх — продолжить без рук.
let touched = false;
main.addEventListener('click', () => { if (touched) { touched = false; return; } if (main.dataset.name === 'mic') startRecording(); else sendText(); });
main.addEventListener('touchstart', (e) => {
  if (main.dataset.name !== 'mic' || main.disabled) return;
  touched = true;
  const { clientX: x0, clientY: y0 } = e.touches[0];
  let locked = false;
  startRecording();
  if (rec) rec.touch = true;
  const off = () => { for (const [n, f] of [['touchmove', move], ['touchend', end], ['touchcancel', stop]]) main.removeEventListener(n, f); setTimeout(() => { touched = false; }, 400); };
  const stop = () => { off(); stopRecording(true); };
  const move = (ev) => {
    const t = ev.touches[0];
    if (t.clientX - x0 < -90) stop();
    else if (t.clientY - y0 < -70 && !locked) { locked = true; rec?.hint?.remove(); navigator.vibrate?.(10); }
  };
  const end = () => { off(); if (!locked) stopRecording(false); };
  main.addEventListener('touchmove', move, { passive: true });
  main.addEventListener('touchend', end);
  main.addEventListener('touchcancel', stop);
}, { passive: true });
refresh();
