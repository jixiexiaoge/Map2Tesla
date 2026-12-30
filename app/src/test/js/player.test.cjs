const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

const html = readFileSync(resolve(__dirname, '../../main/assets/amap2tesla_player.html'), 'utf8');
const scripts = Array.from(html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi), match => match[1]);
const playerRevision = html.match(/const PLAYER_REVISION = '([^']+)'/)[1];
const click = { preventDefault() {}, stopPropagation() {} };

function player() {
  const nodes = new Map();
  function createElement() {
    const classes = new Set();
    return {
      style: {}, dataset: {}, children: [],
      append(...items) { this.children.push(...items); },
      appendChild(item) { this.children.push(item); },
      replaceChildren(...items) { this.children = items; },
      removeAttribute(name) { delete this[name]; },
      classList: {
        add(name) { classes.add(name); },
        remove(name) { classes.delete(name); },
        contains(name) { return classes.has(name); },
        toggle(name, enabled) { enabled ? classes.add(name) : classes.delete(name); },
      },
      handlers: {}, addEventListener(type, handler) { this.handlers[type] = handler; }, textContent: '',
    };
  }
  function element(id) {
    if (!nodes.has(id)) nodes.set(id, createElement());
    return nodes.get(id);
  }
  const requests = [];
  const timers = new Map();
  let nextTimer = 1;
  function fireTimer(delay) {
    const matches = [...timers].filter(([, timer]) => timer.delay === delay);
    assert.equal(matches.length, 1);
    const [id, timer] = matches[0];
    timers.delete(id);
    timer.callback();
  }
  let health = {
    running: true, width: 1280, height: 720, frameSequence: 10,
    frameAgeMs: 50, fps: 20, displayId: 1, interactive: true,
    playerRevision,
  };
  const storage = new Map();
  class Socket {
    static OPEN = 1;
    static CONNECTING = 0;
    static CLOSED = 3;
    constructor() { this.readyState = 0; this.messages = []; this.handlers = {}; }
    addEventListener(type, handler) { this.handlers[type] = handler; }
    open() { this.readyState = Socket.OPEN; this.handlers.open(); }
    close() { this.readyState = Socket.CLOSED; this.handlers.close(); }
    send(message) { this.messages.push(JSON.parse(message)); }
  }
  const context = vm.createContext({
    document: {
      getElementById: element, createElement, body: element('body'),
      documentElement: { clientWidth: 1280, clientHeight: 720 },
      addEventListener() {},
    },
    window: { addEventListener() {}, visualViewport: { width: 1280, height: 720, addEventListener() {} } },
    location: { protocol: 'http:', host: 'localhost', href: 'http://localhost/', replace() {} },
    localStorage: {
      getItem: key => (storage.has(key) ? storage.get(key) : null),
      setItem: (key, value) => storage.set(key, String(value)),
      removeItem: key => storage.delete(key),
    },
    WebSocket: Socket, console, URL, AbortController, performance: { now: () => 5000 },
    requestAnimationFrame(callback) { callback(); },
    setTimeout(callback, delay) {
      const id = nextTimer++;
      timers.set(id, { callback, delay });
      return id;
    },
    clearTimeout(id) { timers.delete(id); }, setInterval() {}, clearInterval() {},
    fetch: async (url, options) => {
      requests.push({ url, options });
      const data = health;
      return { ok: true, json: async () => data };
    },
  });
  for (const script of scripts) vm.runInContext(script, context);
  return {
    context, nodes, requests, timers, fireTimer,
    socket: () => vm.runInContext('control', context),
    poll(changes = {}) {
      health = { ...health, ...changes };
      return vm.runInContext('updateStats()', context);
    },
  };
}

