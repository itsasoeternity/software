const express = require('express');
const multer = require('multer');
const chokidar = require('chokidar');
const QRCode = require('qrcode');
const crypto = require('crypto');
const fs = require('fs');
const os = require('os');
const path = require('path');

const { PRESETS } = require('./presets');
const { processPhoto } = require('./processor');
const { Store, ensureDir } = require('./store');

// ---------------------------------------------------------------- config
const ROOT = path.resolve(__dirname, '..');
const PORT = Number(process.env.PORT || 8080);
const DATA_DIR = ensureDir(path.resolve(process.env.DATA_DIR || path.join(ROOT, 'data')));
const HOTFOLDER = ensureDir(path.resolve(process.env.HOTFOLDER || path.join(ROOT, 'hotfolder')));
const EVENTS_DIR = ensureDir(path.join(DATA_DIR, 'events'));
const ADMIN_PIN = process.env.ADMIN_PIN || '';
const FTP_PORT = Number(process.env.FTP_PORT || 2121);
const FTP_USER = process.env.FTP_USER || 'camera';
const FTP_PASS = process.env.FTP_PASS || 'camera';
const PHOTO_EXT = new Set(['.jpg', '.jpeg', '.png', '.heic', '.heif', '.tif', '.tiff', '.webp']);

function lanIp() {
  for (const list of Object.values(os.networkInterfaces())) {
    for (const i of list || []) if (i.family === 'IPv4' && !i.internal) return i.address;
  }
  return 'localhost';
}

const slugify = (s) =>
  String(s || 'event').toLowerCase().normalize('NFKD').replace(/[^\w]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40) || 'event';

const store = new Store(path.join(DATA_DIR, 'db.json'), {
  eventName: 'My Event',
  preset: 'wedding_warm',
  custom: null, // per-slider overrides on top of the preset
  watermarkText: '',
  useLogo: false,
  maxSize: 2400,
  quality: 90,
  publicUrl: process.env.PUBLIC_URL || '',
});

const baseUrl = () => (store.settings.publicUrl || `http://${lanIp()}:${PORT}`).replace(/\/+$/, '');
const eventSlug = () => slugify(store.settings.eventName);
const eventDir = (slug, sub) => ensureDir(path.join(EVENTS_DIR, slug, sub));
const LOGO_PATH = path.join(DATA_DIR, 'logo.png');

function currentEdit() {
  const preset = PRESETS[store.settings.preset] || PRESETS.natural;
  const { label, ...values } = preset;
  return { ...values, ...(store.settings.custom || {}) };
}

function publicPhoto(p) {
  return {
    ...p,
    url: `/media/${p.event}/edited/${p.id}.jpg?v=${p.version || 1}`,
    thumb: `/media/${p.event}/thumbs/${p.id}.jpg?v=${p.version || 1}`,
    shareUrl: `${baseUrl()}/p/${p.id}`,
  };
}

// ---------------------------------------------------------------- live updates (SSE)
const clients = new Set();
function broadcast(type, payload) {
  const msg = `event: ${type}\ndata: ${JSON.stringify(payload)}\n\n`;
  for (const res of clients) res.write(msg);
}

// ---------------------------------------------------------------- processing queue
let queue = Promise.resolve();
const enqueue = (fn) => (queue = queue.then(fn).catch((err) => console.error(err)));

async function moveFile(src, dest) {
  try {
    await fs.promises.rename(src, dest);
  } catch {
    await fs.promises.copyFile(src, dest);
    await fs.promises.unlink(src).catch(() => {});
  }
}

async function renderPhoto(p) {
  const s = store.settings;
  await processPhoto(path.join(EVENTS_DIR, p.event, 'originals', p.original), {
    edit: p.edit,
    outPath: path.join(eventDir(p.event, 'edited'), `${p.id}.jpg`),
    thumbPath: path.join(eventDir(p.event, 'thumbs'), `${p.id}.jpg`),
    maxSize: s.maxSize,
    quality: s.quality,
    watermarkText: s.watermarkText,
    logoPath: s.useLogo ? LOGO_PATH : null,
  });
}

