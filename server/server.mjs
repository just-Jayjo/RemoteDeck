// RemoteDeck server: lets the Android app control this PC over Tailscale.
// One file on purpose. Sections: config, http helpers, system, models, opencode, claude, routes.
import http from 'node:http';
import os from 'node:os';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn, execFile, spawnSync } from 'node:child_process';
import QRCode from 'qrcode';
import { fileURLToPath } from 'node:url';
import { listSessions, getSessionMessages, query, deleteSession, renameSession } from '@anthropic-ai/claude-agent-sdk';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const CONFIG_PATH = path.join(HERE, 'config.json');

// ---------- chat images ----------
// Phone → PC: images attached to a chat message are saved here (Claude also gets them inline; OpenCode reads the path).
// PC → phone: /api/image serves image files under the Coding folder, so pictures in chats show on the phone.
const UPLOADS = path.join(HERE, 'uploads');
const IMG_EXT = /\.(png|jpe?g|webp|gif|bmp)$/i;
const IMG_NOTE = '[附圖]'; // marks an attached-image line in the prompt text; the phone shows it as a picture
function saveImages(images) {
  if (!Array.isArray(images) || !images.length) return [];
  fs.mkdirSync(UPLOADS, { recursive: true });
  return images.slice(0, 6).map((im, i) => {
    const mime = /^image\/(png|jpeg|webp|gif)$/.test(im.mime) ? im.mime : 'image/jpeg';
    const data = String(im.data || '').replace(/^data:[^,]+,/, '');
    if (data.length > 12_000_000) throw new Error(t('圖片太大', 'Image too large'));
    const file = path.join(UPLOADS, `${Date.now()}-${i}.${mime.split('/')[1].replace('jpeg', 'jpg')}`);
    fs.writeFileSync(file, Buffer.from(data, 'base64'));
    return { file, mime, data };
  });
}
const FILE_NOTE = '[附件]'; // marks an attached-file line; the AI opens the file with its own tools
/** Files from the phone (documents, zips…): saved under uploads/, one marked path line each is added to the prompt. */
function withFiles(body) {
  const files = Array.isArray(body.files) ? body.files.slice(0, 6) : [];
  if (!files.length) return body;
  fs.mkdirSync(UPLOADS, { recursive: true });
  const lines = files.map((f, i) => {
    const data = String(f.data || '').replace(/^data:[^,]+,/, '');
    if (data.length > 28_000_000) throw new Error(t('檔案太大（上限 20 MB）', 'File too large (20 MB max)'));
    const name = String(f.name || `file-${i}`).replace(/[\\/:*?"<>|\x00-\x1f]/g, '_').slice(-120) || `file-${i}`;
    const dir = path.join(UPLOADS, `${Date.now()}-${i}`); fs.mkdirSync(dir, { recursive: true });
    const file = path.join(dir, name);
    fs.writeFileSync(file, Buffer.from(data, 'base64'));
    return `${FILE_NOTE} ${file}`;
  });
  const note = t('（上面［附件］是使用者從手機傳來的檔案，請用你的工具打開來看。）', '(The [附件] lines above are files the user sent from the phone; open them with your tools.)');
  return { ...body, text: [body.text || '', ...lines, note].filter(Boolean).join('\n') };
}
/** Text sent to the agent: the user's words plus one marked line per attached image (absolute path). */
function withImageNotes(text, saved) {
  return [text || '', ...saved.map((x) => `${IMG_NOTE} ${x.file}`)].filter(Boolean).join('\n');
}
/** User text → parts: marked image lines become image parts, the rest stays text. */
function textWithImages(text) {
  const parts = []; const keep = [];
  for (const line of String(text || '').split('\n')) {
    const m = line.match(/^\[附圖\]\s*(?:請用 read 工具看這張圖：)?(.+)$/);
    const f = line.match(/^\[附件\]\s*(.+)$/);
    if (m && IMG_EXT.test(m[1].trim())) parts.push({ type: 'image', src: m[1].trim() });
    else if (f) keep.push('📎 ' + path.basename(f[1].trim()));
    else if (!line.startsWith('（上面［附圖］') && !line.startsWith('（上面［附件］') && !line.startsWith('(The [附件]')) keep.push(line); // our note to the AI, not something the user typed
  }
  const t = keep.join('\n').trim();
  return t ? [{ type: 'text', text: t }, ...parts] : parts;
}
/** Inline base64 image (Claude history) → cached file path the phone can fetch through /api/image. */
function cacheInlineImage(src) {
  try {
    const data = src?.data; if (!data) return null;
    const ext = (src.media_type || 'image/png').split('/')[1].replace('jpeg', 'jpg');
    const dir = path.join(UPLOADS, 'cache'); fs.mkdirSync(dir, { recursive: true });
    const file = path.join(dir, crypto.createHash('sha1').update(data).digest('hex').slice(0, 16) + '.' + ext);
    if (!fs.existsSync(file)) fs.writeFileSync(file, Buffer.from(data, 'base64'));
    return file;
  } catch { return null; }
}
function imageAllowed(p) {
  const full = path.resolve(String(p || ''));
  // Only images inside the project folders (or the shared transfer folder) can be fetched by the phone.
  const roots = [...CFG.projects, SHARE_DIR].map((r) => path.resolve(r).toLowerCase() + '\\');
  return IMG_EXT.test(full) && roots.some((r) => full.toLowerCase().startsWith(r)) && fs.existsSync(full);
}

// ---------- config ----------
function loadConfig() {
  let cfg = {};
  if (fs.existsSync(CONFIG_PATH)) cfg = JSON.parse(fs.readFileSync(CONFIG_PATH, 'utf8'));
  const defaults = {
    port: 7420,
    token: crypto.randomBytes(18).toString('base64url'),
    opencodePort: 4196,
    opencodePassword: crypto.randomBytes(18).toString('base64url'),
    // Directories offered when starting a new conversation from the phone.
    // The first one is also where new conversations start by default. Edit config.json to add more.
    projects: [os.homedir()],
    // Optional local AI models shown on the main menu: { id, name, port, start: "path to a .bat that starts it" }.
    models: [],
    // AI tools offered on the phone (only if installed). Switched in the RemoteDeck window.
    tools: { opencode: true, claude: true, codex: true },
    // Tailscale CGNAT range + IPv6 range + loopback. LAN addresses are refused on purpose.
    allowLan: false,
  };
  const merged = { ...defaults, ...cfg };
  fs.writeFileSync(CONFIG_PATH, JSON.stringify(merged, null, 2));
  return merged;
}
const CFG = loadConfig();
// Messages shown on the phone follow the phone's language (sent as X-Lang); English by default.
let UI_LANG = 'en';
const t = (zh, en) => (UI_LANG === 'zh' ? zh : en);
const VERSION = JSON.parse(fs.readFileSync(path.join(HERE, 'package.json'), 'utf8')).version;
const ROOT = CFG.projects[0] || os.homedir(); // default working folder

// Mirror console output into server.log (UTF-8) so the hidden, auto-started server can be inspected.
const LOG_PATH = path.join(HERE, 'server.log');
for (const level of ['log', 'error']) {
  const orig = console[level].bind(console);
  console[level] = (...args) => {
    orig(...args);
    const line = args.map((a) => (a instanceof Error ? a.stack : typeof a === 'string' ? a : JSON.stringify(a))).join(' ');
    try { fs.appendFileSync(LOG_PATH, `[${new Date().toISOString()}] ${line}\n`); } catch {}
  };
}

// ---------- http helpers ----------
function send(res, code, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(body);
}
async function readBody(req) {
  const chunks = [];
  for await (const c of req) chunks.push(c);
  const s = Buffer.concat(chunks).toString('utf8');
  return s ? JSON.parse(s) : {};
}
function ipAllowed(addr) {
  const a = (addr || '').replace(/^::ffff:/, '');
  if (a === '127.0.0.1' || a === '::1') return true;
  if (a.toLowerCase().startsWith('fd7a:115c:a1e0:')) return true;
  const m = a.match(/^(\d+)\.(\d+)\.(\d+)\.(\d+)$/);
  if (!m) return false;
  const [o1, o2] = [Number(m[1]), Number(m[2])];
  if (o1 === 100 && o2 >= 64 && o2 <= 127) return true; // Tailscale 100.64.0.0/10
  if (CFG.allowLan && (o1 === 192 && o2 === 168 || o1 === 10)) return true;
  return false;
}
const refusalSeen = new Map();
/** Logs refused connections (at most once a minute per IP and reason) so failed pairing can be diagnosed from server.log. */
function logRefusal(ip, why) {
  const k = ip + why.split(' ')[0], now = Date.now();
  if (now - (refusalSeen.get(k) || 0) < 60000) return;
  refusalSeen.set(k, now);
  console.log(`拒絕連線 ${ip}：${why}`);
}
function tokenOk(req) {
  const h = req.headers['authorization'] || '';
  const t = h.startsWith('Bearer ') ? h.slice(7) : '';
  const a = Buffer.from(t), b = Buffer.from(CFG.token);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}
function run(cmd, args, opts = {}) {
  return new Promise((resolve) => {
    execFile(cmd, args, { windowsHide: true, timeout: 15000, ...opts }, (err, stdout, stderr) =>
      resolve({ ok: !err, stdout: String(stdout || ''), stderr: String(stderr || '') }));
  });
}
function portOpen(port) {
  return new Promise((resolve) => {
    const s = net.connect({ port, host: '127.0.0.1' });
    s.setTimeout(800);
    s.on('connect', () => { s.destroy(); resolve(true); });
    s.on('timeout', () => { s.destroy(); resolve(false); });
    s.on('error', () => resolve(false));
  });
}
async function pidsOnPort(port) {
  const r = await run('netstat', ['-ano', '-p', 'TCP']);
  const pids = new Set();
  for (const line of r.stdout.split(/\r?\n/)) {
    const p = line.trim().split(/\s+/);
    if (p.length >= 5 && p[1].endsWith(':' + port) && /LISTEN/i.test(p[3])) pids.add(p[4]);
  }
  return [...pids];
}
const clip = (s, n = 4000) => (s && s.length > n ? s.slice(0, n) + '\n…（已截斷）' : s || '');

// ---------- events (SSE to the app) ----------
const clients = new Set();
// Session lists are polled every 2-5 s by each open phone/tablet while a chat is open; Claude's list means reading
// ~60 transcript files. Keep each list for 1.5 s and share in-flight requests; any change event drops the cache.
const sessCache = new Map();
function cachedSessions(name, b) {
  const c = sessCache.get(name);
  if (c && Date.now() - c.at < 1500) return c.p;
  const p = b.sessions();
  sessCache.set(name, { at: Date.now(), p });
  p.catch(() => sessCache.delete(name));
  return p;
}
function emit(ev) {
  if (ev && ev.backend) sessCache.delete(ev.backend);
  const line = `data: ${JSON.stringify(ev)}\n\n`;
  for (const c of clients) c.write(line);
}
setInterval(() => { for (const c of clients) c.write(': ping\n\n'); }, 20000);

// ---------- AI finished / keep the PC awake while AI works ----------
// 'done' events let the phone notify "reply ready" while the app is in the background (its watch service only
// connects while a task runs). Windows idle-hibernates after 15 min without keyboard/mouse; an AI task started
// from the phone gives no such input, so while anything is busy the input helper holds ES_SYSTEM_REQUIRED.
async function sessionTitle(backend, sid) {
  try { return (await cachedSessions(backend, BACKENDS[backend])).find((x) => x.id === sid)?.title || ''; } catch { return ''; }
}
async function emitDone(backend, sid, error) {
  emit({ type: 'done', backend, sessionId: sid, title: await sessionTitle(backend, sid), error: error ? clip(String(error), 120) : undefined });
}
const ocWasBusy = new Set();
const ocCheckTimers = new Map();
// OpenCode: after a change event, look again 1.5 s later; busy -> idle means the reply is finished.
function ocCheckDone(sid) {
  clearTimeout(ocCheckTimers.get(sid));
  ocCheckTimers.set(sid, setTimeout(async () => {
    ocCheckTimers.delete(sid);
    try {
      const active = (await ocApi('GET', '/api/session/active')).data || {};
      if (active[sid]) ocWasBusy.add(sid);
      else if (ocWasBusy.delete(sid)) emitDone('opencode', sid);
    } catch { /* OpenCode closed */ }
  }, 1500));
}
async function busyInfo() {
  let busy = 0, pending = 0;
  for (const r of cl.runs.values()) if (r.busy) busy++;
  pending += cl.pending.size;
  if (ocWasBusy.size || oc.pending.size) {
    try { busy += Object.keys((await ocApi('GET', '/api/session/active')).data || {}).length; } catch { /* closed */ }
    pending += oc.pending.size;
  }
  return { busy, pending };
}
let keptAwake = false;
setInterval(async () => {
  const { busy } = await busyInfo().catch(() => ({ busy: 0 }));
  const want = busy > 0;
  if (want !== keptAwake) { keptAwake = want; try { inputHelper().stdin.write(`awake ${want ? 1 : 0}\n`); } catch { /* helper missing */ } }
}, 30000);

// ---------- system ----------
let lastCpu = os.cpus();
function cpuPercent() {
  const now = os.cpus();
  let idle = 0, total = 0;
  now.forEach((c, i) => {
    const p = lastCpu[i]?.times || c.times;
    const d = (k) => c.times[k] - p[k];
    const t = d('user') + d('nice') + d('sys') + d('idle') + d('irq');
    total += t; idle += d('idle');
  });
  lastCpu = now;
  return total > 0 ? Math.round(100 * (1 - idle / total)) : 0;
}
async function gpuInfo() {
  const r = await run('nvidia-smi', ['--query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu', '--format=csv,noheader,nounits']);
  if (!r.ok) return null;
  const [name, util, used, total, temp] = r.stdout.trim().split(/\s*,\s*/);
  return { name, util: +util, memUsedMB: +used, memTotalMB: +total, tempC: +temp };
}
// Wake-on-LAN target: the wired adapter's MAC + its LAN broadcast. The phone caches this while the PC is awake.
function wolInfo() {
  for (const [name, list] of Object.entries(os.networkInterfaces())) {
    for (const i of list || []) {
      if (i.family !== 'IPv4' || i.internal || !/^(192\.168|10\.|172\.(1[6-9]|2\d|3[01]))/.test(i.address)) continue;
      if (/vmware|virtual|vEthernet|tailscale/i.test(name) || i.mac.startsWith('00:50:56')) continue;
      const ip = i.address.split('.').map(Number), mask = i.netmask.split('.').map(Number);
      const broadcast = ip.map((o, k) => (o | (~mask[k] & 255))).join('.');
      return { mac: i.mac, lanIp: i.address, broadcast, adapter: name };
    }
  }
  return null;
}
// ---- Remote keyboard/mouse: input\RemoteInput.exe (C#, SendInput) kept running, fed one command per line ----
// A compiled helper instead of PowerShell Add-Type: antivirus (AMSI) blocks the PowerShell version.
const INPUT_EXE = path.join(HERE, 'input', 'RemoteInput.exe');
let inputProc = null;
function inputHelper() {
  if (inputProc && inputProc.exitCode === null && !inputProc.killed) return inputProc;
  inputProc = spawn(INPUT_EXE, [], { stdio: ['pipe', 'ignore', 'pipe'], windowsHide: true });
  inputProc.stderr.on('data', (d) => console.error('input:', d.toString().trim()));
  inputProc.on('exit', () => { inputProc = null; });
  inputProc.on('error', (e) => { console.error('input helper:', e.message); inputProc = null; });
  return inputProc;
}
const N = '(?:0|1|0?\\.\\d+|1\\.0+)';
const INPUT_RX = new RegExp(`^(?:move ${N} ${N}|(?:down|up) (?:left|right|middle)|click ${N} ${N} (?:left|right|middle)(?: 2)?|scroll -?\\d+(?:\\.\\d+)?(?: -?\\d+(?:\\.\\d+)?)?|key \\d{1,3} (?:down|up)|tap \\d{1,3}(?: \\d{1,3}){0,3}|text [A-Za-z0-9+/=]{1,8000})$`);
function sendInput(cmds) {
  const ok = cmds.filter((c) => typeof c === 'string' && INPUT_RX.test(c));
  if (!ok.length) return 0;
  inputHelper().stdin.write(ok.join('\n') + '\n');
  return ok.length;
}

// ---- Live view: one ffmpeg process streams MJPEG frames (2 fps, 1024 px, ~50 KB) while someone is watching.
// Each /api/screenshot?q=live returns the newest frame immediately instead of paying ~2 s of ffmpeg start-up.
// The stream stops 8 s after the last request, so nothing runs (or costs data) when nobody looks.
const live = { proc: null, frame: null, buf: Buffer.alloc(0), lastAsk: 0, waiters: [] };
function liveStart() {
  if (live.proc) return;
  live.buf = Buffer.alloc(0);
  live.proc = spawn('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-f', 'gdigrab', '-framerate', '2', '-i', 'desktop',
    '-vf', "scale='min(1024,iw)':-2", '-q:v', '12', '-f', 'mjpeg', 'pipe:1'], { stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true });
  live.proc.stdout.on('data', (chunk) => {
    live.buf = Buffer.concat([live.buf, chunk]);
    // JPEG frames run from FFD8 to FFD9; entropy data byte-stuffs FF, so FFD9 only appears at a frame's end.
    for (;;) {
      const soi = live.buf.indexOf(Buffer.from([0xff, 0xd8]));
      if (soi < 0) { live.buf = Buffer.alloc(0); break; }
      const eoi = live.buf.indexOf(Buffer.from([0xff, 0xd9]), soi + 2);
      if (eoi < 0) { if (soi > 0) live.buf = live.buf.subarray(soi); break; }
      live.frame = live.buf.subarray(soi, eoi + 2);
      live.buf = live.buf.subarray(eoi + 2);
      for (const w of live.waiters.splice(0)) w(live.frame);
    }
  });
  live.proc.on('exit', () => { live.proc = null; });
}
setInterval(() => { if (live.proc && Date.now() - live.lastAsk > 8000) { live.proc.kill(); live.proc = null; live.frame = null; } }, 2000);
function liveFrame() {
  live.lastAsk = Date.now();
  liveStart();
  if (live.frame) return Promise.resolve(live.frame);
  return new Promise((resolve, reject) => {
    live.waiters.push(resolve);
    setTimeout(() => reject(new Error(t('即時畫面逾時', 'Screen capture timed out'))), 8000);
  });
}

/** hq=false (default) is tuned for mobile data: 1280 px, JPEG q10, about 70–120 KB. hq=true: 1920 px, q5, about 250–350 KB. */
async function screenshot(hq = false, live = false) {
  const out = path.join(os.tmpdir(), 'remotedeck-shot.jpg');
  // ffmpeg gdigrab instead of a PowerShell screen grab: antivirus (AMSI) blocks the PowerShell version.
  try { fs.unlinkSync(out); } catch {}
  const r = await run('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-probesize', '32', '-analyzeduration', '0', '-framerate', '1', '-f', 'gdigrab', '-i', 'desktop', '-frames:v', '1', '-vf', hq ? "scale='min(1920,iw)':-2" : live ? "scale='min(1024,iw)':-2" : "scale='min(1280,iw)':-2", '-q:v', hq ? '5' : live ? '12' : '10', '-y', out]);
  if (!r.ok || !fs.existsSync(out)) throw new Error(t('截圖失敗：', 'Screenshot failed: ') + clip(r.stderr, 200));
  return fs.readFileSync(out);
}
// ---------- home wake relay ----------
// An old phone left at home on Wi-Fi (RemoteDeck "家中喚醒中繼" on) reports its Tailscale address here while the PC
// is awake. The phone outside reads it from /api/status, so when the PC sleeps it can ask the relay to send the
// Wake-on-LAN packet inside the home network (a WoL packet cannot come in from the internet).
const RELAY_PATH = path.join(HERE, 'relay.json');
let relay = (() => { try { return JSON.parse(fs.readFileSync(RELAY_PATH, 'utf8')); } catch { return null; } })();
function setRelay(addr, name) {
  if (typeof addr !== 'string' || !/^100\.\d+\.\d+\.\d+:\d{2,5}$/.test(addr)) throw new Error(t('中繼位址格式不對', 'Invalid relay address'));
  relay = { addr, name: String(name || '').slice(0, 60), seen: Date.now() };
  try { fs.writeFileSync(RELAY_PATH, JSON.stringify(relay)); } catch {}
  return { ok: true };
}

