// Просмотр фото и видео: альбом, масштаб (щипок, колесо, двойной щелчок), смахнуть вниз — закрыть.
import { mediaUrl } from './store.js';
import { h, icon, iconBtn } from './ui.js';

export function openViewer(m, index) {
  const items = m.attachments.map((a, i) => [a, i]).filter(([a]) => ['image', 'gif', 'video'].includes(a.kind) && !a.missing).map(([a, i]) => ({ a, i }));
  let at = items.findIndex((x) => x.i === index), scale = 1, x = 0, y = 0, el;
  const stage = h('div', { class: 'stage' });
  const count = h('span', { class: 'count' });
  const save = h('a', { class: 'ib', title: 'Сохранить', 'aria-label': 'Сохранить' }, icon('save'));
  const prev = iconBtn('back', 'Предыдущее', () => go(-1), 'prev'), next = iconBtn('next', 'Следующее', () => go(1), 'next');
  const d = h('dialog', { class: 'viewer', 'aria-label': 'Просмотр' }, stage,
    h('header', {}, count, save, iconBtn('close', 'Закрыть', () => d.close())), prev, next);

  const place = () => { el.style.transform = `translate(${x}px, ${y}px) scale(${scale})`; };
  function zoom(to) { scale = Math.max(1, Math.min(6, to)); if (scale === 1) x = y = 0; place(); }
  function show() {
    const { a } = items[at], url = mediaUrl(m.room_id, a);
    scale = 1; x = y = 0;
    el = a.mime.startsWith('video/')
      ? h('video', { src: url, controls: true, autoplay: true, playsInline: true, loop: a.kind === 'gif' })
      : h('img', { src: url, alt: a.name, draggable: false });
    stage.replaceChildren(el);
    count.textContent = items.length > 1 ? `${at + 1} из ${items.length}` : '';
    save.href = mediaUrl(m.room_id, a, '?download=1');
    save.download = a.name;
    prev.hidden = at === 0;
    next.hidden = at === items.length - 1;
  }
  function go(step) { if (items[at + step]) { at += step; show(); } }

  d.addEventListener('keydown', (e) => { if (e.key === 'ArrowLeft') go(-1); if (e.key === 'ArrowRight') go(1); });
  stage.addEventListener('wheel', (e) => { e.preventDefault(); zoom(scale * (e.deltaY < 0 ? 1.2 : 1 / 1.2)); }, { passive: false });
  stage.addEventListener('dblclick', () => zoom(scale > 1 ? 1 : 2.5));
  stage.addEventListener('click', (e) => { if (e.target === stage) d.close(); });

  const fingers = new Map();
  let start, pinch, moved;
  const gap = () => { const [p, q] = [...fingers.values()]; return Math.hypot(p.clientX - q.clientX, p.clientY - q.clientY); };
  stage.addEventListener('pointerdown', (e) => {
    if (e.target.tagName === 'VIDEO') return;
    fingers.set(e.pointerId, e);
    if (fingers.size === 2) pinch = { gap: gap(), scale };
    else { start = { px: e.clientX, py: e.clientY, x, y }; moved = false; }
  });
  stage.addEventListener('pointermove', (e) => {
    if (!fingers.has(e.pointerId)) return;
    fingers.set(e.pointerId, e);
    if (fingers.size === 2) return zoom((pinch.scale * gap()) / pinch.gap);
    if (pinch) return;
    const dx = e.clientX - start.px, dy = e.clientY - start.py;
    if (Math.hypot(dx, dy) > 4 && !moved) { moved = true; stage.setPointerCapture(e.pointerId); }
    if (scale > 1) { x = start.x + dx; y = start.y + dy; } else if (e.pointerType === 'touch') { x = Math.abs(dx) > Math.abs(dy) ? dx : 0; y = x ? 0 : Math.max(0, dy); }
    place();
  });
  const up = (e) => {
    if (!fingers.delete(e.pointerId)) return;
    if (pinch) { if (!fingers.size) pinch = null; return; }
    if (scale > 1) return;
    const [sx, sy] = [x, y];
    x = y = 0;
    place();
    if (sy > 110) d.close(); else if (sx < -70) go(1); else if (sx > 70) go(-1);
  };
  stage.addEventListener('pointerup', up);
  stage.addEventListener('pointercancel', up);
  d.addEventListener('close', () => d.remove());
  document.body.append(d);
  show();
  d.showModal();
}
