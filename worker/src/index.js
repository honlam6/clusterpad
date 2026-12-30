/**
 * ClusterPad Worker (v6.0):
 *  GET  /ping?id=<uuid>&v=<version>&c=<code>[&s=<style>][&fw=<fwHex>][&cast=<0|1>]
 *       anonymous install ping (D1 upsert into installs + daily_pings)
 *  GET  /stats            password-protected dashboard (HTML) or JSON when Accept: application/json
 *  POST /stats/login      verify STATS_PASSWORD secret & set HttpOnly session cookie
 *  POST /stats/logout     clear session cookie
 *  GET  /health           lightweight liveness + D1 probe
 *  GET  /update/latest    latest GitHub release JSON with asset URLs rewritten to this Worker
 *  GET  /update/download/<asset> stream release asset through this Worker
 */

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const STYLE_RE = /^[a-z0-9_-]{1,32}$/;
const FW_RE = /^[0-9a-zA-Z._-]{1,16}$/;
const LATEST_CACHE_KEY = 'https://clusterpad-cache.internal/update/latest';
const COOKIE_NAME = 'cp_stats_auth';

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const path = url.pathname;
    if (path === '/ping') return handlePing(url, env);
    if (path === '/health') return handleHealth(env);
    if (path === '/stats/login' && req.method === 'POST') return handleLogin(req, env, url);
    if (path === '/stats/logout' && req.method === 'POST') return handleLogout(url);
    if (path === '/stats') return handleStats(req, env, url);
    if (path === '/update/latest') return handleLatest(env, url);
    if (path.startsWith('/update/download/')) return handleDownload(env, url, path);
    if (path === '/') return Response.redirect(new URL('/stats', url).toString(), 302);
    return json({ error: 'not found' }, 404);
  }
};

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' }
  });
}

function utcDay(ms) {
  return new Date(ms).toISOString().slice(0, 10);
}

async function sha256Hex(str) {
  const buf = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(str));
  return Array.from(new Uint8Array(buf)).map(b => b.toString(16).padStart(2, '0')).join('');
}