// New-version check: the PC asks GitHub once a day (the phone never does, so it stays off the network).
// Set "updateCheck": false in config.json to turn it off.
const RELEASES = 'https://api.github.com/repos/just-Jayjo/RemoteDeck/releases/latest';
let latest = null;
async function checkLatest() {
  if (CFG.updateCheck === false) return;
  try {
    const r = await fetch(RELEASES, { headers: { 'User-Agent': 'RemoteDeck', Accept: 'application/vnd.github+json' }, signal: AbortSignal.timeout(15000) });
    if (!r.ok) return;
    const j = await r.json();
    const apk = (j.assets || []).find((a) => /\.apk$/i.test(a.name));
    const zip = (j.assets || []).find((a) => /windows.*\.zip$/i.test(a.name));
    latest = { version: String(j.tag_name || '').replace(/^v/, ''), url: j.html_url, apk: apk?.browser_download_url || null, zip: zip?.browser_download_url || null };
  } catch { /* offline: try again tomorrow */ }
}
setTimeout(checkLatest, 30_000);
setInterval(checkLatest, 24 * 3600_000);

async function status() {
  const models = await Promise.all(CFG.models.map(async (m) => ({ id: m.id, name: m.name, port: m.port, running: await portOpen(m.port) })));
  return {
    host: os.hostname(),
    uptimeSec: Math.round(os.uptime()),
    cpu: cpuPercent(),
    ramUsedMB: Math.round((os.totalmem() - os.freemem()) / 1048576),
    ramTotalMB: Math.round(os.totalmem() / 1048576),
    gpu: await gpuInfo(),
    models,
    opencode: { running: await portOpen(CFG.opencodePort) },
    backends: enabledTools(),
    version: VERSION,
    latest,
    projects: CFG.projects,
    wol: wolInfo(),
    relay,
  };
}

// ---------- local models ----------
async function modelStart(m) {
  if (await portOpen(m.port)) return { ok: true, already: true };
  if (!fs.existsSync(m.start)) return { ok: false, error: t('找不到啟動檔：', 'Start file not found: ') + m.start };
  spawn('cmd.exe', ['/c', 'start', '""', '/min', m.start], { detached: true, stdio: 'ignore', cwd: path.dirname(m.start) }).unref();
  return { ok: true };
}
async function modelStop(m) {
  const pids = await pidsOnPort(m.port);
  for (const pid of pids) await run('taskkill', ['/PID', pid, '/T', '/F']);
  return { ok: true, killed: pids.length };
}
async function modelChat(m, body, res) {
  let modelId = body.model;
  if (!modelId) {
    try {
      const r = await fetch(`http://127.0.0.1:${m.port}/v1/models`);
      modelId = (await r.json()).data?.[0]?.id;
    } catch { /* fall through */ }
  }
  const upstream = await fetch(`http://127.0.0.1:${m.port}/v1/chat/completions`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ model: modelId || 'local', messages: body.messages, stream: true }),
  });
  res.writeHead(upstream.status, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache' });
  for await (const chunk of upstream.body) res.write(chunk);
  res.end();
}

