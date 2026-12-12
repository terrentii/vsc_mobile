// Сеть: запросы к API, загрузка файлов частями, живое соединение.

const ERRORS = {
  unauthorized: 'Сначала войдите', forbidden: 'У вас нет доступа', not_found: 'Не найдено', bad_request: 'Проверьте, всё ли заполнено правильно',
  invalid_credentials: 'Неверный логин или пароль', rate_limited: 'Слишком много попыток. Подождите немного',
  username_taken: 'Этот логин занят', name_taken: 'Это чужой логин, выберите другое имя', weak_password: 'Пароль слишком короткий, нужно хотя бы 4 символа',
  invalid_username: 'Для логина подойдут буквы, цифры и _, от 3 до 32 символов', user_not_found: 'Пользователя с таким логином нет',
  self: 'Это ваш логин', pending_invite: 'Приглашение ещё не приняли', too_large: 'Файл слишком большой', guest_too_large: 'Без аккаунта можно отправить файл до 100 МБ', wrong_password: 'Текущий пароль не подошёл',
  bad_image: 'Не получилось открыть картинку. Попробуйте PNG, JPEG или WebP', bad_gif: 'Нужен GIF, MP4 или WebM не больше 20 МБ', empty_message: 'Сообщение пустое',
  too_many_files: 'За раз можно отправить до 10 файлов', media_not_found: 'Файл уже удалён с сервера', closed: 'Опрос уже закрыт',
  bad_time: 'Выберите время в пределах ближайшего года', too_long: 'Слишком длинный текст', creator: 'Вы создали эту комнату, её можно только удалить',
  dialog: 'В диалоге так нельзя', not_eligible: 'Для диалога в комнате должно быть двое', no_proposal: 'Предложение уже отменили',
  offline: 'Нет связи с сервером',
};

export class ApiError extends Error {
  constructor(code, status = 0) { super(ERRORS[code] || 'На сервере ошибка. Попробуйте ещё раз'); this.code = code; this.status = status; }
}

export async function api(method, path, body) {
  const init = { method, headers: { 'X-MYS': '1' } };
  if (body instanceof FormData) init.body = body;
  else if (body !== undefined) { init.body = JSON.stringify(body); init.headers['Content-Type'] = 'application/json'; }
  let r;
  try { r = await fetch('/api' + path, init); } catch { throw new ApiError('offline'); }
  const data = r.status === 204 ? null : await r.json().catch(() => null);
  if (!r.ok) throw new ApiError(data?.error || 'server', r.status);
  return data;
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function putChunk(url, blob, onprogress, signal) { // fetch не сообщает, сколько уже отправлено
  return new Promise((done, fail) => {
    const x = new XMLHttpRequest();
    x.open('PUT', url);
    x.setRequestHeader('X-MYS', '1');
    x.responseType = 'json';
    x.upload.onprogress = (e) => onprogress(e.loaded);
    x.onload = () => (x.status < 400 ? done(x.response) : fail(new ApiError(x.response?.error || 'server', x.status)));
    x.onerror = () => fail(new ApiError('offline'));
    x.onabort = () => fail(new DOMException('', 'AbortError'));
    signal.addEventListener('abort', () => x.abort(), { once: true });
    x.send(blob);
  });
}

/** Загрузить файл частями; обрыв связи — продолжаем с принятого места. Возвращает описание вложения. */
export async function upload(roomId, file, options, onprogress, signal) {
  const u = await api('POST', `/rooms/${roomId}/uploads`, { name: file.name, size: file.size, ...options });
  let offset = 0, fails = 0;
  try {
    while (offset < file.size) {
      signal.throwIfAborted();
      try {
        const start = offset;
        ({ offset } = await putChunk(`/api/uploads/${u.id}?offset=${offset}`, file.slice(offset, offset + u.chunk),
          (n) => onprogress(Math.min(1, (start + n) / file.size)), signal));
        fails = 0;
      } catch (e) {
        if (e.name === 'AbortError' || (e.status && e.status < 500) || ++fails > 8) throw e;
        await sleep(Math.min(15000, 500 * 2 ** fails));
        offset = (await api('GET', '/uploads/' + u.id).catch(() => ({ offset }))).offset;
      }
    }
    return await api('POST', `/uploads/${u.id}/finish`);
  } catch (e) {
    api('DELETE', '/uploads/' + u.id).catch(() => {});
    throw e;
  }
}

let ws, attempt = 0, onEvent = () => {}, wanted = false, timer;

export function connect(handler = onEvent) {
  onEvent = handler;
  wanted = true;
  clearTimeout(timer);
  if (ws) { ws.onclose = null; ws.close(); }
  const sock = ws = new WebSocket(location.origin.replace(/^http/, 'ws') + '/ws');
  sock.onopen = () => sock.send('{"type":"auth"}'); // кто мы — сервер узнаёт по куке
  sock.onmessage = (m) => {
    const e = JSON.parse(m.data);
    if (e.type === 'ready') attempt = 0;
    if (e.type === 'error') wanted = false;
    onEvent(e);
  };
  sock.onclose = () => {
    onEvent({ type: 'closed' });
    if (wanted) timer = setTimeout(connect, Math.min(30000, 1000 * 2 ** attempt++));
  };
}

export function disconnect() { wanted = false; clearTimeout(timer); ws?.close(); }
export const send = (frame) => { if (ws?.readyState === 1) ws.send(JSON.stringify(frame)); };
addEventListener('online', () => { if (wanted && ws?.readyState !== 1) { attempt = 0; connect(); } });