test('a healthy encoder alone cannot confirm a visible MJPEG frame', async () => {
  const app = player();
  await app.poll();
  const heartbeat = () => vm.runInContext('heartbeat()', app.context);
  const screen = app.nodes.get('screen');
  assert.equal(heartbeat().frameDisplay, undefined);
  screen.naturalWidth = 1280;
  screen.handlers.load();
  assert.equal(heartbeat().frameDisplay, 1);
  app.context.document.hidden = true;
  assert.equal(heartbeat().frameDisplay, undefined);
  app.context.document.hidden = false;
  await app.poll({ displayId: 2 });
  assert.equal(heartbeat().frameDisplay, undefined);
  screen.handlers.load();
  assert.equal(heartbeat().frameDisplay, 2);
  screen.handlers.error();
  assert.equal(heartbeat().frameDisplay, undefined);
});

test('frame diagnostics are opt-in and update with health', async () => {
  const app = player();
  await app.poll();
  const stats = app.nodes.get('streamStats');
  const diagnostics = app.nodes.get('diagnostics');
  assert.equal(diagnostics.hidden, true);
  app.nodes.get('dockFpsBtn').handlers.click(click);
  assert.equal(diagnostics.hidden, false);
  assert.match(stats.textContent, /20 FPS.*50 ms.*重连 0/);
});

test('player bootstrap reaches health polling without missing function references', async () => {
  const app = player();
  await vm.runInContext('updateStats()', app.context);
  assert.ok(app.requests.some(request => request.url.startsWith('/health')));
  assert.equal(app.nodes.get('status').style.display, 'none');
});

test('revision changes reload the player while preserving URL parameters', async () => {
  const app = player();
  const redirects = [];
  app.context.location.href = 'http://localhost/?mode=lan';
  app.context.location.replace = url => redirects.push(url);
  await app.poll();
  await app.poll({ playerRevision: 'next' });
  assert.deepEqual(redirects, ['http://localhost/?mode=lan&v=next']);
});

const desktopHealth = {
  currentPackage: 'map',
  apps: [
    { packageName: 'map', displayName: '地图', installed: true },
    { packageName: 'missing', installed: false },
    { packageName: 'music', displayName: '音乐', installed: true },
    { packageName: 'custom.placeholder.3', installed: false },
  ],
};

test('floating controls use four compact buttons and the desktop lists only installed choices', async () => {
  const app = player();
  const rule = html.match(/\.dock-bar\s*\{([^}]+)\}/)[1];
  assert.match(rule, /bottom:\s*var\(--dock-bottom\)/);
  assert.match(rule, /left:\s*var\(--dock-left\)/);
  assert.match(rule, /flex-direction:\s*column/);
  assert.doesNotMatch(rule, /(?:^|;)\s*top:/);
  const bar = html.match(/<aside id="dockBar"[\s\S]+?<\/aside>/)[0];
  assert.deepEqual([...bar.matchAll(/<button id="([^"]+)"/g)].map(m => m[1]),
    ['dockFpsBtn', 'dockPipBtn', 'dockTasksBtn', 'dockHomeBtn']);
  await app.poll(desktopHealth);
  assert.equal(app.nodes.get('desktop').hidden, false);
  const tiles = app.nodes.get('desktopApps').children;
  assert.deepEqual(tiles.map(tile => tile.dataset.pkg), ['map', 'music']);
  assert.equal(tiles[1].children.at(-1).textContent, '音乐');
  assert.equal(vm.runInContext('heartbeat().desktop', app.context), true);
  await app.poll({ apps: [] });
  assert.match(app.nodes.get('desktopApps').children[0].textContent, /添加应用/);
});

test('left PiP and minimized bubble clear the vertical dock including the safe inset', async () => {
  const app = player();
  app.nodes.get('dockBar').getBoundingClientRect = () => ({ right: 80 });
  vm.runInContext("pipSide = 'left'", app.context);
  await app.poll({ pipDisplayId: 2, pipPackage: 'music' });
  assert.equal(vm.runInContext('pipPosX', app.context), 90);
  assert.equal(app.nodes.get('pipBubble').style.left, '90px');
});

