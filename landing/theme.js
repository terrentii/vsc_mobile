// Подключён в <head> без defer: тема должна встать до первой отрисовки
const root = document.documentElement;
try { const saved = localStorage.getItem('theme'); if (saved === 'light' || saved === 'dark') root.dataset.theme = saved; } catch { /* хранилище закрыто — останется тема системы */ }
addEventListener('DOMContentLoaded', () => {
  const button = document.getElementById('theme');
  const dark = () => (root.dataset.theme || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light')) === 'dark';
  const label = () => { button.textContent = dark() ? 'Светлая' : 'Тёмная'; };
  button.hidden = false;
  document.getElementById('year').textContent = new Date().getFullYear();
  button.addEventListener('click', () => {
    root.dataset.theme = dark() ? 'light' : 'dark';
    try { localStorage.setItem('theme', root.dataset.theme); } catch { /* не запомним, но переключим */ }
    label();
  });
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', label);
  label();
});