/** Take a file (from hot folder, FTP or upload), store the original and auto-edit it. */
function ingest(filePath, originalName, { move = true } = {}) {
  const ext = path.extname(originalName || filePath).toLowerCase();
  if (!PHOTO_EXT.has(ext)) {
    console.log(`Skipping ${path.basename(filePath)} (not a JPEG/HEIC/PNG; set the camera to save JPEG too)`);
    return;
  }
  return enqueue(async () => {
    const started = Date.now();
    const id = crypto.randomBytes(5).toString('hex');
    const slug = eventSlug();
    const original = `${id}${ext}`;
    const dest = path.join(eventDir(slug, 'originals'), original);
    if (move) await moveFile(filePath, dest);
    else await fs.promises.copyFile(filePath, dest);

    const photo = {
      id, event: slug, eventName: store.settings.eventName,
      name: path.basename(originalName || filePath), original,
      preset: store.settings.preset, edit: currentEdit(),
      createdAt: new Date().toISOString(), version: 1,
    };
    broadcast('processing', { id, name: photo.name });
    try {
      await renderPhoto(photo);
    } catch (err) {
      console.error(`Failed to edit ${photo.name}:`, err.message);
      broadcast('failed', { id, name: photo.name, error: err.message });
      return;
    }
    store.addPhoto(photo);
    console.log(`✓ ${photo.name} → ${baseUrl()}/p/${id}  (${Date.now() - started} ms)`);
    broadcast('photo', publicPhoto(photo));
  });
}

// ---------------------------------------------------------------- hot folder watcher
chokidar
  .watch(HOTFOLDER, {
    ignoreInitial: false,
    depth: 5,
    ignored: (p) => path.basename(p).startsWith('.'),
    awaitWriteFinish: { stabilityThreshold: 600, pollInterval: 100 },
  })
  .on('add', (file) => ingest(file));

// ---------------------------------------------------------------- FTP server (camera "FTP transfer")
if (process.env.FTP !== 'off') {
  try {
    const FtpSrv = require('ftp-srv');
    const ftp = new FtpSrv({
      url: `ftp://0.0.0.0:${FTP_PORT}`,
      pasv_url: lanIp(),
      pasv_min: 30000,
      pasv_max: 30100,
      anonymous: false,
      greeting: 'Instant Photo Share',
      log: { trace() {}, debug() {}, info() {}, warn: console.warn, error: console.error, child() { return this; } },
    });
    ftp.on('login', ({ username, password }, resolve, reject) => {
      if (username === FTP_USER && password === FTP_PASS) resolve({ root: HOTFOLDER });
      else reject(new Error('Bad FTP login'));
    });
    ftp.on('client-error', ({ error }) => console.warn('FTP client error:', error && error.message));
    ftp.listen().catch((err) => console.warn('FTP server not started:', err.message));
  } catch (err) {
    console.warn('FTP server not available:', err.message);
  }
}

// ---------------------------------------------------------------- web app
const app = express();
app.use(express.json({ limit: '1mb' }));
const upload = multer({ dest: ensureDir(path.join(DATA_DIR, 'incoming')), limits: { fileSize: 80 * 1024 * 1024 } });

function requireAdmin(req, res, next) {
  if (!ADMIN_PIN) return next();
  const cookie = /(?:^|;\s*)pin=([^;]+)/.exec(req.headers.cookie || '');
  if (req.query.pin === ADMIN_PIN) {
    res.setHeader('Set-Cookie', `pin=${encodeURIComponent(ADMIN_PIN)}; Path=/; HttpOnly; SameSite=Lax; Max-Age=2592000`);
    return next();
  }
  if (cookie && decodeURIComponent(cookie[1]) === ADMIN_PIN) return next();
  if (req.path.startsWith('/api/')) return res.status(401).json({ error: 'PIN required' });
  res.status(401).send('<p style="font-family:sans-serif">Open <code>/admin?pin=YOUR_PIN</code> to use the dashboard.</p>');
}