test('home cancels active touch, pauses both streams and resumes without relaunching the main app', async () => {
  const app = player();
  await app.poll({ ...desktopHealth, pipDisplayId: 3, pipPackage: 'music' });
  const socket = app.socket();
  socket.open();
  socket.messages.length = 0;
  const screen = app.nodes.get('screen');
  screen.getBoundingClientRect = () => ({ left: 0, top: 0, width: 1280, height: 720 });
  const tap = { ...click, pointerId: 2, clientX: 640, clientY: 360 };
  const resume = () => app.nodes.get('desktopApps').children[0].handlers.click(click);
  resume();
  assert.match(screen.src, /^\/stream\?/);
  assert.match(app.nodes.get('pipScreen').src, /^\/stream2\?/);
  screen.handlers.pointerdown(tap);
  app.nodes.get('dockHomeBtn').handlers.click(click);
  screen.handlers.pointerup(tap);
  screen.handlers.pointerdown(tap);
  screen.handlers.error();
  await app.poll();
  assert.equal(screen.src, undefined);
  assert.equal(app.nodes.get('pipScreen').dataset.connected, '0');
  assert.equal(app.timers.size, 0);
  resume();
  assert.equal(app.nodes.get('desktop').hidden, true);
  assert.deepEqual(socket.messages.map(m => m.action), [0, 3]);
});

test('desktop waits for a confirmed package switch, handles rejection and suppresses duplicate taps', async () => {
  const app = player();
  await app.poll(desktopHealth);
  const socket = app.socket();
  socket.open();
  socket.messages.length = 0;
  const launch = () => app.nodes.get('desktopApps').children[1].handlers.click(click);
  launch();
  launch();
  assert.deepEqual(socket.messages, [{ type: 'launchApp', packageName: 'music' }]);
  assert.equal(app.nodes.get('desktop').hidden, false);
  socket.handlers.message({ data: JSON.stringify({ type: 'controlResult', command: 'launchApp', ok: false }) });
  assert.match(app.nodes.get('desktopHint').textContent, /无法打开/);
  launch();
  await app.poll({ currentPackage: 'music' });
  assert.equal(app.nodes.get('desktop').hidden, true);
  assert.equal(app.timers.size, 0);
  await app.poll();
  assert.equal(app.nodes.get('desktop').hidden, true);
});

test('player has no trial or membership offer', () => {
  assert.doesNotMatch(html, /每天可试用|会员不限时/);
});

test('fresh video hides overlay even before control opens; stopped service shows it', async () => {
  const app = player();
  await vm.runInContext('updateStats()', app.context);
  assert.equal(app.nodes.get('status').style.display, 'none');
  await app.poll({ running: false, frameSequence: 0, frameAgeMs: 10000 });
  assert.equal(app.nodes.get('status').style.display, 'block');
});

test('viewport fallback sends actual visible dimensions using POST', async () => {
  const app = player();
  for (const [width, height] of [[1280, 720], [390, 844], [1920, 480]]) {
    app.context.window.visualViewport.width = width;
    app.context.window.visualViewport.height = height;
    await vm.runInContext('reportViewport()', app.context);
    const request = app.requests.filter(item => item.url.startsWith('/viewport')).at(-1);
    assert.equal(request.options.method, 'POST');
    assert.match(request.url, new RegExp(`width=${width}&height=${height}`));
  }
});

test('standard player uses a native MJPEG image compatible with Intel browsers', () => {
  assert.match(html, /<img id="screen" src="\/stream"/);
  assert.match(html, /id="statusSubtitle">[^<]*悬浮小窗/);
  assert.doesNotMatch(html, /sessionBadge/);
});

test('a click with no pointer events forwards a tap without duplicating normal pointer taps', () => {
  const app = player();
  const screen = app.nodes.get('screen');
  const socket = new app.context.WebSocket();
  socket.readyState = app.context.WebSocket.OPEN;
  vm.runInContext('interactive = true', app.context);
  app.context.testSocket = socket;
  vm.runInContext('control = testSocket', app.context);
  const event = {
    clientX: 640, clientY: 360, pointerId: 9, preventDefault() {},
  };
  screen.getBoundingClientRect = () => ({ left: 0, top: 0, width: 1280, height: 720 });
  screen.handlers.click(event);
  assert.deepEqual(socket.messages.map(message => message.action), [0, 1]);
  socket.messages.length = 0;
  screen.handlers.pointerdown(event);
  screen.handlers.pointerup(event);
  screen.handlers.click(event);
  assert.deepEqual(socket.messages.map(message => message.action), [0, 1]);
});