// ---------- OpenCode backend ----------
const oc = {
  proc: null,
  base: `http://127.0.0.1:${CFG.opencodePort}`,
  auth: 'Basic ' + Buffer.from('opencode:' + CFG.opencodePassword).toString('base64'),
  pending: new Map(), // id -> unified pending item
};
// Prefer the real exe so no shell is involved; fall back to the npm shim on PATH.
const OPENCODE_EXE = [path.join(process.env.APPDATA || '', 'npm', 'node_modules', '@opencode', 'cli', 'bin', 'opencode.exe')].find((p) => fs.existsSync(p));
// Which AI tools this PC has. The app hides the tab of a tool that is not installed (other people's PCs).
// Claude Code engine. The SDK ships its own 300+ MB copy; the Windows package leaves it out and uses the Claude
// Code the user already installed (npm or the native installer). undefined = let the SDK use its bundled copy.
const CLAUDE_EXE = (() => {
  if (fs.existsSync(path.join(HERE, 'node_modules', '@anthropic-ai', 'claude-agent-sdk-win32-x64', 'claude.exe'))) return undefined;
  const found = [];
  const w = spawnSync('where', ['claude.exe'], { windowsHide: true });
  if (w.status === 0) found.push(...w.stdout.toString().split(/\r?\n/).map((x) => x.trim()));
  found.push(path.join(os.homedir(), '.local', 'bin', 'claude.exe'),
    path.join(process.env.APPDATA || '', 'npm', 'node_modules', '@anthropic-ai', 'claude-code', 'bin', 'claude.exe'));
  return found.find((p) => p && fs.existsSync(p)) || null;
})();
const CLAUDE_OPTS = CLAUDE_EXE ? { pathToClaudeCodeExecutable: CLAUDE_EXE } : {};
const INSTALLED = {
  opencode: !!OPENCODE_EXE || spawnSync('where', ['opencode'], { windowsHide: true }).status === 0,
  claude: CLAUDE_EXE !== null && fs.existsSync(path.join(os.homedir(), '.claude')),
};
// Which tools the phone gets a tab for: installed on this PC and switched on in RemoteDeck.exe (config.json "tools").
function enabledTools() { return Object.fromEntries(Object.keys(INSTALLED).map((k) => [k, !!INSTALLED[k] && CFG.tools?.[k] !== false])); }
async function ocEnsure() {
  if (await portOpen(CFG.opencodePort)) { ocEvents(); return; }
  oc.proc = spawn(OPENCODE_EXE || 'opencode', ['serve', '--port', String(CFG.opencodePort), '--hostname', '127.0.0.1'], {
    cwd: ROOT, shell: !OPENCODE_EXE, windowsHide: true, stdio: 'ignore',
    env: { ...process.env, OPENCODE_SERVER_PASSWORD: CFG.opencodePassword },
  });
  oc.proc.on('exit', () => { oc.proc = null; });
  for (let i = 0; i < 40; i++) {
    await new Promise((r) => setTimeout(r, 500));
    if (await portOpen(CFG.opencodePort)) { ocEvents(); return; }
  }
  throw new Error(t('OpenCode 伺服器啟動逾時', 'OpenCode did not start in time'));
}
/**
 * The models the OpenCode desktop app shows in its picker: the ones marked "show" in its model settings, its
 * recent ones, the configured default, and every model of a provider written by hand in opencode.json
 * (local servers, cloud providers). Models marked "hide" are left out. Returns null if the desktop settings can't be read.
 */
function ocVisibleModels() {
  try {
    const keep = new Set();
    const g = JSON.parse(fs.readFileSync(path.join(process.env.APPDATA || '', 'ai.opencode.desktop', 'opencode.global.dat'), 'utf8'));
    const m = JSON.parse(g.model || '{}');
    const hidden = new Set();
    for (const u of m.user || []) (u.visibility === 'hide' ? hidden : keep).add(`${u.providerID}/${u.modelID}`);
    for (const u of m.recent || []) keep.add(`${u.providerID}/${u.modelID}`);
    try {
      const c = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.config', 'opencode', 'opencode.json'), 'utf8'));
      if (c.model) keep.add(c.model);
      for (const [pid, prov] of Object.entries(c.provider || {})) for (const mid of Object.keys(prov.models || {})) keep.add(`${pid}/${mid}`);
    } catch {}
    for (const h of hidden) keep.delete(h);
    return keep;
  } catch { return null; }
}

