// Одно сообщение: пузырь, вложения, голосовое, опрос, превью ссылки.
import { arrange } from './gallery.js';
import { api } from './net.js';
import { S, face, mediaUrl, nameOf, room } from './store.js';
import { bytes, duration, guard, h, hm, icon, iconBtn, parseTime, plural, richText } from './ui.js';
import { openViewer } from './viewer.js';

const VISUAL = new Set(['image', 'gif', 'video']);

function gone(el) { el.replaceWith(h('span', { class: 'gone' }, 'Файл удалён с сервера')); }

const clamp = (x, min, max) => Math.max(min, Math.min(max, x));
const measured = new Map(); // габариты файлов, для которых сервер их не знает: старые видео и то, что ещё отправляется
const sizeOf = (a) => (a.w && a.h ? [a.w, a.h] : measured.get(a.local || a.file));

/** Фото и видео сообщения: одно — в своих пропорциях, несколько — рядами на всю ширину. */
function gallery(m, pics) {
  const boxes = pics.map(([a, i]) => visual(m, a, i, () => layout()));
  const el = h('div', { class: 'pics' });
  function layout() {
    const sizes = pics.map(([a]) => sizeOf(a) || [1200, 900]);
    const alone = pics.length === 1;
    const ratios = sizes.map(([w, hh]) => (alone ? clamp(w / hh, 0.46, 3) : clamp(w / hh, 0.6, 1.9)));
    boxes.forEach((b, k) => b.style.setProperty('--ratio', ratios[k]));
    if (alone) {
      const [w, hh] = sizes[0];
      el.style.setProperty('--w', Math.round(Math.min(440 * ratios[0], Math.max(160, w))) + 'px'); // мелкое не растягиваем
      boxes[0].classList.toggle('whole', w / hh !== ratios[0]); // слишком узкое или длинное — целиком, с полями
      return el.replaceChildren(boxes[0]);
    }
    el.replaceChildren(...arrange(ratios).map((row) => h('div', { class: 'r' }, row.map((k) => boxes[k]))));
    for (const v of el.querySelectorAll('video[autoplay]')) v.play().catch(() => {}); // после переноса узла видео встаёт на паузу
  }
  layout();
  return el;
}

function visual(m, a, i, resized) {
  const url = a.local || mediaUrl(m.room_id, a);
  const box = h('button', { type: 'button', class: 'pic', 'aria-label': 'Открыть: ' + a.name,
    onclick: () => !a.local && openViewer(m, i) });
  if (a.blur) box.style.backgroundImage = `url("${a.blur}")`;
  const isVideo = a.mime.startsWith('video/');
  const el = isVideo
    ? h('video', { src: url + (a.local || a.kind === 'gif' ? '' : '#t=0.1'), muted: true, playsInline: true, preload: 'metadata', loop: a.kind === 'gif', autoplay: a.kind === 'gif' })
    : h('img', { src: a.local || a.kind === 'gif' ? url : url + '?thumb=1', alt: a.name, loading: 'lazy', decoding: 'async', draggable: false });
  el.addEventListener('error', () => gone(el));
  if (!sizeOf(a)) el.addEventListener(isVideo ? 'loadedmetadata' : 'load', () => {
    const size = isVideo ? [el.videoWidth, el.videoHeight] : [el.naturalWidth, el.naturalHeight];
    if (size[0] && size[1]) { measured.set(a.local || a.file, size); resized(); }
  }, { once: true });
  box.append(el);
  if (isVideo && a.kind !== 'gif') box.append(h('span', { class: 'badge' }, icon('play')));
  return box;
}

function fileRow(m, a) {
  if (a.missing) return h('div', { class: 'file' }, icon('file'), h('span', { class: 'tx' }, h('b', {}, a.name), h('small', {}, 'Удалён с сервера')));
  return h(a.local ? 'div' : 'a', { class: 'file', href: a.local ? null : mediaUrl(m.room_id, a, '?download=1'), download: a.local ? null : a.name },
    icon('file'), h('span', { class: 'tx' }, h('b', {}, a.name), h('small', {}, bytes(a.size))));
}

// Голосовые: один проигрыватель на всё приложение

const player = new Audio();
let active = null; // {key, sync} — активная полоска; после перерисовки сообщения подхватывается по key
for (const ev of ['play', 'pause', 'timeupdate', 'ended']) player.addEventListener(ev, () => active?.sync());

function voice(m, a) {
  const key = a.file, total = a.duration || 0;
  const bars = a.peaks?.length ? a.peaks : Array(40).fill(20);
  const time = h('span', { class: 'time' }, duration(total));
  const wave = h('div', { class: 'wave', role: 'slider', tabindex: '0', 'aria-label': 'Перемотка', 'aria-valuemin': '0', 'aria-valuemax': String(Math.round(total)), 'aria-valuenow': '0' },
    bars.map((p) => h('i', { vars: { p: Math.max(8, p) + '%' } })));
  const play = iconBtn('play', 'Слушать', guard(async () => {
    if (a.local) return;
    if (active?.key === key && !player.paused) return player.pause();
    if (active?.key !== key) { const old = active; active = null; old?.sync(); player.src = mediaUrl(m.room_id, a); }
    active = { key, sync };
    await player.play();
  }));
  function sync() {
    const on = active?.key === key, t = on ? player.currentTime : 0;
    const done = total ? t / total : 0;
    [...wave.children].forEach((b, i) => b.classList.toggle('on', on && i < done * bars.length));
    play.replaceChildren(icon(on && !player.paused ? 'pause' : 'play'));
    time.textContent = duration(on && t ? t : total);
    wave.setAttribute('aria-valuenow', String(Math.round(t)));
  }
  const seek = (share) => { if (active?.key === key && total) player.currentTime = Math.max(0, Math.min(1, share)) * total; };
  wave.addEventListener('click', (e) => { const r = wave.getBoundingClientRect(); seek((e.clientX - r.left) / r.width); });
  wave.addEventListener('keydown', (e) => {
    const step = { ArrowLeft: -3, ArrowRight: 3 }[e.key];
    if (step) { e.preventDefault(); seek((player.currentTime + step) / total); }
  });
  if (active?.key === key) { active = { key, sync }; sync(); }
  return h('div', { class: 'voice' }, play, wave, time);
}