// Edited photos and thumbnails only; originals are never served.
app.use('/media/:slug/:kind/:file', (req, res) => {
  const { slug, kind, file } = req.params;
  if (!['edited', 'thumbs'].includes(kind) || !/^[\w-]+$/.test(slug) || !/^[a-f0-9]+\.jpg$/.test(file)) return res.sendStatus(404);
  res.setHeader('Cache-Control', 'public, max-age=300');
  res.sendFile(path.join(EVENTS_DIR, slug, kind, file), (err) => err && !res.headersSent && res.sendStatus(404));
});

app.use('/static', express.static(path.join(ROOT, 'public'), { index: false }));
app.get('/', (req, res) => res.redirect('/admin'));

// ---- guest pages
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const guestTemplate = fs.readFileSync(path.join(ROOT, 'public', 'photo.html'), 'utf8');
const galleryTemplate = fs.readFileSync(path.join(ROOT, 'public', 'gallery.html'), 'utf8');

app.get('/p/:id', (req, res) => {
  const p = store.getPhoto(req.params.id);
  if (!p) return res.status(404).send('Photo not found');
  const pp = publicPhoto(p);
  res.send(
    guestTemplate
      .replaceAll('{{EVENT}}', esc(p.eventName))
      .replaceAll('{{IMG}}', esc(pp.url))
      .replaceAll('{{DOWNLOAD}}', esc(`/d/${p.id}`))
      .replaceAll('{{SHARE_URL}}', esc(pp.shareUrl))
      .replaceAll('{{GALLERY}}', esc(`/e/${p.event}`))
      .replaceAll('{{FILENAME}}', esc(`${p.event}-${p.id}.jpg`))
  );
});

app.get('/d/:id', (req, res) => {
  const p = store.getPhoto(req.params.id);
  if (!p) return res.sendStatus(404);
  res.download(path.join(EVENTS_DIR, p.event, 'edited', `${p.id}.jpg`), `${p.event}-${p.id}.jpg`);
});

app.get('/e/:slug', (req, res) => {
  const photos = store.photosFor(req.params.slug);
  const name = photos[0]?.eventName || req.params.slug;
  const items = photos
    .map(publicPhoto)
    .map((p) => `<a href="/p/${p.id}"><img loading="lazy" src="${esc(p.thumb)}" alt=""></a>`)
    .join('\n');
  res.send(galleryTemplate.replaceAll('{{EVENT}}', esc(name)).replace('{{ITEMS}}', items || '<p class="empty">No photos yet.</p>'));
});

app.get('/qr/p/:id.png', async (req, res) => {
  if (!store.getPhoto(req.params.id)) return res.sendStatus(404);
  res.type('png').send(await QRCode.toBuffer(`${baseUrl()}/p/${req.params.id}`, { width: 600, margin: 2 }));
});
app.get('/qr/e/:slug.png', async (req, res) => {
  res.type('png').send(await QRCode.toBuffer(`${baseUrl()}/e/${slugify(req.params.slug)}`, { width: 600, margin: 2 }));
});

// ---- operator dashboard + API
app.get('/admin', requireAdmin, (req, res) => res.sendFile(path.join(ROOT, 'public', 'admin.html')));
app.use('/api', requireAdmin);

app.get('/api/state', (req, res) => {
  const slug = eventSlug();
  res.json({
    settings: store.settings,
    edit: currentEdit(),
    presets: Object.fromEntries(Object.entries(PRESETS).map(([k, v]) => [k, v])),
    event: { slug, galleryUrl: `${baseUrl()}/e/${slug}` },
    photos: store.photosFor(slug).slice(0, 200).map(publicPhoto),
    events: store.events(),
    baseUrl: baseUrl(),
    hasLogo: fs.existsSync(LOGO_PATH),
    ingest: { hotfolder: HOTFOLDER, ftp: process.env.FTP === 'off' ? null : { host: lanIp(), port: FTP_PORT, user: FTP_USER } },
  });
});

