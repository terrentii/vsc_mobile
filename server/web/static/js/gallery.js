// Раскладка альбома: порядок фото сохраняем, ряды подбираем так, чтобы фото почти не обрезались.
const GOOD = 0.5; // желаемая высота ряда в долях ширины альбома
const TALL = 1.25; // выше этого альбом уже занимает слишком много экрана
const sum = (list) => list.reduce((s, x) => s + x, 0);

/** ratios — ширина/высота каждого фото. Вернёт ряды номеров: [[0], [1, 2]]. */
export function arrange(ratios) {
  let best, least = Infinity;
  // Полный перебор, 2^(n-1) вариантов; в сообщении до 10 файлов, это 512
  for (let cuts = 0; cuts < 2 ** (ratios.length - 1); cuts++) {
    const rows = [[0]];
    for (let i = 1; i < ratios.length; i++) if (cuts & (1 << (i - 1))) rows.push([i]); else rows.at(-1).push(i);
    const heights = rows.map((r) => 1 / sum(r.map((i) => ratios[i])));
    const cost = sum(heights.map((x) => Math.log(x / GOOD) ** 2)) / rows.length + 2 * Math.max(0, sum(heights) - TALL);
    if (cost < least) { least = cost; best = rows; }
  }
  return best;
}
