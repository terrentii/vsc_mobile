// Только уведомления: нажатие открывает нужный чат
self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const room = event.notification.data?.room;
  event.waitUntil((async () => {
    const [tab] = await clients.matchAll({ type: 'window', includeUncontrolled: true });
    if (!tab) return clients.openWindow('/#' + room);
    tab.postMessage({ open: room });
    return tab.focus();
  })());
});
