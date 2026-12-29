// CheatCheck panel: links apps to players, stores reports, alerts Discord. Node 18+, no packages.
'use strict';
const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const env = process.env;
const PORT = Number(env.PORT || 8080);
const DATA = env.DATA_FILE || path.join(__dirname, 'data.json');
const WEBHOOK = env.DISCORD_WEBHOOK || '';
const SECURE = env.INSECURE_LOCAL_TEST !== '1';
for (const k of ['PLUGIN_KEY', 'ADMIN_PASSWORD']) {
  if (!env[k] || env[k].length < 12) {
    console.error(`Set ${k} to a secret of at least 12 characters.`);
    process.exit(1);
  }
}

const MINUTE = 60000, DAY = 86400000;
const KEEP_DAYS = 90;
const sigPath = [path.join(__dirname, 'signatures.txt'), path.join(__dirname, '../core/resources/signatures.txt')].find(fs.existsSync);
const BASE_SIGS = fs.readFileSync(sigPath, 'utf8');
const PAGE = fs.readFileSync(path.join(__dirname, 'panel.html'));

let db = { players: {}, rules: '', events: [], seq: 0 };
if (fs.existsSync(DATA)) db = JSON.parse(fs.readFileSync(DATA, 'utf8'));
const codes = new Map();    // code -> { uuid, until }
const sessions = new Map(); // session -> expiry
const tries = new Map();    // "kind ip" -> { n, until }

let saving = null;
function save() {
  if (saving) return;
  saving = setTimeout(() => {
    saving = null;
    fs.writeFileSync(DATA + '.tmp', JSON.stringify(db), { mode: 0o600 });
    fs.renameSync(DATA + '.tmp', DATA);
  }, 200);
}