test('pointer capture failure does not prevent forwarding touch', () => {
  const app = player();
  const screen = app.nodes.get('screen');
  const socket = new app.context.WebSocket();
  socket.readyState = app.context.WebSocket.OPEN;
  vm.runInContext('interactive = true', app.context);
  app.context.testSocket = socket;
  vm.runInContext('control = testSocket', app.context);
  screen.getBoundingClientRect = () => ({ left: 0, top: 0, width: 1280, height: 720 });
  screen.setPointerCapture = () => { throw new Error('unsupported'); };
  screen.handlers.pointerdown({ clientX: 640, clientY: 360, pointerId: 9, preventDefault() {} });
  assert.equal(socket.messages.length, 1);
  assert.equal(socket.messages[0].action, 0);
});

test('healthy polls and control events cannot cancel or postpone an MJPEG retry', async () => {
  const app = player();
  await app.poll();
  const screen = app.nodes.get('screen');
  screen.src = '/stream';
  screen.handlers.error();
  const [timer] = app.timers.keys();
  await app.poll({ frameSequence: 11 });
  app.socket().open();
  screen.handlers.error();
  app.socket().close();
  await app.poll({ frameSequence: 12 });
  assert.equal(app.nodes.get('status').style.display, 'block');
  assert.ok(app.timers.has(timer));
  assert.equal(screen.src, '/stream');
  app.fireTimer(2000);
  assert.match(screen.src, /^\/stream\?t=\d+$/);
  await app.poll();
  assert.equal(app.nodes.get('status').style.display, 'none');
});

test('an actual image load can cancel a redundant retry', async () => {
  const app = player();
  await app.poll();
  const screen = app.nodes.get('screen');
  screen.handlers.error();
  screen.handlers.load();
  assert.equal(app.timers.size, 0);
  assert.equal(app.nodes.get('status').style.display, 'none');
});

test('manual reconnect replaces a stuck socket and immediately reloads MJPEG only once', async () => {
  const app = player();
  await app.poll();
  const previous = app.socket();
  const screen = app.nodes.get('screen');
  screen.src = '/stream';
  screen.handlers.error();
  const requestCount = app.requests.length;
  app.nodes.get('reconnectBtn').handlers.click(click);
  assert.equal(previous.readyState, app.context.WebSocket.CLOSED);
  assert.notEqual(app.socket(), previous);
  assert.equal(app.timers.size, 0);
  assert.match(screen.src, /^\/stream\?t=\d+$/);
  assert.equal(app.requests.length, requestCount + 1);
  assert.match(app.requests.at(-1).url, /^\/health/);
});

test('cleared and stale frames keep the waiting overlay until fresh frames arrive', async () => {
  const app = player();
  for (const frameAgeMs of [-1, 10000]) {
    await app.poll({ frameAgeMs });
    assert.equal(app.nodes.get('status').style.display, 'block');
  }
  await app.poll({ frameAgeMs: 10 });
  assert.equal(app.nodes.get('status').style.display, 'none');
});

test('task rows survive identical health data and reflect main, PiP, label and list changes', async () => {
  const app = player();
  const drawer = app.nodes.get('appDrawerBody');
  const apps = [{ packageName: 'map', displayName: '地图', installed: true }];
  await app.poll({ recentPackages: ['map', 'music'], currentPackage: 'map', apps });
  app.nodes.get('dockTasksBtn').handlers.click(click);
  const first = drawer.children[0];
  await app.poll({ recentPackages: ['map', 'music'], apps: [{ ...apps[0] }], fps: 25 });
  assert.equal(drawer.children[0], first);
  const meta = index => drawer.children[index].children[0].children;
  await app.poll({ currentPackage: 'music' });
  assert.equal(meta(1)[2].textContent, '主屏');
  await app.poll({ pipDisplayId: 2, pipPackage: 'map' });
  assert.equal(meta(0)[2].textContent, '小窗');
  await app.poll({ apps: [{ ...apps[0], displayName: '导航' }] });
  assert.equal(meta(0)[1].textContent, '导航');
  await app.poll({ recentPackages: ['news', 'map', 'music'] });
  assert.equal(meta(0)[1].textContent, 'news');
});