function safeEq(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

function getCookie(req, name) {
  const raw = req.headers.get('cookie') || '';
  for (const part of raw.split(';')) {
    const idx = part.indexOf('=');
    if (idx > 0 && part.slice(0, idx).trim() === name) {
      return decodeURIComponent(part.slice(idx + 1).trim());
    }
  }
  return '';
}

async function expectedToken(env) {
  if (!env.STATS_PASSWORD) return '';
  return await sha256Hex('clusterpad-stats-v6:' + env.STATS_PASSWORD);
}

async function isAuthorized(req, env, url) {
  if (!env.STATS_PASSWORD) return true; // open only if secret not configured
  const tok = await expectedToken(env);
  const c = getCookie(req, COOKIE_NAME);
  if (c && safeEq(c, tok)) return true;
  const auth = req.headers.get('authorization') || '';
  if (auth.startsWith('Bearer ') && safeEq(auth.slice(7).trim(), env.STATS_PASSWORD)) return true;
  const qPwd = url.searchParams.get('pwd') || '';
  if (qPwd && safeEq(qPwd, env.STATS_PASSWORD)) return true;
  return false;
}

function renderLoginPage(errMsg) {
  const errHtml = errMsg ? `<div class="err">${escapeHtml(errMsg)}</div>` : '';
  const html = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>ClusterPad 统计后台登录</title>
<style>
*{box-sizing:border-box}
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
  background:radial-gradient(circle at 50% 20%,#112240,#050a14 70%);color:#e6f0ff;
  font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;padding:20px}
.box{width:100%;max-width:360px;background:rgba(14,25,44,.88);border:1px solid #243b5a;
  border-radius:18px;padding:28px 24px;box-shadow:0 18px 50px rgba(0,0,0,.5)}
h1{font-size:20px;margin:0 0 6px;color:#fff}
.sub{font-size:13px;color:#8ca4c2;margin:0 0 20px}
input{width:100%;padding:12px 14px;border-radius:12px;border:1px solid #2e4a6f;
  background:#081222;color:#fff;font-size:15px;outline:none;margin-bottom:14px}
input:focus{border-color:#38bdf8}
button{width:100%;padding:12px;border:none;border-radius:12px;background:linear-gradient(135deg,#2575fc,#38bdf8);
  color:#fff;font-size:15px;font-weight:700;cursor:pointer}
.err{background:#3a1620;border:1px solid #8a3044;color:#ffb4be;border-radius:10px;
  padding:9px 12px;font-size:13px;margin-bottom:14px}
</style></head><body>
<div class="box">
  <h1>ClusterPad 使用统计</h1>
  <p class="sub">仅限管理员访问，请输入统计后台密码</p>
  ${errHtml}
  <form method="POST" action="/stats/login">
    <input type="password" name="password" placeholder="输入访问密码" autocomplete="current-password" required autofocus>
    <button type="submit">进入统计看板</button>
  </form>
</div></body></html>`;
  return new Response(html, {
    status: errMsg ? 401 : 200,
    headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' }
  });
}

async function handleLogin(req, env, url) {
  if (!env.STATS_PASSWORD) return Response.redirect(new URL('/stats', url).toString(), 302);
  let pwd = '';
  const ct = req.headers.get('content-type') || '';
  if (ct.includes('application/x-www-form-urlencoded')) {
    const fd = await req.formData();
    pwd = String(fd.get('password') || '');
  } else {
    try { const j = await req.json(); pwd = String(j.password || ''); } catch (_) {}
  }
  if (!safeEq(pwd, env.STATS_PASSWORD)) {
    return renderLoginPage('密码错误，请重试');
  }
  const tok = await expectedToken(env);
  return new Response(null, {
    status: 302,
    headers: {
      'location': '/stats',
      'set-cookie': `${COOKIE_NAME}=${tok}; Path=/; Max-Age=604800; HttpOnly; Secure; SameSite=Lax`,
      'cache-control': 'no-store'
    }
  });
}

function handleLogout(url) {
  return new Response(null, {
    status: 302,
    headers: {
      'location': '/stats',
      'set-cookie': `${COOKIE_NAME}=; Path=/; Max-Age=0; HttpOnly; Secure; SameSite=Lax`,
      'cache-control': 'no-store'
    }
  });
}

async function handleHealth(env) {
  try {
    await env.DB.prepare('SELECT 1 AS ok').first();
    return json({ ok: true, db: 'ok' });
  } catch (e) {
    return json({ ok: false, db: 'error', error: e && e.message ? e.message : String(e) }, 503);
  }
}

async function handlePing(url, env) {
  const id = (url.searchParams.get('id') || '').trim();
  if (!UUID_RE.test(id)) return new Response('bad id', { status: 400 });
  const version = (url.searchParams.get('v') || '').slice(0, 16);
  const code = Math.max(0, Math.min(999999, parseInt(url.searchParams.get('c') || '0', 10) || 0));
  const styleRaw = (url.searchParams.get('s') || '').trim().toLowerCase();
  const style = STYLE_RE.test(styleRaw) ? styleRaw : '';
  const fwRaw = (url.searchParams.get('fw') || '').trim();
  const fw = FW_RE.test(fwRaw) ? fwRaw : '';
  const now = Date.now();
  const day = utcDay(now);
  try {
    await env.DB.prepare(
      `INSERT INTO installs(id, version, version_code, first_seen, last_seen, pings, style, fw)
       VALUES(?, ?, ?, ?, ?, 1, ?, ?)
       ON CONFLICT(id) DO UPDATE SET
         version = excluded.version,
         version_code = excluded.version_code,
         last_seen = excluded.last_seen,
         pings = installs.pings + 1,
         style = CASE WHEN excluded.style <> '' THEN excluded.style ELSE installs.style END,
         fw = CASE WHEN excluded.fw <> '' THEN excluded.fw ELSE installs.fw END`
    ).bind(id, version, code, now, now, style, fw).run();
    await env.DB.prepare(
      `INSERT INTO daily_pings(day, install_id, version, style, fw)
       VALUES(?, ?, ?, ?, ?)
       ON CONFLICT(day, install_id) DO UPDATE SET
         version = excluded.version,
         style = CASE WHEN excluded.style <> '' THEN excluded.style ELSE daily_pings.style END,
         fw = CASE WHEN excluded.fw <> '' THEN excluded.fw ELSE daily_pings.fw END`
    ).bind(day, id, version, style, fw).run();
    return new Response('ok', { status: 200, headers: { 'cache-control': 'no-store' } });
  } catch (e) {
    return new Response('db error: ' + (e && e.message ? e.message : e), { status: 500 });
  }
}

async function handleStats(req, env, url) {
  const accept = req.headers.get('accept') || '';
  const wantsHtml = accept.includes('text/html') || !accept.includes('application/json');
  if (!(await isAuthorized(req, env, url))) {
    if (wantsHtml) return renderLoginPage('');
    return json({ error: 'unauthorized' }, 401);
  }
  const now = Date.now();
  const day = 86400000;
  try {
    const row = await env.DB.prepare(
      `SELECT COUNT(*) AS total,
              SUM(CASE WHEN last_seen > ? THEN 1 ELSE 0 END) AS dau24h,
              SUM(CASE WHEN last_seen > ? THEN 1 ELSE 0 END) AS wau,
              SUM(CASE WHEN last_seen > ? THEN 1 ELSE 0 END) AS mau,
              SUM(CASE WHEN first_seen > ? THEN 1 ELSE 0 END) AS new24h
       FROM installs`
    ).bind(now - day, now - 7 * day, now - 30 * day, now - day).first();
    const versions = await env.DB.prepare(
      `SELECT COALESCE(NULLIF(version, ''), '(unknown)') AS version, COUNT(*) AS n
       FROM installs GROUP BY version ORDER BY n DESC LIMIT 20`
    ).all();
    const stylesRes = await env.DB.prepare(
      `SELECT COALESCE(NULLIF(style, ''), '(未上报)') AS style, COUNT(*) AS n
       FROM installs GROUP BY style ORDER BY n DESC LIMIT 20`
    ).all();
    const fwRes = await env.DB.prepare(
      `SELECT COALESCE(NULLIF(fw, ''), '(未上报)') AS fw, COUNT(*) AS n
       FROM installs GROUP BY fw ORDER BY n DESC LIMIT 20`
    ).all();
    const dailyRes = await env.DB.prepare(
      `SELECT day, COUNT(*) AS n FROM daily_pings GROUP BY day ORDER BY day DESC LIMIT 14`
    ).all();
    const data = {
      total: row.total || 0,
      dau24h: row.dau24h || 0,
      wau: row.wau || 0,
      mau: row.mau || 0,
      new24h: row.new24h || 0,
      versions: (versions.results || []).map(r => ({ version: r.version, count: r.n })),
      styles: (stylesRes.results || []).map(r => ({ style: r.style, count: r.n })),
      firmwares: (fwRes.results || []).map(r => ({ fw: r.fw, count: r.n })),
      daily: (dailyRes.results || []).reverse().map(r => ({ day: r.day, count: r.n })),
      generatedAt: new Date(now).toISOString()
    };
    if (accept.includes('application/json') && !accept.includes('text/html')) {
      return json(data);
    }
    const maxDaily = Math.max(1, ...data.daily.map(d => d.count));
    const maxStyle = Math.max(1, ...data.styles.map(s => s.count));
    const maxVer = Math.max(1, ...data.versions.map(v => v.count));
    const maxFw = Math.max(1, ...data.firmwares.map(f => f.count));

    const barRow = (label, count, maxVal, color) => {
      const pct = Math.max(4, Math.round((count / maxVal) * 100));
      return `<tr><td class="k">${escapeHtml(label)}</td><td class="barcell"><div class="track"><div class="fill" style="width:${pct}%;background:${color}"></div></div></td><td class="v">${count}</td></tr>`;
    };
    const dBars = data.daily.length
      ? `<div class="bars">${data.daily.map(d => {
          const h = Math.max(8, Math.round((d.count / maxDaily) * 110));
          return `<div class="bcol"><div class="bnum">${d.count}</div><div class="bbar" style="height:${h}px"></div><div class="blbl">${escapeHtml(d.day.slice(5))}</div></div>`;
        }).join('')}</div>`
      : '<div class="empty">暂无每日活跃数据</div>';

    const sRows = data.styles.map(s => barRow(s.style, s.count, maxStyle, 'linear-gradient(90deg,#38bdf8,#818cf8)')).join('');
    const vRows = data.versions.map(v => barRow(v.version, v.count, maxVer, 'linear-gradient(90deg,#34d399,#38bdf8)')).join('');
    const fRows = data.firmwares.map(f => barRow(f.fw, f.count, maxFw, 'linear-gradient(90deg,#f59e0b,#fb7185)')).join('');

    const html = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>ClusterPad 使用统计看板</title>
<style>
*{box-sizing:border-box}
body{font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;background:#050a14;color:#e6f0ff;margin:0;padding:20px 16px 48px}
.wrap{max-width:860px;margin:0 auto}
.hdr{display:flex;justify-content:space-between;align-items:center;gap:12px;margin-bottom:18px;flex-wrap:wrap}
h1{font-size:22px;margin:0;color:#fff}.sub{font-size:12px;color:#7f97b5;margin-top:4px}
.btn{background:#15253d;border:1px solid #2b4568;color:#cfe3ff;border-radius:10px;padding:8px 14px;font-size:13px;cursor:pointer;text-decoration:none}
.btn:hover{border-color:#38bdf8;color:#fff}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(145px,1fr));gap:12px;margin-bottom:18px}
.card{background:#0b1424;border:1px solid #1c2f4a;border-radius:14px;padding:16px}
.card .n{font-size:30px;font-weight:800;color:#38bdf8;font-variant-numeric:tabular-nums}
.card.g .n{color:#34d399}.card.p .n{color:#a78bfa}
.card .l{font-size:12px;color:#8ca4c2;margin-top:4px}
.sec{background:#0b1424;border:1px solid #1c2f4a;border-radius:14px;padding:16px;margin-bottom:14px}
.sec h2{font-size:14px;margin:0 0 12px;color:#93c5fd;letter-spacing:.3px}
.cols{display:grid;grid-template-columns:repeat(auto-fit,minmax(320px,1fr));gap:14px}
table{width:100%;border-collapse:collapse}
td{padding:7px 4px;font-size:13px;border-bottom:1px solid #142238}
tr:last-child td{border-bottom:none}
td.k{width:38%;color:#dce9f8;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
td.barcell{width:48%;padding:0 10px}
td.v{width:14%;text-align:right;font-weight:700;color:#fff;font-variant-numeric:tabular-nums}
.track{height:8px;background:#142238;border-radius:99px;overflow:hidden}
.fill{height:100%;border-radius:99px}
.bars{display:flex;align-items:flex-end;gap:10px;height:150px;padding-top:16px;overflow-x:auto}
.bcol{flex:1;min-width:34px;display:flex;flex-direction:column;align-items:center;gap:6px}
.bbar{width:100%;max-width:36px;background:linear-gradient(180deg,#38bdf8,#2563eb);border-radius:8px 8px 3px 3px}
.bnum{font-size:12px;font-weight:700;color:#cfe3ff}.blbl{font-size:11px;color:#7f97b5}
.empty{color:#6f88a8;font-size:13px;padding:14px 0;text-align:center}
.muted{color:#6f88a8;font-size:12px;margin-top:12px;text-align:center}
</style></head><body><div class="wrap">
<div class="hdr">
  <div><h1>ClusterPad 使用统计看板</h1><div class="sub">仅统计匿名随机 UUID · 零个人隐私</div></div>
  <div style="display:flex;gap:8px">
    <a class="btn" href="/stats">刷新</a>
    ${env.STATS_PASSWORD ? '<form method="POST" action="/stats/logout" style="margin:0"><button class="btn" type="submit">退出登录</button></form>' : ''}
  </div>
</div>
<div class="grid">
  <div class="card"><div class="n">${data.total}</div><div class="l">累计安装</div></div>
  <div class="card g"><div class="n">${data.dau24h}</div><div class="l">24 小时活跃</div></div>
  <div class="card"><div class="n">${data.wau}</div><div class="l">7 天活跃</div></div>
  <div class="card p"><div class="n">${data.mau}</div><div class="l">30 天活跃</div></div>
  <div class="card g"><div class="n">${data.new24h}</div><div class="l">24 小时新增</div></div>
</div>
<div class="sec"><h2>近 14 天每日活跃趋势 (UTC)</h2>${dBars}</div>
<div class="cols">
  <div class="sec"><h2>最受欢迎仪表风格分布</h2><table>${sRows || '<tr><td class="empty">暂无数据</td></tr>'}</table></div>
  <div class="sec"><h2>App 版本分布</h2><table>${vRows || '<tr><td class="empty">暂无数据</td></tr>'}</table></div>
</div>
<div class="sec"><h2>仪表固件版本分布</h2><table>${fRows || '<tr><td class="empty">暂无数据</td></tr>'}</table></div>
<div class="muted">更新于 ${data.generatedAt}</div>
</div></body></html>`;
    return new Response(html, { headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' } });
  } catch (e) {
    return json({ error: 'db error: ' + (e && e.message ? e.message : e) }, 500);
  }
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

async function githubHeaders(env, accept) {
  const h = {
    'User-Agent': 'ClusterPad-Worker',
    'Accept': accept || 'application/vnd.github+json',
    'X-GitHub-Api-Version': '2022-11-28'
  };
  if (env.GITHUB_TOKEN) h['Authorization'] = 'Bearer ' + env.GITHUB_TOKEN;
  return h;
}

async function fetchLatestRelease(env) {
  const repo = env.GITHUB_REPO || 'honlam6/clusterpad';
  const resp = await fetch(`https://api.github.com/repos/${repo}/releases/latest`, {
    headers: await githubHeaders(env)
  });
  if (!resp.ok) {
    const body = await resp.text();
    throw new Error(`GitHub API ${resp.status}: ${body.slice(0, 200)}`);
  }
  return await resp.json();
}

async function handleLatest(env, url) {
  const cache = caches.default;
  const cacheKey = new Request(LATEST_CACHE_KEY, { method: 'GET' });
  try {
    const cached = await cache.match(cacheKey);
    if (cached) return cached;
    const rel = await fetchLatestRelease(env);
    const origin = url.origin;
    const assets = Array.isArray(rel.assets) ? rel.assets : [];
    const rewritten = {
      tag_name: rel.tag_name,
      name: rel.name,
      body: rel.body,
      html_url: rel.html_url,
      published_at: rel.published_at,
      assets: assets.map(a => ({
        name: a.name,
        size: a.size,
        browser_download_url: `${origin}/update/download/${encodeURIComponent(a.name)}`
      }))
    };
    const resp = new Response(JSON.stringify(rewritten), {
      headers: {
        'content-type': 'application/json; charset=utf-8',
        'cache-control': 'public, max-age=300'
      }
    });
    await cache.put(cacheKey, resp.clone());
    return resp;
  } catch (e) {
    return json({ error: 'release fetch failed: ' + (e && e.message ? e.message : e) }, 502);
  }
}

async function handleDownload(env, url, path) {
  const name = decodeURIComponent(path.slice('/update/download/'.length));
  if (!name || name.includes('/') || name.includes('..')) return new Response('bad name', { status: 400 });
  try {
    const rel = await fetchLatestRelease(env);
    const assets = Array.isArray(rel.assets) ? rel.assets : [];
    const asset = assets.find(a => a.name === name);
    if (!asset) return new Response('asset not found', { status: 404 });
    const repo = env.GITHUB_REPO || 'honlam6/clusterpad';
    const resp = await fetch(`https://api.github.com/repos/${repo}/releases/assets/${asset.id}`, {
      headers: await githubHeaders(env, 'application/octet-stream'),
      redirect: 'follow'
    });
    if (!resp.ok) return new Response('asset fetch failed: ' + resp.status, { status: 502 });
    const headers = new Headers();
    headers.set('content-type', resp.headers.get('content-type') || 'application/octet-stream');
    const len = resp.headers.get('content-length');
    if (len) headers.set('content-length', len);
    headers.set('content-disposition', `attachment; filename="${name.replace(/"/g, '')}"`);
    headers.set('cache-control', 'public, max-age=300');
    return new Response(resp.body, { status: 200, headers });
  } catch (e) {
    return new Response('download error: ' + (e && e.message ? e.message : e), { status: 502 });
  }
}