async function ocApi(method, p, body) {
  await ocEnsure();
  const r = await fetch(oc.base + p, {
    method,
    headers: { Authorization: oc.auth, ...(body ? { 'Content-Type': 'application/json' } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await r.text();
  if (!r.ok) throw new Error(`OpenCode ${r.status}: ${clip(text, 300)}`);
  return text ? JSON.parse(text) : {};
}
let ocEventsRunning = false;
async function ocEvents() {
  if (ocEventsRunning) return;
  ocEventsRunning = true;
  while (true) {
    try {
      const r = await fetch(oc.base + '/api/event', { headers: { Authorization: oc.auth } });
      let buf = '';
      const dec = new TextDecoder(); // streaming decode so a multi-byte character split across chunks stays intact
      for await (const chunk of r.body) {
        buf += dec.decode(chunk, { stream: true });
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const block = buf.slice(0, i); buf = buf.slice(i + 2);
          const dataLine = block.split('\n').find((l) => l.startsWith('data: '));
          if (dataLine) ocHandleEvent(JSON.parse(dataLine.slice(6)));
        }
      }
    } catch { /* reconnect below */ }
    if (!(await portOpen(CFG.opencodePort))) { ocEventsRunning = false; return; }
    await new Promise((r) => setTimeout(r, 2000));
  }
}
function ocPermToPending(p) {
  const detail = [p.message, ...(p.resources || [])].filter(Boolean).join('\n');
  return {
    id: p.id, backend: 'opencode', sessionId: p.sessionID, kind: 'permission',
    title: t(`OpenCode 要執行：${p.action}`, `OpenCode wants to run: ${p.action}`), detail: clip(detail, 1500),
    options: [{ id: 'once', label: t('允許一次', 'Allow once') }, { id: 'always', label: t('一律允許', 'Always allow') }, { id: 'reject', label: t('拒絕', 'Deny') }],
  };
}
function ocFormToPending(f) {
  return {
    id: f.id, backend: 'opencode', sessionId: f.sessionID, kind: 'form', title: f.title || t('OpenCode 有問題要問你', 'OpenCode has a question'),
    fields: (f.fields || []).filter((x) => !x.hidden).map((x) => ({
      key: x.key, title: x.title || x.key, description: x.description || '',
      type: x.type === 'multiselect' ? 'multi' : x.type === 'boolean' ? 'boolean' : (x.type === 'number' || x.type === 'integer') ? 'number' : x.options?.length ? 'single' : 'text',
      options: (x.options || []).map((o) => ({ value: o.value, label: o.label, description: o.description || '' })),
      custom: x.custom !== false,
    })),
  };
}
function ocHandleEvent(ev) {
  const t = ev.type || '';
  const d = ev.data || {};
  if (t === 'permission.asked' && d.id) { const p = ocPermToPending(d); oc.pending.set(p.id, p); emit({ type: 'pending', added: true, backend: 'opencode', sessionId: p.sessionId }); return; }
  if (t === 'form.created' && d.id) { const p = ocFormToPending(d); oc.pending.set(p.id, p); emit({ type: 'pending', added: true, backend: 'opencode', sessionId: p.sessionId }); return; }
  if (/^(permission\.(replied|rejected)|form\.(replied|cancelled))$/.test(t)) {
    const id = d.id || d.requestID || d.formID;
    if (id) oc.pending.delete(id);
    emit({ type: 'pending', backend: 'opencode', sessionId: d.sessionID });
    return;
  }
  const sid = d.sessionID || d.session?.id || (t.startsWith('session.') ? d.id : undefined);
  if (sid && /^(session|message)\./.test(t) && t !== 'message.part.delta') { emit({ type: 'changed', backend: 'opencode', sessionId: sid }); ocCheckDone(sid); }
}
function ocMapMessage(m) {
  if (m.type === 'user') return { id: m.id, role: 'user', time: m.time?.created, parts: textWithImages(m.text) };
  if (m.type !== 'assistant') return null;
  const parts = [];
  for (const c of m.content || []) {
    if (c.type === 'text') parts.push({ type: 'text', text: c.text });
    else if (c.type === 'reasoning') parts.push({ type: 'reasoning', text: c.text });
    else if (c.type === 'tool') {
      const out = (c.state?.content || []).filter((x) => x.type === 'text').map((x) => x.text).join('\n');
      parts.push({ type: 'tool', tool: c.name, input: clip(JSON.stringify(c.state?.input ?? {}), 600), status: c.state?.status || '', output: clip(out, 2000) });
    }
  }
  return { id: m.id, role: 'assistant', time: m.time?.created, model: m.model?.id, parts };
}
const opencode = {
  async sessions() {
    const [list, active] = await Promise.all([ocApi('GET', '/api/session?limit=200'), ocApi('GET', '/api/session/active').catch(() => ({ data: {} }))]);
    // Sub-agent runs (@explore / @general) are children of a real conversation: keep them out of the list.
    return list.data.filter((s) => !s.parentID).map((s) => ({ id: s.id, title: s.title || t('(未命名)', '(untitled)'), updated: s.time?.updated, cwd: s.location?.directory, model: s.model ? `${s.model.providerID}/${s.model.id}` : '', busy: !!active.data?.[s.id] }));
  },
  async messages(id) {
    const r = await ocApi('GET', `/api/session/${id}/message?limit=150&order=desc`);
    return r.data.reverse().map(ocMapMessage).filter(Boolean);
  },
  async create({ cwd, text, model, images }) {
    const body = { location: { directory: cwd || ROOT } };
    if (model) { const [providerID, ...rest] = model.split('/'); body.model = { providerID, id: rest.join('/') }; }
    const s = (await ocApi('POST', '/api/session', body)).data;
    if (text || images?.length) await this.prompt(s.id, { text, images });
    return { id: s.id };
  },
  async prompt(id, { text, images }) {
    // "/skill:<id> rest" = attach that skill; "/<command> rest" = run one of OpenCode's commands.
    const sk = !images?.length && String(text || '').match(/^\/skill:(\S+)\s*([\s\S]*)$/);
    if (sk) { await ocApi('POST', `/api/session/${id}/prompt`, { text: sk[2] || sk[1], skills: [{ id: sk[1] }] }); ocWasBusy.add(id); return { ok: true }; }
    const cm = !images?.length && !isCompact(text, images) && String(text || '').match(/^\/([\w:.-]+)\s*([\s\S]*)$/);
    if (cm && ((await ocApi('GET', '/api/command').catch(() => ({ data: [] }))).data || []).some((x) => x.name === cm[1])) {
      await ocApi('POST', `/api/session/${id}/command`, { name: cm[1], text: cm[2] || '' }); ocWasBusy.add(id); return { ok: true };
    }
    if (isCompact(text, images)) { await ocApi('POST', `/api/session/${id}/compact`); ocWasBusy.add(id); emit({ type: 'changed', backend: 'opencode', sessionId: id }); return { ok: true }; }
    // OpenCode gets the image as a file path; its read tool shows images to vision-capable models.
    const saved = saveImages(images);
    const body = saved.length ? withImageNotes(text, saved) + '\n（上面［附圖］是使用者從手機傳來的圖片，請用 read 工具打開來看。）' : text;
    await ocApi('POST', `/api/session/${id}/prompt`, { text: body }); ocWasBusy.add(id); return { ok: true };
  },
  async interrupt(id) { await ocApi('POST', `/api/session/${id}/interrupt`); return { ok: true }; },
  // OpenCode v2 API (the old /session/<id> answers 405). Also removes its sub-agent sessions.
  async rename(id, title) {
    await ocApi('PATCH', `/api/session/${id}`, { title });
    emit({ type: 'changed', backend: 'opencode', sessionId: id });
    return { ok: true };
  },
  async remove(id) {
    await ocApi('DELETE', `/api/session/${id}`);
    emit({ type: 'changed', backend: 'opencode', sessionId: id });
    return { ok: true };
  },
  async pending(sessionId) {
    if (sessionId) {
      const [perms, forms] = await Promise.all([
        ocApi('GET', `/api/session/${sessionId}/permission`).catch(() => ({ data: [] })),
        ocApi('GET', `/api/session/${sessionId}/form`).catch(() => ({ data: [] })),
      ]);
      for (const p of perms.data || []) oc.pending.set(p.id, ocPermToPending(p));
      for (const f of forms.data || []) oc.pending.set(f.id, ocFormToPending(f));
    }
    return [...oc.pending.values()].filter((p) => !sessionId || p.sessionId === sessionId);
  },
  async answer(pid, body) {
    const p = oc.pending.get(pid);
    if (!p) throw new Error(t('這個問題已經不存在（可能在電腦上回答過了）', 'This question is gone (maybe answered on the PC)'));
    if (p.kind === 'permission') await ocApi('POST', `/api/session/${p.sessionId}/permission/${pid}/reply`, { decision: body.optionId || 'reject' });
    else await ocApi('POST', `/api/session/${p.sessionId}/form/${pid}/reply`, { answer: body.answers || {} });
    oc.pending.delete(pid);
    emit({ type: 'pending', backend: 'opencode', sessionId: p.sessionId });
    return { ok: true };
  },
  async models() {
    const r = await ocApi('GET', '/api/model');
    const all = r.data.map((m) => ({ id: `${m.providerID}/${m.id}`, name: m.name || m.id, provider: m.providerID }));
    // Every model OpenCode can use. The ones shown in the OpenCode desktop app (or, without it, none) come first
    // as "common"; the rest follow, so nothing is hidden (user asked).
    const keep = ocVisibleModels();
    const tagged = all.map((m) => ({ ...m, common: !!keep?.has(m.id) }));
    return tagged.sort((a, b) => (b.common - a.common) || a.provider.localeCompare(b.provider) || a.name.localeCompare(b.name));
  },
  async setModel(id, { model }) {
    const [providerID, ...rest] = model.split('/');
    await ocApi('POST', `/api/session/${id}/model`, { model: { providerID, id: rest.join('/') } });
    return { ok: true };
  },
  // Context = what the last answer was given (input + cache) plus what it wrote; the limit comes from the model.
  async context(id) {
    const [ses, msgs] = await Promise.all([ocApi('GET', `/api/session/${id}`), ocApi('GET', `/api/session/${id}/message?limit=30&order=desc`)]);
    const last = (msgs.data.items || msgs.data || []).find((x) => x.tokens && (x.tokens.input || x.tokens.cache?.read));
    const k = last?.tokens; const used = k ? (k.input || 0) + (k.cache?.read || 0) + (k.cache?.write || 0) + (k.output || 0) : 0;
    const m = await ocModelInfo(ses.data?.model);
    return { used, max: m?.limit?.context || null };
  },
  async options(id) {
    const [ses, agents] = await Promise.all([ocApi('GET', `/api/session/${id}`), ocApi('GET', '/api/agent')]);
    const m = await ocModelInfo(ses.data?.model);
    return {
      efforts: (m?.variants || []).map((v) => v.id), effort: ses.data?.model?.variant || '',
      modes: (agents.data || []).filter((a) => a.mode === 'primary' && !a.hidden).map((a) => ({ id: a.id, name: a.name || a.id, description: a.description || '' })),
      mode: ocModeOf.get(id) || 'build',
    };
  },
  async setOptions(id, { effort, mode }) {
    if (effort !== undefined) {
      const cur = (await ocApi('GET', `/api/session/${id}`)).data?.model;
      if (cur) await ocApi('POST', `/api/session/${id}/model`, { model: { providerID: cur.providerID, id: cur.id, ...(effort ? { variant: effort } : {}) } });
    }
    if (mode) { await ocApi('POST', `/api/session/${id}/agent`, { agent: mode }); ocModeOf.set(id, mode); }
    return { ok: true };
  },
  async limits() {
    const r = await ocApi('GET', '/api/experimental/usage/limits').catch(() => ({ data: null }));
    const d = r.data; if (!d) return [];
    const arr = Array.isArray(d) ? d : (d.meters || d.limits || []);
    return arr.filter((x) => x && (x.percent != null || (x.used != null && x.limit))).map((x) => ({
      name: x.name || x.id || '', percent: Math.round(x.percent ?? (x.used * 100 / x.limit)), resetsAt: x.resetsAt || x.resetAt || null,
    }));
  },
  async commands() {
    const [c, k] = await Promise.all([ocApi('GET', '/api/command').catch(() => ({ data: [] })), ocApi('GET', '/api/skill').catch(() => ({ data: [] }))]);
    return [
      ...(c.data || []).map((x) => ({ name: x.name, description: x.description || '', kind: 'command', insert: `/${x.name} ` })),
      ...(k.data || []).map((x) => ({ name: x.name || x.id, description: x.description || '', kind: 'skill', insert: `/skill:${x.id} ` })),
    ];
  },
};
const ocModeOf = new Map();
let ocModelCache = null;
async function ocModelInfo(sel) {
  if (!sel) return null;
  if (!ocModelCache || Date.now() - ocModelCache.at > 60_000) ocModelCache = { at: Date.now(), list: (await ocApi('GET', '/api/model')).data || [] };
  return ocModelCache.list.find((m) => m.id === sel.id && m.providerID === sel.providerID) || null;
}

// ---------- Claude Code backend ----------
const cl = {
  runs: new Map(),     // sessionId -> { q, push, busy, lastUsed, model }
  pending: new Map(),  // id -> { item, resolve, input, suggestions }
  cwdOf: new Map(),    // sessionId -> cwd
  modelOf: new Map(),  // sessionId -> model alias
  effortOf: new Map(), // sessionId -> low|medium|high|xhigh|max
  lastModel: new Map(), // sessionId -> model id of the last answer
  renamedAt: new Map(), // sessionId -> when the phone renamed it (newer than the desktop name = phone's name wins)
  ctxCache: new Map(),  // sessionId -> { at, used, max } for chats not running
  modeOf: new Map(),   // sessionId -> default|acceptEdits|plan
};
function inputQueue() {
  const items = []; let wake = null; let closed = false;
  return {
    push(m) { items.push(m); wake?.(); },
    close() { closed = true; wake?.(); },
    async *[Symbol.asyncIterator]() {
      while (true) {
        while (items.length) yield items.shift();
        if (closed) return;
        await new Promise((r) => { wake = r; });
        wake = null;
      }
    },
  };
}
// "/compact" from the phone = shrink the conversation's context. Claude Code understands the
// command itself; OpenCode and Codex have their own compact calls (see their prompt()).
const isCompact = (text, images) => !(images && images.length) && /^\/compact\s*$/i.test(String(text || '').trim());

function summarizeInput(tool, input) {
  if (input.command) return String(input.command);
  if (input.file_path) return `${input.file_path}${input.old_string ? t('\n（修改內容）', '\n(edit)') : ''}`;
  if (input.url) return String(input.url);
  if (input.pattern) return String(input.pattern);
  return clip(JSON.stringify(input, null, 1), 1200);
}
function makeCanUseTool(getSid) {
  return (toolName, input, opts) => new Promise((resolve) => {
    const id = 'clp_' + crypto.randomBytes(6).toString('hex');
    const sessionId = getSid();
    let item;
    if (toolName === 'AskUserQuestion') {
      item = {
        id, backend: 'claude', sessionId, kind: 'form', title: t('Claude 有問題要問你', 'Claude has a question'),
        fields: (input.questions || []).map((q) => ({
          key: q.question, title: q.question, description: q.header || '', type: q.multiSelect ? 'multi' : 'single',
          options: (q.options || []).map((o) => ({ value: o.label, label: o.label, description: o.description || '' })), custom: true,
        })),
      };
    } else {
      item = {
        id, backend: 'claude', sessionId, kind: 'permission',
        title: opts.title || t(`Claude 要使用 ${toolName}`, `Claude wants to use ${toolName}`), detail: clip(summarizeInput(toolName, input), 1500),
        options: [{ id: 'once', label: t('允許一次', 'Allow once') }, ...(opts.suggestions?.length ? [{ id: 'always', label: t('這次對話都允許', 'Allow for this chat') }] : []), { id: 'reject', label: t('拒絕', 'Deny') }],
      };
    }
    cl.pending.set(id, { item, resolve, input, suggestions: opts.suggestions });
    opts.signal?.addEventListener('abort', () => { cl.pending.delete(id); emit({ type: 'pending', backend: 'claude', sessionId }); });
    emit({ type: 'pending', added: true, backend: 'claude', sessionId });
  });
}
function startClaudeRun({ resume, cwd, model, effort, mode }) {
  const queue = inputQueue();
  const run = { push: queue.push.bind(queue), close: queue.close.bind(queue), busy: false, lastUsed: Date.now(), sessionId: resume, q: null };
  run.q = query({
    prompt: queue,
    options: {
      cwd: cwd || ROOT,
      ...(resume ? { resume } : {}),
      ...(model && model !== 'default' ? { model } : {}),
      canUseTool: makeCanUseTool(() => run.sessionId),
      permissionMode: mode || 'default',
      ...(effort ? { effort } : {}),
      settingSources: ['user', 'project', 'local'],
      systemPrompt: { type: 'preset', preset: 'claude_code' },
      ...CLAUDE_OPTS,
    },
  });
  (async () => {
    try {
      for await (const m of run.q) {
        if (m.session_id && !run.sessionId) { run.sessionId = m.session_id; cl.runs.set(m.session_id, run); cl.cwdOf.set(m.session_id, cwd); }
        if (m.type === 'result') { if (run.sessionId) { cl.ctxCache.delete(run.sessionId); if (m.modelUsage) { const k = Object.keys(m.modelUsage); if (k.length) cl.lastModel.set(run.sessionId, k[k.length - 1]); } } run.busy = false; run.lastError = m.is_error ? (m.result || m.subtype) : undefined; if (run.sessionId) emitDone('claude', run.sessionId, run.lastError); }
        if (run.sessionId) emit({ type: 'changed', backend: 'claude', sessionId: run.sessionId, error: run.lastError });
      }
    } catch (e) {
      run.lastError = String(e.message || e);
      emit({ type: 'changed', backend: 'claude', sessionId: run.sessionId, error: run.lastError });
    } finally {
      run.busy = false;
      if (run.sessionId) cl.runs.delete(run.sessionId);
    }
  })();
  return run;
}
// Close runs idle for 15 minutes so the CLI process does not linger.
setInterval(() => {
  for (const [sid, r] of cl.runs) if (!r.busy && Date.now() - r.lastUsed > 15 * 60 * 1000) { r.close(); cl.runs.delete(sid); }
}, 60000);
function userMsg(text, saved = []) {
  // Claude sees attached images directly (image blocks); the marked path lines let the phone show them in history.
  const content = saved.length
    ? [...saved.map((x) => ({ type: 'image', source: { type: 'base64', media_type: x.mime, data: x.data } })), { type: 'text', text: withImageNotes(text, saved) }]
    : text;
  return { type: 'user', message: { role: 'user', content }, parent_tool_use_id: null };
}
function clMapMessages(list) {
  const out = []; const toolById = new Map();
  for (const m of list) {
    const msg = m.message || {};
    const content = typeof msg.content === 'string' ? [{ type: 'text', text: msg.content }] : (msg.content || []);
    if (m.type === 'user') {
      const texts = []; const imgs = [];
      for (const c of content) {
        if (c.type === 'image') { const f = cacheInlineImage(c.source); if (f) imgs.push(f); continue; }
        if (c.type === 'tool_result') {
          const part = toolById.get(c.tool_use_id);
          if (part) {
            const t = typeof c.content === 'string' ? c.content : (c.content || []).filter((x) => x.type === 'text').map((x) => x.text).join('\n');
            part.output = clip(t, 2000); part.status = c.is_error ? 'error' : 'completed';
          }
        } else if (c.type === 'text' && !/^<(system-reminder|command-|local-command)/.test(c.text.trim())) texts.push(c.text);
      }
      if (texts.length || imgs.length) {
        let parts = textWithImages(texts.join('\n'));
        // Our own uploads appear twice (inline block + marked path line): keep the path version only.
        const named = parts.filter((x) => x.type === 'image').length;
        if (!named) parts = [...parts, ...imgs.map((f) => ({ type: 'image', src: f }))];
        out.push({ id: m.uuid, role: 'user', parts });
      }
    } else if (m.type === 'assistant') {
      const parts = [];
      for (const c of content) {
        if (c.type === 'text' && c.text.trim()) parts.push({ type: 'text', text: c.text });
        else if (c.type === 'thinking' && c.thinking) parts.push({ type: 'reasoning', text: c.thinking });
        else if (c.type === 'tool_use') {
          const part = { type: 'tool', tool: c.name, input: clip(summarizeInput(c.name, c.input || {}), 600), status: 'running', output: '' };
          toolById.set(c.id, part); parts.push(part);
        }
      }
      if (!parts.length) continue;
      // The JSONL splits one reply into several entries; merge consecutive assistant entries.
      const prev = out[out.length - 1];
      if (prev && prev.role === 'assistant') prev.parts.push(...parts);
      else out.push({ id: m.uuid, role: 'assistant', model: msg.model, parts });
    }
  }
  return out;
}
const claude = {
  async sessions() {
    const all = (await listSessions({ limit: 60, includeProgrammatic: true })).filter((s) => !s.archived);
    const dt = desktopTitles();
    for (const s of all) {
      const d = dt.get(s.sessionId);
      if (d && !(cl.renamedAt.get(s.sessionId) > d.at)) s.customTitle = d.title;
    }
    // A long chat that Claude continues gets a new session with the same name (and no first prompt), so the list
    // showed it twice or more. Keep only the newest part of each named chat, like the Claude desktop app does.
    // The continued part often has no cwd: take it from an older part so replies run in the right folder.
    const byTitle = new Map();
    for (const s of all) {
      if (!s.customTitle) continue;
      const g = byTitle.get(s.customTitle) || []; g.push(s); byTitle.set(s.customTitle, g);
    }
    const list = all.filter((s) => {
      if (!s.customTitle) return true;
      const g = byTitle.get(s.customTitle);
      const newest = g.reduce((a, b) => (b.lastModified > a.lastModified ? b : a));
      if (s !== newest) return false;
      if (!s.cwd) s.cwd = g.find((x) => x.cwd)?.cwd;
      return true;
    });
    return list.map((s) => {
      cl.cwdOf.set(s.sessionId, s.cwd);
      return { id: s.sessionId, title: s.customTitle || s.summary || t('(未命名)', '(untitled)'), updated: s.lastModified, cwd: s.cwd, model: cl.modelOf.get(s.sessionId) || '', busy: !!cl.runs.get(s.sessionId)?.busy };
    });
  },
  async messages(id) {
    const list = await getSessionMessages(id, {});
    return clMapMessages(list.slice(-300));
  },
  async create({ cwd, text, model, images }) {
    const run = startClaudeRun({ cwd, model });
    run.busy = true; run.push(userMsg(text || (images?.length ? '' : '你好'), saveImages(images)));
    for (let i = 0; i < 120 && !run.sessionId; i++) {
      if (run.lastError) throw new Error(run.lastError);
      await new Promise((r) => setTimeout(r, 250));
    }
    if (!run.sessionId) throw new Error(t('Claude 沒有回應（可能尚未登入：在電腦上執行 claude auth login）', 'Claude did not answer (maybe not signed in: run claude auth login on the PC)'));
    if (model) cl.modelOf.set(run.sessionId, model);
    return { id: run.sessionId };
  },
  async prompt(id, { text, images }) {
    const saved = saveImages(images);
    let run = cl.runs.get(id);
    if (!run) {
      if (!cl.cwdOf.has(id)) await claude.sessions();
      // No model picked on the phone: keep the one this chat used last (user: not Claude Code's default).
      const chosen = cl.modelOf.get(id);
      const model = chosen && chosen !== 'default' ? chosen : (chosen === 'default' ? undefined : await claudeLastModel(id).catch(() => null));
      run = startClaudeRun({ resume: id, cwd: cl.cwdOf.get(id), model, effort: cl.effortOf.get(id), mode: cl.modeOf.get(id) });
      cl.runs.set(id, run);
    }
    run.busy = true; run.lastUsed = Date.now(); run.push(userMsg(text, saved));
    emit({ type: 'changed', backend: 'claude', sessionId: id });
    return { ok: true };
  },
  async interrupt(id) { const r = cl.runs.get(id); if (r) await r.q.interrupt().catch(() => {}); return { ok: true }; },
  // Live session: Claude Code's own count. Otherwise the usage of the last answer on disk (limit unknown then).
  async context(id) {
    const run = cl.runs.get(id);
    if (run?.q) {
      try { const u = await run.q.getContextUsage({ detail: 'summary' }); return { used: u.totalTokens, max: u.maxTokens }; } catch { /* fall back */ }
    }
    // Not running: open it read-only in a short Claude Code process (about 2 s, no prompt sent); kept 1 minute.
    const hit = cl.ctxCache.get(id);
    if (hit && Date.now() - hit.at < 60_000) return { used: hit.used, max: hit.max };
    if (!cl.cwdOf.has(id)) await claude.sessions();
    const lm = cl.modelOf.get(id) && cl.modelOf.get(id) !== 'default' ? cl.modelOf.get(id) : await claudeLastModel(id).catch(() => null);
    const { q, done } = clAsk({ cwd: cl.cwdOf.get(id) || ROOT, resume: id, settingSources: ['user', 'project', 'local'], ...(lm ? { model: lm } : {}) });
    try {
      const u = await withTimeout(q.getContextUsage({ detail: 'summary' }), 20000);
      cl.ctxCache.set(id, { at: Date.now(), used: u.totalTokens, max: u.maxTokens });
      return { used: u.totalTokens, max: u.maxTokens };
    } catch { return { used: 0, max: null }; } finally { done(); }
  },
  async options(id) {
    return {
      efforts: ['low', 'medium', 'high', 'xhigh', 'max'], effort: cl.effortOf.get(id) || '',
      lastModel: claudeModelName(await claudeLastModel(id).catch(() => null)),
      modes: [
        { id: 'default', name: t('每次詢問', 'Ask first'), description: t('改檔案、執行指令前先問你', 'Asks before editing files or running commands') },
        { id: 'acceptEdits', name: t('自動接受編輯', 'Accept edits'), description: t('改檔案不用問，執行指令仍會問', 'Edits files without asking; still asks for commands') },
        { id: 'plan', name: t('計畫模式', 'Plan mode'), description: t('只研究和提計畫，不動檔案', 'Researches and plans only; changes nothing') },
      ],
      mode: cl.modeOf.get(id) || 'default',
    };
  },
  async setOptions(id, { effort, mode }) {
    const run = cl.runs.get(id);
    if (effort !== undefined) {
      if (effort) cl.effortOf.set(id, effort); else cl.effortOf.delete(id);
      if (run?.q) await run.q.applyFlagSettings({ effortLevel: effort || undefined }).catch(() => {});
    }
    if (mode) { cl.modeOf.set(id, mode); if (run?.q) await run.q.setPermissionMode(mode).catch(() => {}); }
    return { ok: true };
  },
  async commands(cwd) { return claudeCommandList(cwd); },
  async limits() { return claudeLimits(); },

  // Stops a running turn first, then deletes the transcript (SDK deleteSession searches all project folders).
  // Writes the name into the transcript. The desktop app keeps its own name; until the server restarts the phone's
  // newer name wins over it (cl.renamedAt), after that the desktop name shows again.
  async rename(id, title) {
    if (!cl.cwdOf.has(id)) await claude.sessions();
    await renameSession(id, title, cl.cwdOf.has(id) ? { dir: cl.cwdOf.get(id) } : undefined);
    cl.renamedAt.set(id, Date.now());
    emit({ type: 'changed', backend: 'claude', sessionId: id });
    return { ok: true };
  },
  async remove(id) {
    const r = cl.runs.get(id);
    if (r) { await r.q.interrupt().catch(() => {}); r.close?.(); cl.runs.delete(id); }
    await deleteSession(id, cl.cwdOf.has(id) ? { dir: cl.cwdOf.get(id) } : undefined);
    cl.cwdOf.delete(id); cl.modelOf.delete(id);
    emit({ type: 'changed', backend: 'claude', sessionId: id });
    return { ok: true };
  },
  async pending(sessionId) {
    return [...cl.pending.values()].map((p) => p.item).filter((p) => !sessionId || p.sessionId === sessionId);
  },
  async answer(pid, body) {
    const p = cl.pending.get(pid);
    if (!p) throw new Error(t('這個問題已經不存在', 'This question is gone'));
    cl.pending.delete(pid);
    if (p.item.kind === 'form') {
      const answers = {};
      for (const [k, v] of Object.entries(body.answers || {})) answers[k] = Array.isArray(v) ? v.join(', ') : String(v);
      p.resolve({ behavior: 'allow', updatedInput: { ...p.input, answers } });
    } else if (body.optionId === 'reject') {
      p.resolve({ behavior: 'deny', message: body.message || t('使用者在手機上拒絕了', 'The user denied this on the phone') });
    } else {
      p.resolve({ behavior: 'allow', ...(body.optionId === 'always' && p.suggestions ? { updatedPermissions: p.suggestions } : {}) });
    }
    emit({ type: 'pending', backend: 'claude', sessionId: p.item.sessionId });
    return { ok: true };
  },
  // The aliases first (they always point at the newest model), then every model Claude Code offers this account.
  async models() {
    // Names with the version (user: "Opus 5.5", not just "Opus"); the aliases always point at the newest one.
    const list = await claudeModelList();
    const ver = (v, fb) => list.find((m) => m.value === v)?.displayName || fb;
    const defOf = (list.find((m) => m.value === 'default')?.description || '').split(' · ')[0];
    const aliases = ['opus', 'sonnet', 'haiku', 'fable'].filter((v) => list.some((m) => m.value === v) || v !== 'fable');
    const common = [{ id: 'default', name: t('預設', 'Default') + (defOf ? `（${defOf}）` : ''), common: true },
      ...aliases.map((v) => ({ id: v, name: ver(v, v[0].toUpperCase() + v.slice(1)), common: true }))];
    const more = list.filter((m) => !common.some((c) => c.id === m.value))
      .map((m) => ({ id: m.value, name: m.displayName || m.value, common: false }));
    return [...common, ...more];
  },
  async setModel(id, { model }) {
    // "" = same as this chat used last (the default when nothing is picked); "default" = Claude Code's default.
    if (model) cl.modelOf.set(id, model); else cl.modelOf.delete(id);
    const r = cl.runs.get(id);
    const use = !model ? await claudeLastModel(id).catch(() => null) : model === 'default' ? undefined : model;
    if (r) await r.q.setModel(use || undefined).catch(() => {});
    return { ok: true };
  },
};
// ---------- Codex backend ----------
// Talks to `codex app-server` (the same JSON-RPC interface the Codex desktop app uses) over stdin/stdout, one JSON
// message per line. Protocol types: `codex app-server generate-ts --out <dir>`.
const CODEX_EXE = (() => {
  const found = [];
  const w = spawnSync('where', ['codex.exe'], { windowsHide: true });
  if (w.status === 0) found.push(...w.stdout.toString().split(/\r?\n/).map((x) => x.trim()));
  found.push(path.join(process.env.APPDATA || '', 'npm', 'node_modules', '@openai', 'codex', 'bin', 'codex.exe'));
  // Codex desktop app (Microsoft Store package) ships the same codex.exe.
  const app = spawnSync('powershell', ['-NoProfile', '-Command', '(Get-AppxPackage OpenAI.Codex).InstallLocation'], { windowsHide: true });
  const loc = app.status === 0 ? app.stdout.toString().trim() : '';
  if (loc) found.push(path.join(loc, 'app', 'resources', 'codex.exe'));
  return found.find((p) => p && fs.existsSync(p)) || null;
})();
const cx = {
  proc: null, ready: null, nextId: 1, waiting: new Map(),
  pending: new Map(),   // pending id -> { item, rpcId, method }
  turnOf: new Map(),    // threadId -> running turn id
  busy: new Set(), loaded: new Set(), modelOf: new Map(),
  effortOf: new Map(), modeOf: new Map(), usage: new Map(), // threadId -> effort / 'ask'|'auto' / { used, max }
};
function cxSend(msg) { cx.proc.stdin.write(JSON.stringify(msg) + '\n'); }
function cxStart() {
  if (cx.ready) return cx.ready;
  if (!CODEX_EXE) return Promise.reject(new Error(t('這台電腦沒有裝 Codex', 'Codex is not installed on this PC')));
  cx.proc = spawn(CODEX_EXE, ['app-server'], { cwd: ROOT, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
  let buf = '';
  cx.proc.stdout.on('data', (d) => {
    buf += d.toString('utf8');
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, i).trim(); buf = buf.slice(i + 1);
      if (!line) continue;
      let m; try { m = JSON.parse(line); } catch { continue; }
      try { cxOnMessage(m); } catch (e) { console.error('codex:', e.message); }
    }
  });
  cx.proc.stderr.on('data', () => {});
  cx.proc.on('exit', () => {
    cx.proc = null; cx.ready = null; cx.loaded.clear(); cx.busy.clear(); cx.turnOf.clear();
    for (const w of cx.waiting.values()) w.reject(new Error('Codex stopped'));
    cx.waiting.clear();
    for (const [id, p] of cx.pending) { cx.pending.delete(id); emit({ type: 'pending', backend: 'codex', sessionId: p.item.sessionId }); }
  });
  cx.ready = cxCall('initialize', { clientInfo: { name: 'remotedeck', title: 'RemoteDeck', version: VERSION }, capabilities: { experimentalApi: true, requestAttestation: false } })
    .then(() => cxSend({ method: 'initialized' }))
    .catch((e) => { cx.ready = null; throw e; });
  return cx.ready;
}
function cxCall(method, params) {
  return new Promise((resolve, reject) => {
    const id = cx.nextId++;
    const timer = setTimeout(() => { cx.waiting.delete(id); reject(new Error(`Codex ${method} timed out`)); }, 60000);
    cx.waiting.set(id, { resolve: (v) => { clearTimeout(timer); resolve(v); }, reject: (e) => { clearTimeout(timer); reject(e); } });
    cxSend({ id, method, params });
  });
}
async function cxApi(method, params) { await cxStart(); return cxCall(method, params); }
function cxOnMessage(m) {
  if (m.id !== undefined && !m.method) { // reply to one of our calls
    const w = cx.waiting.get(m.id); if (!w) return;
    cx.waiting.delete(m.id);
    if (m.error) w.reject(new Error(m.error.message || 'Codex error')); else w.resolve(m.result);
    return;
  }
  const p = m.params || {};
  if (m.id !== undefined) return cxOnRequest(m.id, m.method, p);
  const sid = p.threadId;
  switch (m.method) {
    case 'turn/started': cx.busy.add(sid); if (p.turn?.id) cx.turnOf.set(sid, p.turn.id); emit({ type: 'changed', backend: 'codex', sessionId: sid }); break;
    case 'turn/completed':
      cx.busy.delete(sid); cx.turnOf.delete(sid);
      emit({ type: 'changed', backend: 'codex', sessionId: sid, error: p.turn?.error?.message });
      emitDone('codex', sid, p.turn?.error?.message);
      break;
    case 'thread/tokenUsage/updated':
      cx.usage.set(sid, { used: p.tokenUsage?.last?.totalTokens || 0, max: p.tokenUsage?.modelContextWindow || null }); break;
    case 'thread/status/changed':
      if (p.status?.type === 'active') cx.busy.add(sid); else cx.busy.delete(sid);
      emit({ type: 'changed', backend: 'codex', sessionId: sid }); break;
    case 'item/completed': case 'thread/name/updated': case 'thread/started':
      emit({ type: 'changed', backend: 'codex', sessionId: sid || p.thread?.id }); break;
  }
}
// Codex asks before running a command, editing files, or when it has a question.
function cxOnRequest(rpcId, method, p) {
  const id = 'cxp_' + crypto.randomBytes(6).toString('hex');
  const sessionId = p.threadId;
  let item;
  const opts = [{ id: 'accept', label: t('允許一次', 'Allow once') }, { id: 'acceptForSession', label: t('這次對話都允許', 'Allow for this chat') }, { id: 'decline', label: t('拒絕', 'Deny') }];
  if (method === 'item/commandExecution/requestApproval') {
    item = { kind: 'permission', title: t('Codex 要執行指令', 'Codex wants to run a command'), detail: clip([p.command, p.cwd && `(${p.cwd})`, p.reason].filter(Boolean).join('\n'), 1500), options: opts };
  } else if (method === 'item/fileChange/requestApproval') {
    item = { kind: 'permission', title: t('Codex 要修改檔案', 'Codex wants to edit files'), detail: clip([p.reason, p.grantRoot].filter(Boolean).join('\n'), 1500), options: opts };
  } else if (method === 'item/tool/requestUserInput') {
    item = {
      kind: 'form', title: t('Codex 有問題要問你', 'Codex has a question'),
      fields: (p.questions || []).map((q) => ({
        key: q.id, title: q.question, description: q.header || '', type: 'single',
        options: (q.options || []).map((o) => ({ value: o.label, label: o.label, description: o.description || '' })), custom: !!q.isOther || !q.options?.length,
      })),
    };
  } else {
    cxSend({ id: rpcId, error: { code: -32601, message: 'Not supported by RemoteDeck' } });
    return;
  }
  cx.pending.set(id, { item: { id, backend: 'codex', sessionId, ...item }, rpcId, method });
  emit({ type: 'pending', added: true, backend: 'codex', sessionId });
}
const cxTime = (v) => (v && v < 1e12 ? v * 1000 : v || 0);
function cxText(content) { return (content || []).filter((c) => c.type === 'text').map((c) => c.text).join('\n'); }
function cxMapMessages(thread) {
  const out = [];
  let cur = null;
  const assistant = () => { if (!cur) { cur = { id: 'a' + out.length, role: 'assistant', parts: [], model: thread.model || '' }; out.push(cur); } return cur; };
  for (const turn of thread.turns || []) for (const it of turn.items || []) {
    switch (it.type) {
      case 'userMessage': {
        cur = null;
        const parts = [];
        const txt = cxText(it.content); if (txt) parts.push({ type: 'text', text: txt });
        for (const c of it.content || []) {
          if (c.type === 'localImage') parts.push({ type: 'image', src: c.path });
          else if (c.type === 'image' && c.url) parts.push({ type: 'image', src: c.url });
        }
        out.push({ id: it.id, role: 'user', parts });
        break;
      }
      case 'agentMessage': if (it.text) assistant().parts.push({ type: 'text', text: it.text }); break;
      case 'plan': if (it.text) assistant().parts.push({ type: 'text', text: it.text }); break;
      case 'reasoning': {
        const r = [...(it.summary || []), ...(it.content || [])].join('\n');
        if (r) assistant().parts.push({ type: 'reasoning', text: r });
        break;
      }
      case 'commandExecution':
        assistant().parts.push({ type: 'tool', tool: 'shell', input: it.command || '', status: String(it.status || ''), output: clip(it.aggregatedOutput || '', 3000) });
        break;
      case 'fileChange':
        assistant().parts.push({ type: 'tool', tool: 'edit', input: (it.changes || []).map((c) => c.path).join('\n'), status: String(it.status || ''), output: clip((it.changes || []).map((c) => c.diff).join('\n'), 3000) });
        break;
      case 'mcpToolCall':
        assistant().parts.push({ type: 'tool', tool: `${it.server}.${it.tool}`, input: clip(JSON.stringify(it.arguments ?? ''), 1500), status: String(it.status || ''), output: clip(JSON.stringify(it.result ?? it.error ?? ''), 3000) });
        break;
      case 'webSearch': assistant().parts.push({ type: 'tool', tool: 'web search', input: it.query || '', status: 'completed' }); break;
      case 'imageView': assistant().parts.push({ type: 'image', src: it.path }); break;
    }
  }
  return out;
}
async function cxEnsureLoaded(id) {
  if (cx.loaded.has(id)) return;
  await cxApi('thread/resume', { threadId: id, excludeTurns: true });
  cx.loaded.add(id);
}
async function cxTurn(id, text, images) {
  const saved = saveImages(images);
  const input = [...(text ? [{ type: 'text', text, text_elements: [] }] : []), ...saved.map((x) => ({ type: 'localImage', path: x.file }))];
  const model = cx.modelOf.get(id);
  const effort = cx.effortOf.get(id);
  const r = await cxApi('turn/start', { threadId: id, input, ...(model ? { model } : {}), ...(effort ? { effort } : {}), approvalPolicy: cx.modeOf.get(id) === 'auto' ? 'never' : 'on-request' });
  cx.busy.add(id); if (r?.turn?.id) cx.turnOf.set(id, r.turn.id);
  emit({ type: 'changed', backend: 'codex', sessionId: id });
}
const codex = {
  async sessions() {
    const r = await cxApi('thread/list', { limit: 60 });
    return (r.data || []).filter((th) => !th.ephemeral && !th.parentThreadId).map((th) => ({
      id: th.id, title: th.name || th.preview?.split('\n')[0]?.slice(0, 80) || t('(未命名)', '(untitled)'),
      updated: cxTime(th.updatedAt), cwd: th.cwd || '', model: cx.modelOf.get(th.id) || th.model || '', busy: cx.busy.has(th.id) || th.status?.type === 'active',
    })).sort((a, b) => b.updated - a.updated);
  },
  async messages(id) {
    const r = await cxApi('thread/read', { threadId: id, includeTurns: true });
    return cxMapMessages(r.thread).slice(-300);
  },
  async create({ cwd, text, model, images }) {
    const m = model && model !== 'default' ? model : null;
    const r = await cxApi('thread/start', { cwd: cwd || ROOT, ...(m ? { model: m } : {}), approvalPolicy: 'on-request', sandbox: 'workspace-write' });
    const id = r.thread.id;
    cx.loaded.add(id); if (m) cx.modelOf.set(id, m);
    await cxTurn(id, text || (images?.length ? '' : 'Hi'), images);
    return { id };
  },
  async prompt(id, { text, images }) {
    await cxEnsureLoaded(id);
    if (isCompact(text, images)) { await cxApi('thread/compact/start', { threadId: id }); emit({ type: 'changed', backend: 'codex', sessionId: id }); return { ok: true }; }
    await cxTurn(id, text, images); return { ok: true };
  },
  async interrupt(id) {
    const turnId = cx.turnOf.get(id);
    if (turnId) await cxApi('turn/interrupt', { threadId: id, turnId }).catch(() => {});
    return { ok: true };
  },
  async rename(id, title) { await cxApi('thread/name/set', { threadId: id, name: title }); emit({ type: 'changed', backend: 'codex', sessionId: id }); return { ok: true }; },
  async remove(id) {
    await codex.interrupt(id);
    await cxApi('thread/delete', { threadId: id });
    cx.loaded.delete(id); cx.modelOf.delete(id);
    emit({ type: 'changed', backend: 'codex', sessionId: id });
    return { ok: true };
  },
  async pending(sessionId) { return [...cx.pending.values()].map((p) => p.item).filter((p) => !sessionId || p.sessionId === sessionId); },
  async answer(pid, body) {
    const p = cx.pending.get(pid);
    if (!p) throw new Error(t('這個問題已經不存在', 'This question is gone'));
    cx.pending.delete(pid);
    if (p.item.kind === 'form') {
      const answers = {};
      for (const [k, v] of Object.entries(body.answers || {})) answers[k] = { answers: Array.isArray(v) ? v.map(String) : [String(v)] };
      cxSend({ id: p.rpcId, result: { answers } });
    } else {
      const decision = ['accept', 'acceptForSession'].includes(body.optionId) ? body.optionId : 'decline';
      cxSend({ id: p.rpcId, result: { decision } });
    }
    emit({ type: 'pending', backend: 'codex', sessionId: p.item.sessionId });
    return { ok: true };
  },
  async models() {
    const r = await cxApi('model/list', {});
    const list = (r.data || []).map((m) => ({ id: m.model || m.id, name: m.displayName || m.model, common: !m.hidden, def: m.isDefault }));
    return [{ id: 'default', name: t('預設', 'Default'), common: true }, ...list.sort((a, b) => (b.common - a.common) || (b.def - a.def))].map(({ def, ...m }) => m);
  },
  async setModel(id, { model }) { if (model && model !== 'default') cx.modelOf.set(id, model); else cx.modelOf.delete(id); return { ok: true }; },
  async limits() {
    const r = await cxApi('account/rateLimits/read', {}).catch(() => null);
    const win = (w, fb) => w && w.usedPercent != null ? [{
      name: w.windowDurationMins === 300 ? t('5 小時', '5 hours') : w.windowDurationMins === 10080 ? t('7 天', '7 days')
        : w.windowDurationMins ? (w.windowDurationMins >= 1440 ? t(`${Math.round(w.windowDurationMins / 1440)} 天`, `${Math.round(w.windowDurationMins / 1440)} days`) : t(`${Math.round(w.windowDurationMins / 60)} 小時`, `${Math.round(w.windowDurationMins / 60)} hours`)) : fb,
      percent: Math.round(w.usedPercent), resetsAt: w.resetsAt ? w.resetsAt * 1000 : null }] : [];
    const rl = r?.rateLimits;
    return rl ? [...win(rl.primary, t('主要', 'Primary')), ...win(rl.secondary, t('次要', 'Secondary'))] : [];
  },
  // Codex reports usage after each turn; before the first turn since the server started it is unknown.
  async context(id) { return cx.usage.get(id) || { used: 0, max: null }; },
  async options(id) {
    let efforts = ['low', 'medium', 'high'];
    try {
      const r = await cxApi('model/list', {}); const want = cx.modelOf.get(id);
      const m = (r.data || []).find((x) => want ? (x.model === want || x.id === want) : x.isDefault) || (r.data || [])[0];
      if (m?.supportedReasoningEfforts?.length) efforts = m.supportedReasoningEfforts.map((e) => e.reasoningEffort);
    } catch { /* keep the default list */ }
    return {
      efforts, effort: cx.effortOf.get(id) || '',
      modes: [
        { id: 'ask', name: t('每次詢問', 'Ask first'), description: t('需要權限時先問你', 'Asks when it needs permission') },
        { id: 'auto', name: t('全自動', 'Full auto'), description: t('不問直接做（仍限在專案資料夾內）', 'Never asks (still limited to the project folder)') },
      ],
      mode: cx.modeOf.get(id) || 'ask',
    };
  },
  async setOptions(id, { effort, mode }) {
    if (effort !== undefined) { if (effort) cx.effortOf.set(id, effort); else cx.effortOf.delete(id); }
    if (mode) cx.modeOf.set(id, mode);
    return { ok: true };
  },
  async commands(cwd) {
    const r = await cxApi('skills/list', { cwds: [cwd] }).catch(() => ({ data: [] }));
    const seen = new Set();
    return (r.data || []).flatMap((e) => e.skills || []).filter((k) => !seen.has(k.name) && seen.add(k.name))
      .map((k) => ({ name: k.name, description: k.description || '', kind: 'skill', insert: `$${k.name} ` }));
  },
};

const BACKENDS = { opencode, claude, codex };
INSTALLED.codex = !!CODEX_EXE;
function toolsState() { return Object.fromEntries(Object.keys(INSTALLED).map((k) => [k, { installed: !!INSTALLED[k], enabled: !!INSTALLED[k] && CFG.tools?.[k] !== false }])); }

// A Claude Code process with no prompt: used to ask things (limits, context of an idle chat). Costs nothing.
function clAsk(opts) {
  const input = inputQueue();
  const q = query({ prompt: input, options: { cwd: ROOT, settingSources: ['user'], ...CLAUDE_OPTS, ...opts } });
  return { q, done: () => input.close() };
}
const withTimeout = (p, ms) => Promise.race([p, new Promise((_, no) => setTimeout(() => no(new Error('timeout')), ms))]);
const LIMIT_NAMES = { five_hour: ['5 小時', '5 hours'], seven_day: ['7 天', '7 days'], seven_day_opus: ['Opus 7 天', 'Opus 7 days'], seven_day_sonnet: ['Sonnet 7 天', 'Sonnet 7 days'] };
let clLimits = null;
async function claudeLimits() {
  if (clLimits && Date.now() - clLimits.at < 120_000) return clLimits.list;
  const { q, done } = clAsk({});
  try {
    const u = await withTimeout(q.usage_EXPERIMENTAL_MAY_CHANGE_DO_NOT_RELY_ON_THIS_API_YET({ skipBehaviors: true }), 20000);
    const list = !u.rate_limits_available ? [] : Object.entries(u.rate_limits || {})
      .filter(([k, v]) => LIMIT_NAMES[k] && v && v.utilization != null)
      .map(([k, v]) => ({ name: t(...LIMIT_NAMES[k]), percent: Math.round(v.utilization_precise ?? v.utilization), resetsAt: v.resets_at ? Date.parse(v.resets_at) : null }));
    clLimits = { at: Date.now(), list };
    return list;
  } catch (e) { console.error('claude limits:', e.message || e); return []; } finally { done(); }
}
/** "claude-opus-5-5" → "Opus 5.5", "claude-haiku-4-5-20251001" → "Haiku 4.5". */
function claudeModelName(id) {
  const m = String(id || '').match(/claude-([a-z]+)-(\d+)(?:-(\d{1,2}))?(?:-\d{8})?/);
  return m ? `${m[1][0].toUpperCase()}${m[1].slice(1)} ${m[2]}${m[3] ? '.' + m[3] : ''}` : String(id || '');
}
/** The model this chat's last answer came from (so continuing it keeps that model). */
async function claudeLastModel(id) {
  if (cl.lastModel.has(id)) return cl.lastModel.get(id);
  const list = await getSessionMessages(id, {});
  for (let i = list.length - 1; i >= 0; i--) {
    const mdl = list[i].type === 'assistant' && list[i].message?.model;
    if (mdl && mdl !== '<synthetic>') { cl.lastModel.set(id, mdl); return mdl; }
  }
  return null;
}

// Names given in the Claude desktop app live in its own files, not in the chat transcript (user: a chat renamed on
// the PC kept its old name on the phone). Read them (read-only): %LOCALAPPDATA%\Claude-Data\*\claude-code-sessions\
// <account>\<org>\local_*.json -> { cliSessionId, title, titleSetAtMs }. Missing folder (no desktop app) = nothing.
const desktopTitleCache = new Map(); // file -> { mtime, id, title, at }
function desktopTitles() {
  const out = new Map();
  const root = path.join(process.env.LOCALAPPDATA || '', 'Claude-Data');
  const dirs = (d) => { try { return fs.readdirSync(d, { withFileTypes: true }).filter((e) => e.isDirectory()).map((e) => path.join(d, e.name)); } catch { return []; } };
  for (const inst of dirs(root)) for (const acct of dirs(path.join(inst, 'claude-code-sessions'))) for (const org of dirs(acct)) {
    let files = [];
    try { files = fs.readdirSync(org).filter((f) => /^local_.*\.json$/.test(f)); } catch { continue; }
    for (const f of files) {
      const fp = path.join(org, f);
      try {
        const mtime = fs.statSync(fp).mtimeMs;
        let c = desktopTitleCache.get(fp);
        if (!c || c.mtime !== mtime) {
          const j = JSON.parse(fs.readFileSync(fp, 'utf8'));
          c = { mtime, id: j.cliSessionId, title: j.title, at: Number(j.titleSetAtMs) || 0 };
          desktopTitleCache.set(fp, c);
        }
        if (c.id && c.title) { const o = out.get(c.id); if (!o || c.at > o.at) out.set(c.id, c); }
      } catch { /* being written: next poll */ }
    }
  }
  return out;
}

// Slash commands and skills Claude Code sees in a folder (the user's own included). Needs a short-lived
// Claude Code process, no prompt is sent; kept 10 minutes per folder.
const clCmds = new Map();
async function claudeCommandList(cwd) {
  const hit = clCmds.get(cwd);
  if (hit && Date.now() - hit.at < 600_000) return hit.list;
  const input = inputQueue();
  try {
    const q = query({ prompt: input, options: { cwd, settingSources: ['user', 'project', 'local'], ...CLAUDE_OPTS } });
    const raw = await Promise.race([q.supportedCommands(), new Promise((_, no) => setTimeout(() => no(new Error('timeout')), 20000))]);
    const list = raw.filter((c) => !/\s/.test(c.name.replace(/ \(MCP\)$/, ''))).map((c) => ({ name: c.name, description: c.description || '', kind: 'command', insert: `/${c.name} ` }));
    clCmds.set(cwd, { at: Date.now(), list });
    return list;
  } catch (e) {
    console.error('claude commands:', e.message || e);
    return [{ name: 'compact', description: t('壓縮上下文', 'Compact the context'), kind: 'command', insert: '/compact' }];
  } finally { input.close(); }
}

// Claude Code's own model list. Asking needs a short-lived Claude Code process (no prompt is sent, so it costs
// nothing); the answer is kept for 6 hours. Falls back to the known current models if that fails.
let clModels = null;
async function claudeModelList() {
  if (clModels && Date.now() - clModels.at < 6 * 3600_000) return clModels.list;
  const fallback = ['claude-fable-5-2', 'claude-opus-5-5', 'claude-sonnet-5-5', 'claude-haiku-5-5'].map((v) => ({ value: v, displayName: v }));
  const input = inputQueue();
  try {
    const q = query({ prompt: input, options: { cwd: ROOT, settingSources: ['user'], ...CLAUDE_OPTS } });
    const list = await Promise.race([q.supportedModels(), new Promise((_, no) => setTimeout(() => no(new Error('timeout')), 20000))]);
    clModels = { at: Date.now(), list };
    return list;
  } catch (e) {
    console.error('claude models:', e.message || e);
    return fallback;
  } finally {
    input.close();
  }
}

// ---------- clipboard & files ----------
// Clipboard goes through PowerShell with base64 both ways, so Chinese text survives the console code page.
async function getClipboard() {
  const r = await run('powershell', ['-NoProfile', '-STA', '-Command', '$t = Get-Clipboard -Raw; if ($t) { [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($t)) }']);
  return Buffer.from((r.stdout || '').trim(), 'base64').toString('utf8');
}
async function setClipboard(text) {
  const b64 = Buffer.from(String(text), 'utf8').toString('base64');
  const args = ['-NoProfile', '-STA', '-Command', `Set-Clipboard -Value ([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${b64}')))`];
  // Another app (clipboard history, a password manager) may hold the clipboard for a moment: retry once.
  let r = await run('powershell', args);
  if (!r.ok) { await new Promise((ok) => setTimeout(ok, 400)); r = await run('powershell', args); }
  if (!r.ok) throw new Error(t('剪貼簿寫入失敗：', 'Could not write the clipboard: ') + clip(r.stderr || r.stdout, 300));
}
// One shared folder: files sent from the phone land here, and the phone can download anything put here.
const SHARE_DIR = path.join(os.homedir(), 'Downloads', 'RemoteDeck');
function safeName(n) {
  const b = path.basename(String(n || '')).replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').replace(/^\.+/, '').slice(0, 150);
  return b || 'file';
}
function freeName(n) {
  const ext = path.extname(n), stem = n.slice(0, n.length - ext.length);
  let c = n, i = 1;
  while (fs.existsSync(path.join(SHARE_DIR, c))) c = `${stem} (${i++})${ext}`;
  return c;
}
function listShare() {
  fs.mkdirSync(SHARE_DIR, { recursive: true });
  return fs.readdirSync(SHARE_DIR, { withFileTypes: true }).filter((d) => d.isFile()).map((d) => {
    const st = fs.statSync(path.join(SHARE_DIR, d.name));
    return { name: d.name, size: st.size, mtime: st.mtimeMs };
  }).sort((a, b) => b.mtime - a.mtime).slice(0, 200);
}

// ---------- pinned chats ----------
// The PC holds the one list of pinned chats, so phone and tablet show the same pins (user: "the PC's copy wins").
// The desktop Claude / OpenCode apps keep their own pins internally (not in readable files), so they are not linked.
const PINS_FILE = path.join(HERE, 'pins.json');
function readPins() {
  try { const j = JSON.parse(fs.readFileSync(PINS_FILE, 'utf8')); return { opencode: j.opencode || [], claude: j.claude || [], set: true }; }
  catch { return { opencode: [], claude: [], set: false }; }
}
function writePins(p) {
  fs.writeFileSync(PINS_FILE, JSON.stringify({ opencode: [...new Set(p.opencode)].slice(0, 500), claude: [...new Set(p.claude)].slice(0, 500) }));
  emit({ type: 'pins' });
}

// ---------- pairing ----------
function tailscaleIp() {
  for (const list of Object.values(os.networkInterfaces())) for (const i of list || []) {
    const m = i.family === 'IPv4' && i.address.match(/^100\.(\d+)\./);
    if (m && +m[1] >= 64 && +m[1] <= 127) return i.address;
  }
  return null;
}
// ---------- routes ----------
const server = http.createServer(async (req, res) => {
  const ip = req.socket.remoteAddress;
  if (!ipAllowed(ip)) { logRefusal(ip, 'IP 不在 Tailscale 範圍'); res.writeHead(403); res.end(); return; }
  const url = new URL(req.url, 'http://x');
  const p = url.pathname;
  if (p === '/api/ping') return send(res, 200, { ok: true, app: 'RemoteDeck' });
  // Pairing page: only on this PC itself (opened by the installer / 顯示配對碼.bat), never over the network.
  const local = /^(::ffff:)?127\.0\.0\.1$|^::1$/.test(ip);
  // For the RemoteDeck.exe window (this PC only): pairing info and the QR code as PNG.
  if (p === '/local/info' && local) {
    const tip = tailscaleIp();
    return send(res, 200, { host: tip ? `${tip}:${CFG.port}` : '', token: CFG.token, tailscale: !!tip, port: CFG.port, backends: enabledTools(), tools: toolsState(), version: VERSION, latest, shareDir: SHARE_DIR });
  }
  if (p === '/local/tools' && local && req.method === 'POST') {
    const b = await readBody(req);
    if (!(b.name in INSTALLED)) return send(res, 400, { error: 'unknown tool' });
    CFG.tools = { ...(CFG.tools || {}), [b.name]: !!b.on };
    fs.writeFileSync(CONFIG_PATH, JSON.stringify(CFG, null, 2));
    emit({ type: 'tools' });
    return send(res, 200, { tools: toolsState() });
  }
  if (p === '/local/qr.png' && local) {
    const tip = tailscaleIp();
    if (!tip) { res.writeHead(404); res.end(); return; }
    const link = `remotedeck://pair?host=${encodeURIComponent(`${tip}:${CFG.port}`)}&token=${encodeURIComponent(CFG.token)}`;
    // Drawn at the exact size the window shows it (?w=) so it is never rescaled and blurred; low error correction = fewer,
    // bigger squares and a 4-square quiet zone, which older phone cameras read much more easily off a screen.
    const w = Math.min(800, Math.max(160, parseInt(url.searchParams.get('w'), 10) || 360));
    const png = await QRCode.toBuffer(link, { type: 'png', errorCorrectionLevel: 'L', margin: 4, width: w, color: { dark: '#000000', light: '#ffffff' } });
    res.writeHead(200, { 'Content-Type': 'image/png', 'Cache-Control': 'no-store' }); res.end(png); return;
  }
  if (req.headers['x-lang'] === 'zh' || req.headers['x-lang'] === 'en') UI_LANG = req.headers['x-lang'];
  if (!tokenOk(req)) { logRefusal(ip, '連線碼錯誤 ' + p); return send(res, 401, { error: t('連線碼錯誤', 'Wrong code') }); }
  try {
    if (p === '/api/events') {
      res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
      res.write(': hello\n\n');
      clients.add(res);
      req.on('close', () => clients.delete(res));
      return;
    }
    if (p === '/api/status' && req.method === 'GET') return send(res, 200, await status());
    if (p === '/api/input' && req.method === 'POST') {
      const body = await readBody(req);
      return send(res, 200, { ok: true, sent: sendInput(Array.isArray(body.cmds) ? body.cmds.slice(0, 200) : []) });
    }
    if (p === '/api/screenshot' && req.method === 'GET') {
      const q = url.searchParams.get('q');
      const img = q === 'live' ? await liveFrame() : await screenshot(q === 'hq');
      res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Content-Length': img.length, 'Cache-Control': 'no-store' });
      return res.end(img);
    }
    if (p === '/api/sleep' && req.method === 'POST') {
      send(res, 200, { ok: true });
      // Delay so the reply reaches the phone before the network goes down.
      // Hibernate (S4), not standby: this PC only has Modern Standby (S0ix), and in S0ix its NIC ignores the
      // Wake-on-LAN packet (tested 2026-12-20: relay sent it, nothing woke). From hibernate the relay's packet wakes
      // it (tested: woke 21 s after the packet, nobody touching it). Needs `powercfg /hibernate on` (admin, done once).
      // If hibernate is off, fall back to turning the display off = Modern Standby (sleeps, but cannot be woken remotely).
      setTimeout(async () => {
        const r = await run('shutdown.exe', ['/h']);
        if (!r.ok) { console.error('hibernate failed, falling back to standby:', clip(r.stderr || r.stdout || '', 200)); inputHelper().stdin.write('screenoff\n'); }
      }, 1500);
      return;
    }
    if (p === '/api/image' && req.method === 'GET') {
      const f = url.searchParams.get('path') || '';
      if (!imageAllowed(f)) return send(res, 404, { error: t('沒有這張圖，或不在專案資料夾裡', 'Image not found, or outside the project folders') });
      const ext = path.extname(f).slice(1).toLowerCase().replace('jpg', 'jpeg');
      res.writeHead(200, { 'Content-Type': 'image/' + ext, 'Cache-Control': 'private, max-age=86400' });
      return fs.createReadStream(path.resolve(f)).pipe(res);
    }
    if (p === '/api/relay' && req.method === 'POST') { const b = await readBody(req); return send(res, 200, setRelay(b.addr, b.name)); }
    if (p === '/api/pins' && req.method === 'GET') return send(res, 200, readPins());
    if (p === '/api/pins' && req.method === 'POST') {
      const body = await readBody(req);
      const cur = readPins();
      // First device to connect seeds the list with the pins it already had; after that the PC's list wins.
      if (body.seed) { if (!cur.set) writePins({ opencode: (body.opencode || []).map(String), claude: (body.claude || []).map(String) }); return send(res, 200, readPins()); }
      const b = body.backend === 'claude' ? 'claude' : body.backend === 'opencode' ? 'opencode' : null;
      if (!b || typeof body.id !== 'string') return send(res, 400, { error: t('參數錯誤', 'Bad request') });
      cur[b] = cur[b].filter((x) => x !== body.id);
      if (body.pinned) cur[b].unshift(body.id);
      writePins(cur); return send(res, 200, readPins());
    }
    if (p === '/api/busy' && req.method === 'GET') return send(res, 200, await busyInfo());
    if (p === '/api/clipboard' && req.method === 'GET') return send(res, 200, { text: await getClipboard() });
    if (p === '/api/clipboard' && req.method === 'POST') {
      const body = await readBody(req);
      const t = String(body.text ?? '');
      if (!t || t.length > 100000) return send(res, 400, { error: t('剪貼簿內容是空的或太長', 'Clipboard text is empty or too long') });
      await setClipboard(t); return send(res, 200, { ok: true });
    }
    if (p === '/api/files' && req.method === 'GET') return send(res, 200, { dir: SHARE_DIR, files: listShare() });
    if (p === '/api/files' && req.method === 'POST') {
      fs.mkdirSync(SHARE_DIR, { recursive: true });
      const name = freeName(safeName(url.searchParams.get('name')));
      const dest = path.join(SHARE_DIR, name), tmp = dest + '.part';
      await new Promise((ok, bad) => { const w = fs.createWriteStream(tmp); req.pipe(w); w.on('finish', ok); w.on('error', bad); req.on('error', bad); req.on('aborted', () => bad(new Error(t('上傳中斷', 'Upload interrupted')))); })
        .catch((e) => { fs.rmSync(tmp, { force: true }); throw e; });
      fs.renameSync(tmp, dest);
      return send(res, 200, { ok: true, name });
    }
    if (p.startsWith('/api/files/') && req.method === 'GET') {
      const name = safeName(decodeURIComponent(p.slice('/api/files/'.length)));
      const f = path.join(SHARE_DIR, name);
      if (!fs.existsSync(f) || !fs.statSync(f).isFile()) return send(res, 404, { error: t('找不到檔案', 'File not found') });
      res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': fs.statSync(f).size });
      return fs.createReadStream(f).pipe(res);
    }
    if (p === '/api/lock' && req.method === 'POST') { await run('rundll32.exe', ['user32.dll,LockWorkStation']); return send(res, 200, { ok: true }); }

    let m = p.match(/^\/api\/models\/([\w-]+)\/(start|stop|chat)$/);
    if (m && req.method === 'POST') {
      const model = CFG.models.find((x) => x.id === m[1]);
      if (!model) return send(res, 404, { error: t('沒有這個模型', 'No such model') });
      if (m[2] === 'start') return send(res, 200, await modelStart(model));
      if (m[2] === 'stop') return send(res, 200, await modelStop(model));
      return await modelChat(model, await readBody(req), res);
    }

    m = p.match(/^\/api\/agents\/(opencode|claude|codex)(\/.*)?$/);
    if (m) {
      const b = BACKENDS[m[1]]; const rest = m[2] || '/';
      let mm;
      if (req.method !== 'GET') sessCache.delete(m[1]); // anything that changes a session makes the cached list stale
      if (rest === '/sessions' && req.method === 'GET') return send(res, 200, await cachedSessions(m[1], b));
      if (rest === '/sessions' && req.method === 'POST') return send(res, 200, await b.create(withFiles(await readBody(req))));
      if (rest === '/models' && req.method === 'GET') return send(res, 200, await b.models());
      if (rest === '/pending' && req.method === 'GET') return send(res, 200, await b.pending(url.searchParams.get('session')));
      if ((mm = rest.match(/^\/pending\/([\w-]+)$/)) && req.method === 'POST') return send(res, 200, await b.answer(mm[1], await readBody(req)));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)$/)) && req.method === 'DELETE') return send(res, 200, await b.remove(mm[1]));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/messages$/)) && req.method === 'GET') return send(res, 200, await b.messages(mm[1]));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/prompt$/)) && req.method === 'POST') return send(res, 200, await b.prompt(mm[1], withFiles(await readBody(req))));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/context$/)) && req.method === 'GET') return send(res, 200, await b.context(mm[1]));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/options$/)) && req.method === 'GET') return send(res, 200, await b.options(mm[1]));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/options$/)) && req.method === 'POST') return send(res, 200, await b.setOptions(mm[1], await readBody(req)));
      if (rest === '/limits' && req.method === 'GET') return send(res, 200, await b.limits());
      if (rest === '/commands' && req.method === 'GET') return send(res, 200, await b.commands(url.searchParams.get('cwd') || ROOT));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/title$/)) && req.method === 'POST') {
        const t = String((await readBody(req)).title || '').trim().slice(0, 120);
        if (!t) return send(res, 400, { error: t('名稱不能是空的', 'Name cannot be empty') });
        return send(res, 200, await b.rename(mm[1], t));
      }
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/interrupt$/)) && req.method === 'POST') return send(res, 200, await b.interrupt(mm[1]));
      if ((mm = rest.match(/^\/sessions\/([\w-]+)\/model$/)) && req.method === 'POST') return send(res, 200, await b.setModel(mm[1], await readBody(req)));
    }
    send(res, 404, { error: 'not found' });
  } catch (e) {
    console.error(p, e);
    if (!res.headersSent) send(res, 500, { error: String(e.message || e) });
    else res.end();
  }
});

server.listen(CFG.port, '0.0.0.0', () => {
  const ts = Object.values(os.networkInterfaces()).flat().find((i) => i && i.family === 'IPv4' && i.address.startsWith('100.'));
  console.log(`RemoteDeck server v${VERSION} listening on port ${CFG.port} (Tailscale ${tailscaleIp() || 'not connected'})`);
});
