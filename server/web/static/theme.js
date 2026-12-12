// Отдельно и синхронно: тема должна встать до первой отрисовки
const t = localStorage.getItem('theme');
if (t === 'light' || t === 'dark') document.documentElement.dataset.theme = t;
