/**
 * ClusterPad Worker:
 *  GET /ping?id=<uuid>&v=<version>&c=<code>   anonymous install ping (D1 upsert)
 *  GET /stats                                 total / DAU / WAU / MAU / versions (JSON or simple HTML)
 *  GET /update/latest                         latest GitHub release JSON with asset URLs rewritten to this Worker
 *  GET /update/download/<asset>               stream release asset through this Worker (bypasses GitHub block)
 */

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const LATEST_CACHE_KEY = 'https://clusterpad-cache.internal/update/latest';

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const path = url.pathname;
    if (path === '/ping') return handlePing(url, env);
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

async function handlePing(url, env) {
  const id = (url.searchParams.get('id') || '').trim();
  if (!UUID_RE.test(id)) return new Response('bad id', { status: 400 });
  const version = (url.searchParams.get('v') || '').slice(0, 16);
  const code = Math.max(0, Math.min(999999, parseInt(url.searchParams.get('c') || '0', 10) || 0));
  const now = Date.now();
  try {
    await env.DB.prepare(
      `INSERT INTO installs(id, version, version_code, first_seen, last_seen, pings)
       VALUES(?, ?, ?, ?, ?, 1)
       ON CONFLICT(id) DO UPDATE SET
         version = excluded.version,
         version_code = excluded.version_code,
         last_seen = excluded.last_seen,
         pings = installs.pings + 1`
    ).bind(id, version, code, now, now).run();
    return new Response('ok', { status: 200, headers: { 'cache-control': 'no-store' } });
  } catch (e) {
    return new Response('db error: ' + (e && e.message ? e.message : e), { status: 500 });
  }
}

async function handleStats(req, env, url) {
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
      `SELECT version, COUNT(*) AS n FROM installs GROUP BY version ORDER BY n DESC LIMIT 20`
    ).all();
    const data = {
      total: row.total || 0,
      dau24h: row.dau24h || 0,
      wau: row.wau || 0,
      mau: row.mau || 0,
      new24h: row.new24h || 0,
      versions: (versions.results || []).map(r => ({ version: r.version || '(unknown)', count: r.n })),
      generatedAt: new Date(now).toISOString()
    };
    const accept = req.headers.get('accept') || '';
    if (accept.includes('text/html')) {
      const vRows = data.versions.map(v => `<tr><td>${escapeHtml(v.version)}</td><td>${v.count}</td></tr>`).join('');
      const html = `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>ClusterPad 使用统计</title>
<style>body{font-family:-apple-system,Segoe UI,Roboto,sans-serif;background:#0b1220;color:#e6f0ff;margin:0;padding:24px}
.wrap{max-width:720px;margin:0 auto}h1{font-size:20px;margin:0 0 16px}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:12px;margin-bottom:20px}
.card{background:#142235;border:1px solid #293f5b;border-radius:12px;padding:14px}
.card .n{font-size:28px;font-weight:700;color:#7fc1ff}.card .l{font-size:12px;color:#8ca4c2;margin-top:4px}
table{width:100%;border-collapse:collapse;background:#142235;border-radius:12px;overflow:hidden}
th,td{padding:10px 12px;text-align:left;border-bottom:1px solid #293f5b;font-size:14px}
th{color:#8ca4c2;font-weight:500}.muted{color:#8ca4c2;font-size:12px;margin-top:14px}</style></head>
<body><div class="wrap"><h1>ClusterPad 使用统计</h1>
<div class="grid">
<div class="card"><div class="n">${data.total}</div><div class="l">累计安装</div></div>
<div class="card"><div class="n">${data.dau24h}</div><div class="l">24 小时活跃</div></div>
<div class="card"><div class="n">${data.wau}</div><div class="l">7 天活跃</div></div>
<div class="card"><div class="n">${data.mau}</div><div class="l">30 天活跃</div></div>
<div class="card"><div class="n">${data.new24h}</div><div class="l">24 小时新增</div></div>
</div>
<table><tr><th>版本</th><th>数量</th></tr>${vRows}</table>
<div class="muted">更新于 ${data.generatedAt} · 数据仅含随机安装 ID 与版本号</div></div></body></html>`;
      return new Response(html, { headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' } });
    }
    return json(data);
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
  const repo = env.GITHUB_REPO || 'honlam6/e260s-clusterpad';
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
    const repo = env.GITHUB_REPO || 'honlam6/e260s-clusterpad';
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
