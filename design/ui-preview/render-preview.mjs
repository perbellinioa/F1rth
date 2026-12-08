// Offline Chromium preview rendering and interaction checks. No npm dependencies.
// Run: node design/ui-preview/render-preview.mjs
import { spawn } from 'node:child_process';
import { mkdtemp, readFile, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import assert from 'node:assert/strict';

const directory = dirname(fileURLToPath(import.meta.url));
const profile = await mkdtemp(join(tmpdir(), 'hearth-design-'));
const browser = spawn('chromium', ['--headless', '--disable-gpu', '--no-first-run',
  '--no-default-browser-check', '--hide-scrollbars', '--remote-debugging-port=0',
  '--remote-debugging-address=127.0.0.1', `--user-data-dir=${profile}`, 'about:blank'],
  { stdio: ['ignore', 'ignore', 'pipe'] });
let browserErrors = '';
browser.stderr.on('data', data => browserErrors += data.toString());
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
let socket;
let sequence = 0;
const pending = new Map();
const scriptErrors = [];
const networkRequests = [];
function send(method, params = {}) {
  const id = ++sequence;
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => { pending.delete(id); reject(new Error(`Timed out: ${method}`)); }, 15000);
    pending.set(id, { resolve, reject, timeout });
    socket.send(JSON.stringify({ id, method, params }));
  });
}
async function evaluate(expression) {
  const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (result.exceptionDetails) throw new Error(JSON.stringify(result.exceptionDetails));
  return result.result.value;
}
async function click(id) { await evaluate(`document.getElementById(${JSON.stringify(id)}).click()`); }
async function viewport(width, height) {
  await send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: false });
  await pause(120);
}
async function screenshot(name, selector) {
  await pause(250); // Allow theme transitions to settle before recording.
  const metrics = await send('Page.getLayoutMetrics');
  const size = metrics.cssContentSize;
  const clip = selector ? await evaluate(`(() => {
    const r = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect();
    return { x: r.left + scrollX, y: r.top + scrollY, width: r.width, height: r.height, scale: 1 };
  })()`) : { x: 0, y: 0, width: size.width, height: size.height, scale: 1 };
  const result = await send('Page.captureScreenshot', {
    format: 'png', captureBeyondViewport: true, clip
  });
  await writeFile(join(directory, name), Buffer.from(result.data, 'base64'));
  console.log(`Rendered ${name} (${Math.round(clip.width)} × ${Math.round(clip.height)})`);
}
try {
  let port;
  for (let i = 0; i < 100; i++) {
    try { port = Number((await readFile(join(profile, 'DevToolsActivePort'), 'utf8')).split('\n')[0]); break; }
    catch { if (browser.exitCode !== null) throw new Error(browserErrors); await pause(100); }
  }
  if (!port) throw new Error('Chromium did not start: ' + browserErrors);
  const targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  socket = new WebSocket(targets.find(target => target.type === 'page').webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.addEventListener('open', resolve, { once: true }); socket.addEventListener('error', reject, { once: true }); });
  socket.addEventListener('message', event => {
    const message = JSON.parse(event.data);
    if (message.method === 'Runtime.exceptionThrown') scriptErrors.push(message.params);
    if (message.method === 'Network.requestWillBeSent') networkRequests.push(message.params.request.url);
    if (!message.id) return;
    const task = pending.get(message.id);
    if (!task) return;
    pending.delete(message.id); clearTimeout(task.timeout);
    if (message.error) task.reject(new Error(JSON.stringify(message.error)));
    else task.resolve(message.result);
  });
  await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
  await viewport(1680, 1360);
  await send('Page.navigate', { url: pathToFileURL(join(directory, 'index.html')).href });
  for (let i = 0; i < 100; i++) {
    if (await evaluate('document.readyState === "complete" && typeof state !== "undefined"')) break;
    await pause(50);
  }
  assert.equal(await evaluate('typeof state'), 'object', 'Mockup script initialized');
  await pause(250);
  assert.equal(await evaluate('document.documentElement.scrollWidth <= innerWidth'), true, 'No horizontal overflow on desktop');
  assert.equal(await evaluate('document.querySelectorAll(".code-grid span").length'), 8, 'All eight code groups visible');
  await screenshot('overview-light.png');
  await click('theme-toggle'); await pause(250);
  assert.equal(await evaluate('document.body.classList.contains("dark")'), true);
  await screenshot('overview-dark.png');
  await click('theme-toggle');
  await click('nearby-toggle');
  assert.equal(await evaluate('document.getElementById("peer-list").hidden'), true);
  assert.equal(await evaluate('state.nearby'), false);
  await click('nearby-toggle');
  assert.equal(await evaluate('document.getElementById("settings-overlay").hidden'), false);
  await screenshot('nearby-settings.png', '#nearby-phone');
  await evaluate(`document.getElementById('nickname').value = 'cedar'; document.querySelector('[data-minutes="15"]').click()`);
  await click('save-settings');
  assert.equal(await evaluate('state.handle'), 'cedar');
  assert.equal(await evaluate('state.minutes'), 15);
  assert.equal(await evaluate('state.nearby'), true);
  await evaluate(`document.querySelector('[data-peer="Nora"]').click()`);
  assert.equal(await evaluate('state.outgoing'), true);
  await click('accept-request'); await click('approve-code');
  assert.equal(await evaluate('document.getElementById("approval-state").hidden'), false);
  assert.equal(await evaluate('document.getElementById("simulate-approval").hidden'), false);
  assert.equal(await evaluate(`document.querySelector('[data-scene="verify"]').classList.contains('selected')`), true, 'Local approval remains on verification screen');
  await click('simulate-approval');
  assert.equal(await evaluate(`document.querySelector('[data-scene="chat"]').classList.contains('selected')`), true);
  await evaluate('document.getElementById("message-input").value = "<b>Tea instead?</b>"; document.getElementById("message-form").requestSubmit()');
  assert.equal(await evaluate('document.querySelector(".bubble-row:last-child .bubble").textContent'), '<b>Tea instead?</b>');
  assert.equal(await evaluate('document.querySelector(".bubble-row:last-child .bubble b")'), null, 'Draft is treated as text, never HTML');
  assert.equal(await evaluate('document.getElementById("message-input").value'), '');
  // Use friendly example copy after the HTML-escaping regression check.
  await evaluate('document.querySelector(".bubble-row:last-child .bubble").textContent = "Tea instead? 🍵"');
  await evaluate('document.querySelectorAll(".toast").forEach(el => el.remove())');
  await viewport(430, 932); await pause(200);
  assert.equal(await evaluate('document.documentElement.scrollWidth <= innerWidth'), true, 'No horizontal overflow on mobile');
  await screenshot('conversation-mobile.png', '#chat-phone');
  await click('chat-end');
  assert.equal(await evaluate('document.getElementById("end-overlay").hidden'), false);
  await click('confirm-end');
  assert.equal(await evaluate('state.verified'), false);
  assert.equal(await evaluate('document.querySelectorAll(".bubble").length'), 0);
  assert.equal(await evaluate('document.getElementById("message-input").disabled'), true);
  await click('notification-stop');
  assert.equal(await evaluate('state.nearby'), false);
  assert.deepEqual(scriptErrors, [], 'No browser JavaScript errors');
  assert.equal(networkRequests.every(url => url.startsWith('file:') || url.startsWith('data:')), true, 'No external network requests');
  const results = {
    result: 'PASS', checkedAt: new Date().toISOString(),
    checks: ['Desktop/mobile layout without horizontal overflow', 'Eight verification groups',
      'Light/dark theme', 'Nearby stop/start and settings', 'Handle and duration editing',
      'Outgoing request navigation', 'Local approval waits for simulated remote approval',
      'Sample send and safe text rendering', 'End clears mock messages and disables composer',
      'Notification stop control', 'No JavaScript exceptions', 'No external network requests'],
    scope: 'HTML concept only; not Android, Bluetooth, cryptographic, or accessibility acceptance testing.'
  };
  await writeFile(join(directory, 'preview-checks.json'), JSON.stringify(results, null, 2) + '\n');
  console.log('PASS: offline preview rendering and interaction checks.');
} finally {
  socket?.close();
  for (const task of pending.values()) clearTimeout(task.timeout);
  const exit = new Promise(resolve => browser.once('exit', resolve));
  browser.kill('SIGTERM');
  await Promise.race([exit, pause(2500)]);
  if (browser.exitCode === null) { browser.kill('SIGKILL'); await pause(150); }
  await rm(profile, { recursive: true, force: true });
}