const sha = s => crypto.createHash('sha256').update(s).digest('hex');
const same = (a, b) => crypto.timingSafeEqual(Buffer.from(sha(a)), Buffer.from(sha(b)));
const text = (v, max) => String(v ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').slice(0, max);
const count = v => Math.max(0, Math.min(1e7, Number(v) | 0));

class Fail extends Error { constructor(status, msg) { super(msg); this.status = status; } }

function limit(kind, req, max) {
  // IP_HEADER is for hosts that name the visitor in their own header (Render: cf-connecting-ip).
  // Behind a proxy such as Caddy, the last forwarded address is the one the proxy itself added.
  const fwd = (env.IP_HEADER && String(req.headers[env.IP_HEADER] || '').trim())
    || (env.TRUST_PROXY === '1' && String(req.headers['x-forwarded-for'] || '').split(',').pop().trim());
  const key = kind + ' ' + (fwd || req.socket.remoteAddress);
  const now = Date.now();
  let t = tries.get(key);
  if (!t || t.until < now) tries.set(key, t = { n: 0, until: now + 10 * MINUTE });
  if (++t.n > max) throw new Fail(429, 'Too many tries. Wait 10 minutes.');
}

function body(req) {
  return new Promise((ok, no) => {
    let size = 0; const parts = [];
    req.on('data', d => {
      size += d.length;
      if (size > 200000) { no(new Fail(413, 'Too large')); req.destroy(); } else parts.push(d);
    });
    req.on('error', no);
    req.on('end', () => {
      try {
        const v = JSON.parse(Buffer.concat(parts).toString('utf8') || '{}');
        if (!v || typeof v !== 'object') throw 0;
        ok(v);
      } catch { no(new Fail(400, 'Bad request')); }
    });
  });
}

const bearer = req => (String(req.headers.authorization || '').match(/^Bearer (.+)$/) || [])[1] || '';

function needPlugin(req) {
  if (!same(bearer(req), env.PLUGIN_KEY)) throw new Fail(401, 'Wrong plugin key');
}

// Device tokens are signed, so links keep working after a free host wipes data.json.
// Changing PLUGIN_KEY unlinks every device.
const sign = s => crypto.createHmac('sha256', 'device-link ' + env.PLUGIN_KEY).update(s).digest('hex');
const blank = uuid => ({ uuid, findings: [], allowed: [], token: null, device: '', checked: 0, lastScan: 0 });

function makeToken(p) {
  const body = Buffer.from(JSON.stringify([p.uuid, p.name, p.device, p.edition, Date.now(), crypto.randomInt(1e9)])).toString('base64url');
  return body + '.' + sign(body);
}

function needApp(req) {
  const no = new Fail(401, 'This device is not linked');
  const t = bearer(req), [body, sig] = t.split('.');
  if (!sig || !same(sig, sign(body))) throw no;
  const [uuid, name, device, edition, issued] = JSON.parse(Buffer.from(body, 'base64url').toString('utf8'));
  let p = db.players[uuid];
  if (p && p.token) {
    if (p.token !== sha(t)) throw no;
    return p;
  }
  if (p && p.unlinkedAt >= issued) throw no;
  p = db.players[uuid] ??= blank(uuid);
  Object.assign(p, { name: p.name || name, edition: p.edition || edition, device, token: sha(t), agreed: issued, want: true });
  save();
  return p;
}

function needStaff(req) {
  const s = (String(req.headers.cookie || '').match(/(?:^|; )s=([a-f0-9]{64})/) || [])[1];
  if (!s || !(sessions.get(s) > Date.now())) throw new Fail(401, 'Log in first');
  if (req.method === 'POST' && !/^application\/json/.test(req.headers['content-type'] || '')) throw new Fail(400, 'Bad request');
  return s;
}

const findKey = f => [f.label, f.file, f.place].join('|');
const open = p => p.findings.filter(f => !p.allowed.includes(findKey(f)));

function verdict(p) {
  const o = open(p);
  return o.some(f => f.level === 'high') ? 'high' : o.length ? 'review' : 'clean';
}

function newCode(uuid) {
  for (const [c, v] of codes) {
    if (v.until < Date.now()) codes.delete(c);
    else if (v.uuid === uuid) return c;
  }
  const abc = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789';
  let c;
  do { c = Array.from({ length: 8 }, () => abc[crypto.randomInt(abc.length)]).join(''); } while (codes.has(c));
  codes.set(c, { uuid, until: Date.now() + 10 * MINUTE });
  return c;
}

function event(p, msg) {
  db.events.push({ id: ++db.seq, at: Date.now(), uuid: p.uuid, name: p.name, level: verdict(p), msg });
  db.events = db.events.slice(-300);
}

async function discord(p, found) {
  if (!WEBHOOK) return;
  const clean = s => s.replace(/[`*_~|<>@\\[\]()]/g, ' ');
  const high = found.some(f => f.level === 'high');
  const res = await fetch(WEBHOOK, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    signal: AbortSignal.timeout(10000),
    body: JSON.stringify({
      allowed_mentions: { parse: [] },
      embeds: [{
        title: `${clean(p.name)}: ${high ? 'cheat found' : 'needs a look'}`,
        color: high ? 0xc0392b : 0xd68910,
        description: found.slice(0, 10).map(f => `**${clean(f.label)}** in ${clean(f.place)}\n${clean(f.file)} (${clean(f.reason)})`).join('\n').slice(0, 3500),
        footer: { text: `${p.device}, ${p.checked} files checked. Review before you ban.` },
      }],
    }),
  });
  if (!res.ok) throw new Error('Discord answered ' + res.status);
}

const kv = o => Object.entries(o).map(([k, v]) => `${k}=${v}`).join('\n') + '\n';

const routes = {
  // ---- Minecraft plugin ----
  async 'POST /api/plugin/join'(req) {
    needPlugin(req);
    const b = await body(req);
    const uuid = String(b.uuid || '').toLowerCase();
    if (!/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(uuid)) throw new Fail(400, 'Bad uuid');
    const p = db.players[uuid] ??= blank(uuid);
    p.name = text(b.name, 40);
    p.edition = b.bedrock ? 'Bedrock' : 'Java';
    p.lastJoin = Date.now();
    save();
    if (!p.token) return kv({ status: 'unlinked', code: newCode(uuid) });
    const age = Date.now() - p.lastScan;
    if (age > 2 * MINUTE) p.want = true;
    const maxAge = Math.max(5, count(b.maxAge) || 60) * MINUTE;
    return kv({ status: age > maxAge ? 'stale' : verdict(p), found: [...new Set(open(p).map(f => f.label))].join(', ') });
  },
  async 'GET /api/plugin/events'(req, url) {
    needPlugin(req);
    const q = url.searchParams.get('since');
    const since = q === null || Number(q) > db.seq ? db.seq : count(q);
    const list = db.events.filter(e => e.id > since);
    return kv({ seq: db.seq }) + list.map(e => `event=${e.level} ${e.name}: ${e.msg}\n`).join('');
  },

  // ---- Player apps ----
  async 'POST /api/app/link'(req) {
    limit('link', req, 15);
    const b = await body(req);
    if (b.consent !== true) throw new Fail(400, 'The player must agree first');
    const code = String(b.code || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
    const c = codes.get(code);
    if (!c || c.until < Date.now()) throw new Fail(400, 'That code is wrong or expired. Join the server for a new one.');
    codes.delete(code);
    const p = db.players[c.uuid];
    if (!p) throw new Fail(400, 'Join the server for a new code.');
    p.device = text(b.device, 60);
    const token = makeToken(p);
    Object.assign(p, { token: sha(token), agreed: Date.now(), want: true, lastScan: 0 });
    event(p, 'linked ' + p.device);
    save();
    return kv({ token, name: p.name });
  },
  async 'GET /api/app/poll'(req) {
    const p = needApp(req);
    return kv({ scan: p.want ? 1 : 0 });
  },
  async 'GET /api/app/signatures'(req) {
    needApp(req);
    return BASE_SIGS + '\n' + db.rules;
  },
  async 'POST /api/app/report'(req) {
    const p = needApp(req);
    const b = await body(req);
    const before = new Set(p.findings.map(findKey));
    p.findings = (Array.isArray(b.findings) ? b.findings : []).slice(0, 100).map(f => ({
      file: text(f?.file, 160), place: text(f?.place, 60), label: text(f?.label, 60),
      reason: text(f?.reason, 60), level: f?.level === 'high' ? 'high' : 'review',
    }));
    Object.assign(p, { checked: count(b.checked), unreadable: count(b.unreadable), cutShort: !!b.cutShort, lastScan: Date.now(), want: false });
    const fresh = open(p).filter(f => !before.has(findKey(f)));
    if (fresh.length) {
      event(p, fresh.slice(0, 5).map(f => `${f.label} (${f.reason})`).join(', '));
      discord(p, fresh).catch(e => console.error('Discord alert failed:', e.message));
    }
    save();
    return kv({ ok: 1 });
  },
  async 'POST /api/app/unlink'(req) {
    const p = needApp(req);
    p.token = null; p.want = false; p.unlinkedAt = Date.now();
    event(p, 'stopped the checks and unlinked');
    save();
    return kv({ ok: 1 });
  },

  // ---- Staff panel ----
  async 'POST /api/panel/login'(req, url, res) {
    limit('login', req, 10);
    const b = await body(req);
    if (!same(String(b.password || ''), env.ADMIN_PASSWORD)) throw new Fail(401, 'Wrong password');
    const s = crypto.randomBytes(32).toString('hex');
    sessions.set(s, Date.now() + DAY / 2);
    res.setHeader('set-cookie', `s=${s}; Path=/; HttpOnly; SameSite=Strict; Max-Age=43200${SECURE ? '; Secure' : ''}`);
    return { ok: true };
  },
  async 'POST /api/panel/logout'(req) {
    sessions.delete(needStaff(req));
    return { ok: true };
  },
  async 'GET /api/panel/state'(req) {
    needStaff(req);
    return {
      rules: db.rules,
      events: db.events.slice(-50).reverse(),
      players: Object.values(db.players).map(({ token, ...p }) => ({
        ...p, linked: !!token, verdict: verdict(p),
        findings: p.findings.map(f => ({ ...f, key: findKey(f), allowed: p.allowed.includes(findKey(f)) })),
      })).sort((a, b) => (b.lastJoin || 0) - (a.lastJoin || 0)),
    };
  },
  async 'POST /api/panel/action'(req) {
    needStaff(req);
    const b = await body(req);
    if (b.do === 'rules') {
      const rules = String(b.rules || '').replace(/\r/g, '');
      if (rules.length > 50000) throw new Fail(400, 'Too many rules');
      rules.split('\n').forEach((l, i) => {
        if (l.trim() && !l.startsWith('#') && !/^(id|class|name|dir|app|hash)\|[^|]{3,200}\|[^|]{1,60}\|(high|review)$/.test(l.trim()))
          throw new Fail(400, `Line ${i + 1} must look like: name|badclient|Bad Client|review`);
      });
      db.rules = rules;
      for (const p of Object.values(db.players)) if (p.token) p.want = true;
    } else {
      const p = Object.hasOwn(db.players, String(b.uuid)) && db.players[b.uuid];
      if (!p) throw new Fail(404, 'No such player');
      if (b.do === 'scan') p.want = !!p.token;
      else if (b.do === 'unlink') { p.token = null; p.want = false; p.unlinkedAt = Date.now(); }
      else if (b.do === 'delete') delete db.players[b.uuid];
      else if (b.do === 'allow') {
        const k = String(b.key);
        if (p.allowed.includes(k)) p.allowed = p.allowed.filter(x => x !== k);
        else if (p.findings.some(f => findKey(f) === k)) p.allowed.push(k);
      } else throw new Fail(400, 'Unknown action');
    }
    save();
    return { ok: true };
  },
};

http.createServer(async (req, res) => {
  res.setHeader('x-content-type-options', 'nosniff');
  res.setHeader('cache-control', 'no-store');
  const panel = req.url.startsWith('/api/panel/');
  try {
    const url = new URL(req.url, 'http://x');
    if (req.method === 'GET' && url.pathname === '/') {
      res.setHeader('content-type', 'text/html; charset=utf-8');
      res.setHeader('content-security-policy', "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
      return res.end(PAGE);
    }
    const key = req.method + ' ' + url.pathname;
    if (!Object.hasOwn(routes, key)) throw new Fail(404, 'Not found');
    const out = await routes[key](req, url, res);
    res.setHeader('content-type', typeof out === 'string' ? 'text/plain; charset=utf-8' : 'application/json');
    res.end(typeof out === 'string' ? out : JSON.stringify(out));
  } catch (e) {
    if (!(e instanceof Fail)) console.error(e);
    const msg = e instanceof Fail ? e.message : 'Something went wrong';
    res.statusCode = e.status || 500;
    res.setHeader('content-type', panel ? 'application/json' : 'text/plain; charset=utf-8');
    res.end(panel ? JSON.stringify({ error: msg }) : kv({ error: msg }));
  }
}).listen(PORT, () => console.log('CheatCheck panel on port ' + PORT));

function tidy() {
  const now = Date.now();
  for (const [id, p] of Object.entries(db.players))
    if (Math.max(p.lastJoin || 0, p.lastScan, p.agreed || 0) < now - KEEP_DAYS * DAY) delete db.players[id];
  for (const [k, t] of tries) if (t.until < now) tries.delete(k);
  for (const [s, until] of sessions) if (until < now) sessions.delete(s);
  save();
}
tidy();
setInterval(tidy, 60 * MINUTE);
