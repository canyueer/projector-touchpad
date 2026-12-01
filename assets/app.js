'use strict';

const element = id => document.getElementById(id);
const pad = element('pad');
const scroll = element('scroll');
const drag = element('drag');
const dragLock = element('drag-lock');
const precision = element('precision');
const speed = element('speed');
const connection = element('connection');
const remote = element('remote');
const reconnect = element('reconnect');
const notice = element('notice');
const pairHelp = element('pair-help');
const keyboard = element('keyboard');
const openKeyboard = element('keyboard-open');
const draft = element('draft');
const keyboardHelp = element('keyboard-help');
const buttons = [...document.querySelectorAll('[data-command]')];
const sessionKey = 'touchpad-session';
const trustKey = 'touchpad-remembered-phone';
const isKey = value => /^[0-9a-f]{64}$/.test(value || '');
const saved = (storage, name) => {
  try { return window[storage].getItem(name); } catch (_) { return null; }
};
const save = (storage, name, value) => {
  try { window[storage].setItem(name, value); } catch (_) { /* Private browsing can disable storage. */ }
};

let token = saved('sessionStorage', sessionKey) || '';
let trusted = saved('localStorage', trustKey) || '';
let online = false;
let sending = false;
let pairing = false;
let needsRelease = Boolean(token);
let dragMode = 'off';
let precise = false;
let finger = null;
let wheel = null;
let batch = [];
let moveX = 0, moveY = 0, scrollX = 0, scrollY = 0;
let feedbackId = '';
let lastSend = 0;
let lastContact = 0;
let lastRetry = 0;
let lastAttempt = 0;
let composing = false;
let draftTimer = 0;
let lastDraft = '';
let keyboardOpen = false;

speed.value = saved('localStorage', 'touchpad-speed') || '1.8';
function showSpeed() {
  element('speed-value').value = Number(speed.value).toFixed(1) + '×';
  save('localStorage', 'touchpad-speed', speed.value);
}
speed.addEventListener('input', showSpeed);
showSpeed();

function render() {
  const known = Boolean(token || trusted);
  remote.hidden = !known;
  if (known) remote.removeAttribute('inert');
  else remote.setAttribute('inert', '');
  element('pairing').hidden = known;
  reconnect.hidden = !known || online;
  connection.textContent = online ? '已连接' : known ? '连接中断' : '未连接';
  connection.dataset.state = online ? 'online' : 'offline';
  const held = finger?.pressed;
  const armed = dragMode !== 'off';
  for (const button of buttons) button.disabled = !online || held;
  drag.disabled = !online;
  dragLock.disabled = !online || held;
  precision.disabled = !online || held;
  openKeyboard.disabled = !online || held;
  openKeyboard.parentElement.hidden = keyboardOpen;
  keyboard.hidden = !keyboardOpen;
  element('work-area').hidden = keyboardOpen;
  drag.setAttribute('aria-pressed', String(armed));
  dragLock.setAttribute('aria-pressed', String(dragMode === 'locked'));
  precision.setAttribute('aria-pressed', String(precise));
  element('drag-options').hidden = !armed;
  pad.dataset.mode = held ? 'held' : armed ? 'on' : 'off';
  element('mode-hint').textContent = held ? '正在按住'
    : armed ? dragMode === 'locked' ? '连续拖动' : '单次拖动'
    : precise ? '精细模式' : '触控区';
  element('mode-help').textContent = held ? '抬手松开投影上的按压'
    : armed ? '手指落下按住 · 滑动拖动' : '滑动移动 · 轻点单击';
}

async function request(path, body, session = '') {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 1800);
  const headers = {'Content-Type': 'text/plain', 'X-Touchpad': '1'};
  if (session) headers['X-Session'] = session;
  try {
    const response = await fetch(path, {
      method: 'POST', headers, body, signal: controller.signal, cache: 'no-store'
    });
    return {status: response.status, body: await response.text()};
  } finally {
    clearTimeout(timeout);
  }
}

element('pair-form').addEventListener('submit', async event => {
  event.preventDefault();
  if (pairing) return;
  pairing = true;
  element('pair').disabled = true;
  pairHelp.textContent = '正在连接…';
  try {
    const remember = element('remember').checked ? ' remember' : '';
    const reply = await request('/pair', element('code').value.trim() + remember);
    const [session, credential] = reply.body.split('\n');
    if (reply.status !== 200 || !isKey(session)) {
      pairHelp.textContent = reply.body;
      return;
    }
    token = session;
    trusted = isKey(credential) ? credential : '';
    save('sessionStorage', sessionKey, token);
    save('localStorage', trustKey, trusted);
    element('code').value = '';
    feedbackId = '';
    needsRelease = false;
    lastRetry = 0;
    lastAttempt = 0;
    lastContact = 0;
    lastSend = 0;
    notice.textContent = '正在连接…';
    render();
    void transmit(true);
  } catch (_) {
    pairHelp.textContent = '无法连接，请检查投影是否已开启控制。';
  } finally {
    pairing = false;
    element('pair').disabled = false;
  }
});