function poll(m, onChange) {
  const p = m.poll, mine = new Set(p.mine || []);
  const show = mine.size || p.closed;
  const vote = guard(async (i) => {
    const next = p.multiple ? new Set(mine) : new Set(mine.has(i) ? [i] : []);
    if (next.has(i)) next.delete(i); else next.add(i);
    onChange(await api('POST', `/messages/${m.id}/vote`, { options: [...next] }));
  });
  return h('div', { class: 'poll' }, h('b', {}, p.question), p.options.map((o, i) => {
    const pct = p.voters ? Math.round((o.votes / p.voters) * 100) : 0; // доля людей, а не галочек
    return h('button', { type: 'button', class: 'opt' + (mine.has(i) ? ' on' : ''), disabled: p.closed, 'aria-pressed': String(mine.has(i)),
      vars: { pct: show ? pct + '%' : '0%' }, onclick: () => vote(i) }, h('span', {}, o.text), show && h('span', { class: 'pct' }, mine.has(i) && icon('check'), pct + '%'));
  }), h('small', {}, [p.closed && 'Опрос закрыт', p.multiple && !p.closed && 'Можно выбрать несколько',
    p.voters ? p.multiple ? 'Проголосовали: ' + p.voters : plural(p.voters, 'голос', 'голоса', 'голосов') : 'Голосов пока нет'].filter(Boolean).join(' · ')));
}

function linkPreview(p) {
  return h('a', { class: 'link', href: p.url, target: '_blank', rel: 'noopener noreferrer' },
    p.image && h('img', { src: p.image, alt: '', loading: 'lazy' }),
    h('small', {}, p.site), h('b', {}, p.title), p.description && h('span', {}, p.description));
}

/** Узел сообщения. act = {reply, menu, jump, update, retry, cancel} — действия ленты. */
export function renderMessage(m, act) {
  const own = m.sender === S.me, r = room();
  const atts = m.attachments || [];
  const pics = atts.map((a, i) => [a, i]).filter(([a]) => VISUAL.has(a.kind) && !a.missing);
  const rest = atts.filter((a) => !VISUAL.has(a.kind) || a.missing);
  const body = m.poll ? '' : m.body;
  let status = null;
  if (own && !m.pending && r?.is_dialog) status = icon(r.peer_read != null && r.peer_read >= m.id ? 'checks' : 'check');
  if (m.pending && !m.failed) status = icon('clock');
  const meta = h('span', { class: 'meta' }, m.pinned && icon('pin'), m.edited && 'изменено ', hm(parseTime(m.created_at)), status);

  const flat = !r?.is_dialog;
  const bubble = h('div', { class: 'bubble' + (pics.length && !body && !rest.length && !m.reply_to && !m.forwarded_from && r?.is_dialog ? ' bare' : '') },
    flat && h('div', { class: 'head' }, h('b', { class: 'who' + (/^Anon\d+$/.test(m.sender) ? ' anon' : ''), title: m.sender }, nameOf(m.sender, r)),
      m.sender === r?.creator && !r.is_direct && h('span', { class: 'founder' }, 'Создатель'), meta),
    m.forwarded_from && h('div', { class: 'fwd' }, 'Переслано от ', h('b', {}, nameOf(m.forwarded_from, r))),
    m.reply_to && h('button', { type: 'button', class: 'quote', onclick: () => act.jump(m.reply_to.id) },
      h('b', {}, nameOf(m.reply_to.sender, r)), h('span', {}, m.reply_to.body)),
    pics.length > 0 && gallery(m, pics),
    rest.map((a) => (a.kind === 'voice' ? voice(m, a)
      : a.kind === 'audio' && !a.local && !a.missing ? [fileRow(m, a), h('audio', { controls: true, preload: 'none', src: mediaUrl(m.room_id, a) })]
        : fileRow(m, a))),
    m.poll && poll(m, act.update),
    body && h('div', { class: 'text' }, richText(body)),
    m.preview && linkPreview(m.preview),
    m.pending && atts.length > 0 && !m.failed && h('div', { class: 'progress' },
      h('progress', { max: 1, value: m.progress || 0 }), iconBtn('close', 'Отменить отправку', () => act.cancel(m))),
    m.failed && h('div', { class: 'failed' }, m.failed, h('button', { type: 'button', onclick: () => act.retry(m) }, 'Повторить'),
      h('button', { type: 'button', onclick: () => act.cancel(m) }, 'Убрать')),
    !flat && meta);

  return h('article', { class: 'msg' + (own ? ' own' : '') + (m.pending ? ' pending' : ''), 'data-id': String(m.id) },
    flat && face(m.sender, r?.avatars?.[m.sender], '', nameOf(m.sender, r)), bubble, !m.pending && h('div', { class: 'hover' },
      iconBtn('reply', 'Ответить', () => act.reply(m)),
      iconBtn('more', 'Ещё', (e) => { const b = e.currentTarget.getBoundingClientRect(); act.menu(m, b.left, b.bottom + 4); })));
}
