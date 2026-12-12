// Общее состояние и то, что о комнатах нужно знать всем модулям.
import { h } from './ui.js';

export const S = { me: null, name: null, avatar: 0, anon: true, rooms: new Map(), current: null, typing: new Map() };
export const room = () => S.rooms.get(S.current);

export const title = (r) => (r.is_direct ? 'Избранное' : r.title || r.name || r.peer || 'Комната ' + r.code);
export const mediaUrl = (roomId, a, query = '') => `/api/rooms/${roomId}/media/${encodeURIComponent(a.file)}${query}`;
export const canPin = (r) => !S.anon && (r.is_dialog || r.role === 'godfather');

export const invited = (r) => r.pending_invite && r.dialog_proposed_by !== S.me;
/** Лежит в архиве: в списке под отдельной строкой, без уведомлений. Приглашения видны всегда. */
export const archived = (r) => r.archived && !invited(r);
export function sorted() {
  return [...S.rooms.values()].sort((a, b) => invited(b) - invited(a) || archived(a) - archived(b) || b.pinned - a.pinned || (a.updated_at < b.updated_at ? 1 : -1));
}

export function avatar(r, cls = '') {
  const el = h('span', { class: 'av ' + cls, 'aria-hidden': 'true' }, [...title(r)][0].toUpperCase());
  if (r.avatar_rev) {
    const img = h('img', { src: `/api/rooms/${r.id}/avatar?rev=${r.avatar_rev}`, alt: '', onerror: () => img.remove() });
    el.append(img);
  }
  return el;
}

/** Имя человека в чате: своё выбранное или логин. */
export const nameOf = (login, r = room()) => r?.names?.[login] || login;

/** Фото или первая буква имени. */
export function face(login, rev, cls = '', name = login) {
  const el = h('span', { class: 'av ' + cls, 'aria-hidden': 'true' }, [...name][0].toUpperCase());
  if (rev) {
    const img = h('img', { src: `/api/users/${encodeURIComponent(login)}/avatar?rev=${rev}`, alt: '', draggable: false, onerror: () => img.remove() });
    el.append(img);
  }
  return el;
}

// Комнаты гостя: сервер его участником не считает, поэтому список помнит браузер
const KEY = 'guest-rooms';
export const guestRooms = () => JSON.parse(localStorage.getItem(KEY) || '[]');
export function rememberGuest(id, on = true) {
  localStorage.setItem(KEY, JSON.stringify([...new Set(guestRooms().filter((x) => x !== id).concat(on ? id : []))]));
}