function collect() {
  const dx = Math.round(moveX), dy = Math.round(moveY);
  const sx = Math.round(scrollX), sy = Math.round(scrollY);
  moveX -= dx; moveY -= dy;
  scrollX -= sx; scrollY -= sy;
  if (dx || dy) batch.push('m ' + limit(dx, 99999) + ' ' + limit(dy, 99999));
  if (sx || sy) batch.push('s ' + limit(sx, 9999) + ' ' + limit(sy, 9999));
}

function limit(number, max) {
  return Math.max(-max, Math.min(max, number));
}

function add(command) {
  if (!online) return;
  collect();
  if (batch.length >= 24 && command !== 'up') return;
  batch.push(command);
}

function syncDraft() {
  clearTimeout(draftTimer);
  if (!keyboardOpen || !online || composing || lastDraft === draft.value) return;
  lastDraft = draft.value;
  const bytes = new TextEncoder().encode(lastDraft);
  const encoded = btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-')
    .replace(/\//g, '_').replace(/=+$/, '');
  if (batch[batch.length - 1]?.startsWith('text ')) batch.pop();
  add('text ' + (encoded || '-'));
}

function closeKeyboard(send) {
  if (!keyboardOpen) return;
  if (send) {
    composing = false;
    syncDraft();
    add('text-end');
  }
  clearTimeout(draftTimer);
  composing = false;
  keyboardOpen = false;
  draft.value = lastDraft = '';
  draft.blur();
  render();
}

openKeyboard.addEventListener('click', () => {
  if (!online) return;
  clearTouch();
  keyboardOpen = true;
  keyboardHelp.textContent = '正在连接投影输入框…';
  add('text-start');
  render();
  draft.focus();
});
element('keyboard-done').addEventListener('click', () => closeKeyboard(true));
draft.addEventListener('compositionstart', () => {
  clearTimeout(draftTimer);
  composing = true;
});
draft.addEventListener('compositionend', () => {
  composing = false;
  draftTimer = setTimeout(syncDraft, 90);
});
draft.addEventListener('input', event => {
  if (composing || event.isComposing) return;
  clearTimeout(draftTimer);
  draftTimer = setTimeout(syncDraft, 90);
});

function clearTouch() {
  finger = null;
  wheel = null;
  dragMode = 'off';
  moveX = moveY = scrollX = scrollY = 0;
}

function disconnected(message, unauthorized, resuming = false) {
  online = false;
  closeKeyboard(false);
  clearTouch();
  batch = [];
  needsRelease = true;
  notice.textContent = message;
  if (unauthorized) {
    token = '';
    save('sessionStorage', sessionKey, '');
    if (resuming) {
      if (saved('localStorage', trustKey) === trusted) save('localStorage', trustKey, '');
      trusted = '';
    }
    if (trusted) {
      lastRetry = 0;
      lastAttempt = 0;
    }
    pairHelp.textContent = message;
  }
  render();
}

async function transmit(force = false) {
  if ((!token && !trusted) || sending || (document.hidden && !force)) return;
  const resuming = !token;
  const now = performance.now();
  if (!online && !force && now - lastRetry < 1050) return;
  if (now - lastAttempt < 24 && !force) return;
  collect();
  if (!force && !needsRelease && batch.length === 0 && now - lastContact < 750) return;
  if (now - lastSend < 20 && (batch.length || needsRelease)) return;
  let count = 0;
  let length = 0;
  while (count < 12 && count < batch.length && length + batch[count].length < 4096) {
    length += batch[count++].length + 1;
  }
  const commands = resuming ? '' : needsRelease ? 'up' : batch.splice(0, count).join('\n');
  needsRelease = false;
  sending = true;
  lastSend = now;
  lastAttempt = now;
  if (!online) lastRetry = now;
  try {
    const reply = await request(resuming ? '/resume' : '/control', commands, resuming ? trusted : token);
    if (reply.status !== 200) {
      disconnected(reply.body, reply.status === 401, resuming);
      return;
    }
    if (resuming) {
      if (!isKey(reply.body)) {
        disconnected('投影返回的配对信息无效，请重新配对', true, true);
        return;
      }
      token = reply.body;
      feedbackId = '';
      save('sessionStorage', sessionKey, token);
    }
    lastContact = performance.now();
    if (!online) {
      online = true;
      notice.textContent = '';
      render();
    }
    const split = reply.body.indexOf('\n');
    if (split > 0 && feedbackId !== reply.body.slice(0, split)) {
      feedbackId = reply.body.slice(0, split);
      const message = reply.body.slice(split + 1);
      if (message.startsWith('keyboard:')) keyboardHelp.textContent = message.slice(9);
      else notice.textContent = message;
    }
  } catch (_) {
    disconnected('连接中断，正在重连。请保持投影开启控制。', false);
  } finally {
    sending = false;
    if (document.hidden && needsRelease && online) setTimeout(() => void transmit(true), 26);
  }
}

function frame() {
  void transmit();
  requestAnimationFrame(frame);
}

function preventBrowser(target) {
  for (const type of ['contextmenu', 'dragstart', 'gesturestart', 'gesturechange']) {
    target.addEventListener(type, event => event.preventDefault(), {passive: false});
  }
  target.addEventListener('touchmove', event => event.preventDefault(), {passive: false});
}
preventBrowser(pad);
preventBrowser(scroll);

pad.addEventListener('pointerdown', event => {
  if (!online || finger || !event.isPrimary || event.button !== 0) return;
  event.preventDefault();
  pad.setPointerCapture(event.pointerId);
  finger = {id: event.pointerId, x: event.clientX, y: event.clientY,
    startX: event.clientX, startY: event.clientY, start: performance.now(), moved: false,
    pressed: dragMode !== 'off'};
  if (finger.pressed) add('down');
  render();
});

pad.addEventListener('pointermove', event => {
  if (!finger || finger.id !== event.pointerId) return;
  const {clientX: x, clientY: y} = event;
  if (!finger.moved && Math.hypot(x - finger.startX, y - finger.startY) >= (precise ? 3 : 5)) {
    finger.moved = true;
  }
  if (finger.moved) {
    const gain = Number(speed.value) * (precise ? 0.35 : 1);
    moveX += (x - finger.x) * gain;
    moveY += (y - finger.y) * gain;
    finger.x = x;
    finger.y = y;
  }
});

function finishPad(event) {
  if (!finger || finger.id !== event.pointerId) return;
  const {pressed, start, moved} = finger;
  if (pressed) {
    add('up');
    if (dragMode === 'once') dragMode = 'off';
  } else if (event.type === 'pointerup' && !moved && performance.now() - start < 280) {
    add('tap');
  }
  finger = null;
  render();
}
for (const type of ['pointerup', 'pointercancel', 'lostpointercapture']) {
  pad.addEventListener(type, finishPad);
}

scroll.addEventListener('pointerdown', event => {
  if (!online || finger?.pressed || wheel || !event.isPrimary || event.button !== 0) return;
  event.preventDefault();
  scroll.setPointerCapture(event.pointerId);
  wheel = {id: event.pointerId, x: event.clientX, y: event.clientY, moved: false};
});
scroll.addEventListener('pointermove', event => {
  if (!wheel || wheel.id !== event.pointerId) return;
  const dx = event.clientX - wheel.x, dy = event.clientY - wheel.y;
  if (!wheel.moved && Math.hypot(dx, dy) < 5) return;
  wheel.moved = true;
  scrollX += dx;
  scrollY += dy;
  wheel.x = event.clientX;
  wheel.y = event.clientY;
});
for (const type of ['pointerup', 'pointercancel', 'lostpointercapture']) {
  scroll.addEventListener(type, event => {
    if (!wheel || wheel.id !== event.pointerId) return;
    if (!wheel.moved && type === 'pointerup') {
      const bounds = scroll.getBoundingClientRect();
      add(event.clientY < bounds.top + bounds.height / 2 ? 's 0 -60' : 's 0 60');
    }
    wheel = null;
  });
}
pad.addEventListener('wheel', event => {
  event.preventDefault();
  if (!online || finger?.pressed) return;
  const scale = event.deltaMode === 1 ? 12 : event.deltaMode === 2 ? 90 : 0.6;
  scrollX += event.deltaX * scale;
  scrollY += event.deltaY * scale;
}, {passive: false});

drag.addEventListener('click', () => {
  if (finger?.pressed) add('up');
  if (finger) finger = null;
  dragMode = dragMode === 'off' ? 'once' : 'off';
  render();
});
dragLock.addEventListener('click', () => {
  dragMode = dragMode === 'locked' ? 'once' : 'locked';
  render();
});
precision.addEventListener('click', () => {
  precise = !precise;
  render();
});
for (const button of buttons) button.addEventListener('click', () => add(button.dataset.command));
reconnect.addEventListener('click', () => void transmit(true));

function leaveControls() {
  if (finger?.pressed || batch.includes('down') || batch.includes('up')) {
    batch = [];
    needsRelease = true;
    setTimeout(() => void transmit(true), 26);
  }
  clearTouch();
  render();
}
document.addEventListener('visibilitychange', () => {
  if (document.hidden) leaveControls();
  else void transmit(true);
});
window.addEventListener('blur', leaveControls);
window.addEventListener('pagehide', leaveControls);
window.addEventListener('offline', () => {
  if (token || trusted) disconnected('手机网络已断开，恢复后会重连。', false);
});
window.addEventListener('online', () => void transmit(true));
render();
if (token || trusted) void transmit(true);
requestAnimationFrame(frame);