test('notifications deduplicate, dismiss, time out and hide immediately when cleared', async () => {
  const app = player();
  const notification = { id: 1, appName: '导航', title: '提醒', text: '到达' };
  const visible = () => app.nodes.get('notifBanner').classList.contains('visible');
  await app.poll({ notification });
  assert.ok(visible());
  assert.equal(app.nodes.get('notifTitle').textContent, '提醒');
  assert.equal(app.nodes.get('notifText').textContent, '到达');
  app.nodes.get('notifClose').handlers.click(click);
  await app.poll();
  assert.ok(!visible());
  await app.poll({ notification: { id: 2 } });
  assert.ok(visible());
  app.fireTimer(6000);
  await app.poll();
  assert.ok(!visible());
  await app.poll({ notification: { id: 3 } });
  assert.ok(visible());
  await app.poll({ notification: undefined });
  assert.ok(!visible());
  assert.equal(app.timers.size, 0);
});

test('notification taps launch only advertised installed apps', async () => {
  const app = player();
  await app.poll({ apps: [
    { packageName: 'map', installed: true },
    { packageName: 'music', installed: false },
  ] });
  const socket = app.socket();
  socket.open();
  socket.messages.length = 0;
  for (const [id, packageName] of [[1, 'missing'], [2, 'music'], [3, 'map']]) {
    await app.poll({ notification: { id, packageName } });
    app.nodes.get('notifBody').handlers.click(click);
    assert.ok(!app.nodes.get('notifBanner').classList.contains('visible'));
  }
  assert.deepEqual(socket.messages, [{ type: 'launchApp', packageName: 'map' }]);
});

test('late audio response cannot attach after playback was stopped', async () => {
  const app = player();
  await vm.runInContext('updateStats()', app.context);
  let finishFetch;
  let cancelled = false;
  let requestedReader = false;
  app.context.fetch = () => new Promise(resolve => { finishFetch = resolve; });
  const pending = vm.runInContext('receivePcmAudio(2, audioGeneration)', app.context);
  vm.runInContext('stopBrowserAudio()', app.context);
  finishFetch({
    ok: true,
    body: {
      cancel: async () => { cancelled = true; },
      getReader: () => { requestedReader = true; },
    },
  });
  await pending;
  assert.equal(cancelled, true);
  assert.equal(requestedReader, false);
  assert.equal(vm.runInContext('audioReader', app.context), null);
});

test('stopping audio ignores an old read completing during a new session', async () => {
  const app = player();
  await vm.runInContext('updateStats()', app.context);
  let completeRead;
  let markReadStarted;
  const readStarted = new Promise(resolve => { markReadStarted = resolve; });
  app.context.fetch = async () => ({
    ok: true,
    body: { getReader: () => ({
      read: () => new Promise(resolve => {
        completeRead = resolve;
        markReadStarted();
      }),
      cancel: async () => {},
    }) },
  });
  vm.runInContext('audioContext = { close: async () => {} }', app.context);
  const pending = vm.runInContext('receivePcmAudio(2, audioGeneration)', app.context);
  await readStarted;
  vm.runInContext('stopBrowserAudio(); sound.textContent = "new session"', app.context);
  completeRead({ done: false, value: Uint8Array.from([1, 2, 3, 4]) });
  await pending;
  assert.equal(vm.runInContext('audioChunks.length', app.context), 0);
  assert.equal(app.nodes.get('sound').textContent, 'new session');
});