app.post('/api/settings', (req, res) => {
  const allowed = ['eventName', 'preset', 'custom', 'watermarkText', 'useLogo', 'maxSize', 'quality', 'publicUrl'];
  const patch = {};
  for (const k of allowed) if (k in req.body) patch[k] = req.body[k];
  if (patch.preset && !PRESETS[patch.preset]) return res.status(400).json({ error: 'Unknown preset' });
  if ('preset' in patch && !('custom' in patch)) patch.custom = null; // picking a preset resets sliders
  if (patch.maxSize) patch.maxSize = Math.min(6000, Math.max(800, Number(patch.maxSize) || 2400));
  if (patch.quality) patch.quality = Math.min(100, Math.max(50, Number(patch.quality) || 90));
  if (typeof patch.eventName === 'string') patch.eventName = patch.eventName.trim().slice(0, 80) || 'My Event';
  store.updateSettings(patch);
  broadcast('settings', {});
  res.json({ ok: true });
});

app.post('/api/upload', upload.array('photos', 200), (req, res) => {
  for (const f of req.files || []) ingest(f.path, f.originalname);
  res.json({ queued: (req.files || []).length });
});

app.post('/api/logo', upload.single('logo'), async (req, res) => {
  if (!req.file) return res.status(400).json({ error: 'No file' });
  try {
    await require('sharp')(req.file.path).png().toFile(LOGO_PATH);
    store.updateSettings({ useLogo: true });
    res.json({ ok: true });
  } catch (err) {
    res.status(400).json({ error: err.message });
  } finally {
    fs.promises.unlink(req.file.path).catch(() => {});
  }
});
app.get('/api/logo.png', (req, res) => (fs.existsSync(LOGO_PATH) ? res.sendFile(LOGO_PATH) : res.sendStatus(404)));

app.post('/api/photos/:id/reprocess', (req, res) => {
  const p = store.getPhoto(req.params.id);
  if (!p) return res.sendStatus(404);
  enqueue(async () => {
    const edit = currentEdit();
    broadcast('processing', { id: p.id, name: p.name });
    try {
      await renderPhoto({ ...p, edit });
    } catch (err) {
      console.error(`Failed to re-edit ${p.name}:`, err.message);
      return broadcast('failed', { id: p.id, name: p.name, error: err.message });
    }
    const updated = store.updatePhoto(p.id, { edit, preset: store.settings.preset, version: (p.version || 1) + 1 });
    broadcast('photo-updated', publicPhoto(updated));
  });
  res.json({ ok: true });
});

app.delete('/api/photos/:id', (req, res) => {
  const p = store.getPhoto(req.params.id);
  if (!p) return res.sendStatus(404);
  store.removePhoto(p.id);
  for (const f of [['originals', p.original], ['edited', `${p.id}.jpg`], ['thumbs', `${p.id}.jpg`]]) {
    fs.promises.unlink(path.join(EVENTS_DIR, p.event, ...f)).catch(() => {});
  }
  broadcast('photo-deleted', { id: p.id });
  res.json({ ok: true });
});

app.get('/api/stream', (req, res) => {
  res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
  res.write('retry: 2000\n\n');
  clients.add(res);
  const ping = setInterval(() => res.write(': ping\n\n'), 20000);
  req.on('close', () => { clearInterval(ping); clients.delete(res); });
});

app.listen(PORT, '0.0.0.0', () => {
  console.log(`\nInstant Photo Share is running`);
  console.log(`  Dashboard : http://localhost:${PORT}/admin   (on other devices: http://${lanIp()}:${PORT}/admin)`);
  console.log(`  Guest links use: ${baseUrl()}`);
  console.log(`  Hot folder: ${HOTFOLDER}`);
  if (process.env.FTP !== 'off') console.log(`  Camera FTP: ftp://${lanIp()}:${FTP_PORT}  user "${FTP_USER}"  password "${FTP_PASS}"`);
  console.log('');
});
