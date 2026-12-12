// Выбор фото для аватарки: подвинуть и приблизить в квадратной рамке.
import { ApiError } from './net.js';
import { btn, guard, h, modal } from './ui.js';

const SIDE = 560; // точек в итоговой картинке; на экране рамка вдвое меньше

/** save(FormData) вызывается с готовым квадратом. Без file сначала откроется выбор файла. */
export const cropAvatar = guard(async (save, file) => {
  if (!file) {
    const input = h('input', { type: 'file', accept: 'image/*', onchange: () => cropAvatar(save, input.files[0]) });
    return input.click();
  }
  let img;
  try { img = await createImageBitmap(file); } catch { throw new ApiError('bad_image'); }
  const fit = SIDE / Math.min(img.width, img.height); // меньше рамка не даст: остались бы пустые края
  let zoom = 1, cx = img.width / 2, cy = img.height / 2;
  const canvas = h('canvas', { class: 'crop', width: SIDE, height: SIDE, tabindex: '0', 'aria-label': 'Фото: двигайте мышью, пальцем или стрелками' });
  const ctx = canvas.getContext('2d');
  const range = h('input', { type: 'range', min: '1', max: '5', step: '0.01', value: '1', 'aria-label': 'Масштаб', oninput: () => setZoom(+range.value) });
  function draw() {
    const k = fit * zoom, half = SIDE / 2 / k;
    cx = Math.max(half, Math.min(img.width - half, cx));
    cy = Math.max(half, Math.min(img.height - half, cy));
    ctx.clearRect(0, 0, SIDE, SIDE);
    ctx.drawImage(img, cx - half, cy - half, half * 2, half * 2, 0, 0, SIDE, SIDE);
  }
  function setZoom(z) { zoom = Math.max(1, Math.min(5, z)); range.value = zoom; draw(); }
  function move(dx, dy) { const k = fit * zoom * (canvas.clientWidth / SIDE); cx -= dx / k; cy -= dy / k; draw(); }

  const fingers = new Map();
  const gap = () => { const [a, b] = [...fingers.values()]; return Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY); };
  canvas.addEventListener('pointerdown', (e) => { fingers.set(e.pointerId, e); canvas.setPointerCapture(e.pointerId); });
  canvas.addEventListener('pointermove', (e) => {
    const was = fingers.get(e.pointerId);
    if (!was) return;
    const before = fingers.size === 2 && gap();
    fingers.set(e.pointerId, e);
    if (before) setZoom((zoom * gap()) / before); else move(e.clientX - was.clientX, e.clientY - was.clientY);
  });
  for (const ev of ['pointerup', 'pointercancel']) canvas.addEventListener(ev, (e) => fingers.delete(e.pointerId));
  canvas.addEventListener('wheel', (e) => { e.preventDefault(); setZoom(zoom * (e.deltaY < 0 ? 1.08 : 1 / 1.08)); }, { passive: false });
  canvas.addEventListener('keydown', (e) => {
    const d = { ArrowLeft: [8, 0], ArrowRight: [-8, 0], ArrowUp: [0, 8], ArrowDown: [0, -8] }[e.key];
    if (d) { e.preventDefault(); move(...d); }
  });

  const ok = btn('Сохранить', guard(async () => {
    ok.disabled = true;
    try {
      const form = new FormData();
      form.append('file', await new Promise((r) => canvas.toBlob(r, 'image/png')), 'avatar.png');
      await save(form);
      d.close();
    } finally { ok.disabled = false; }
  }), 'primary');
  const d = modal('Новое фото', canvas, range, h('div', { class: 'actions' }, btn('Отмена', () => d.close()), ok));
  d.addEventListener('close', () => img.close());
  draw();
});
