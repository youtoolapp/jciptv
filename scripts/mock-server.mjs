// A pretend IPTV provider for testing. Login: demo / demo. Everything in it is invented.
// Run: node scripts/mock-server.mjs   Needs ffmpeg on the PATH the first time, to make the test clips.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const PORT = +(process.env.PORT || 8099);
const media = path.join(path.dirname(fileURLToPath(import.meta.url)), 'media');
fs.mkdirSync(media, { recursive: true });
const f = (n) => path.join(media, n);
const make = (name, args) => { if (fs.existsSync(f(name))) return; console.log('making', name); const r = spawnSync('ffmpeg', ['-v', 'error', '-y', ...args, f(name)], { stdio: 'inherit' }); if (r.status) process.exit(1); };

const clip = (src, s) => ['-f', 'lavfi', '-i', `${src}=size=1280x720:rate=25`, '-f', 'lavfi', '-i', 'sine=frequency=330:sample_rate=48000', '-t', String(s)];
const h264 = ['-c:v', 'libx264', '-preset', 'veryfast', '-g', '50', '-pix_fmt', 'yuv420p'];
make('live0.ts', [...clip('testsrc2', 30), ...h264, '-c:a', 'aac', '-f', 'mpegts']);
make('live1.ts', [...clip('smptehdbars', 30), ...h264, '-c:a', 'ac3', '-f', 'mpegts']);
make('movie.mp4', [...clip('testsrc2', 600), ...h264, '-c:a', 'aac', '-movflags', '+faststart']);
if (!fs.existsSync(f('subs.srt'))) fs.writeFileSync(f('subs.srt'), Array.from({ length: 120 }, (_, i) => { const t = (s) => `00:${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')},000`; return `${i + 1}\n${t(i * 5)} --> ${t(i * 5 + 4)}\nTest subtitle ${i + 1}\n`; }).join('\n'));
make('movie.mkv', [...clip('testsrc2', 600), '-f', 'lavfi', '-i', 'sine=frequency=660:sample_rate=48000', '-i', f('subs.srt'), '-map', '0:v', '-map', '1:a', '-map', '2:a', '-map', '3:s', ...h264, '-c:a:0', 'ac3', '-c:a:1', 'aac', '-c:s', 'srt',
  '-metadata:s:a:0', 'language=eng', '-metadata:s:a:1', 'language=fra', '-metadata:s:s:0', 'language=eng', '-shortest']);
// A film with 30 subtitles, where the one that starts switched on is a long way down the list.
const langs = 'ara,bul,ces,dan,deu,ell,spa,est,fin,fra,heb,hin,hrv,hun,ind,ita,jpn,kor,lit,lav,eng,nld,nor,pol,por,ron,rus,slk,swe,tur'.split(',');
make('many.mkv', ['-i', f('movie.mkv'), ...langs.flatMap(() => ['-i', f('subs.srt')]), '-map', '0:v', '-map', '0:a', ...langs.flatMap((_, i) => ['-map', `${i + 1}:s`]), '-c', 'copy', '-c:s', 'srt',
  ...langs.flatMap((l, i) => [`-metadata:s:s:${i}`, `language=${l}`, `-disposition:s:${i}`, l === 'eng' ? 'default' : '0'])]);
const hues = ['0x7a3b2e', '0x2e5a7a', '0x3d6b45', '0x8a6a22', '0x5b3a6e', '0x1f6f6b', '0x8c3f52', '0x4b5320'];
hues.forEach((c, i) => {
  make(`poster${i}.jpg`, ['-f', 'lavfi', '-i', `gradients=s=300x450:c0=${c}:c1=0x101010:x0=0:y0=0:x1=300:y1=450:d=1`, '-frames:v', '1']);
  make(`logo${i}.png`, ['-f', 'lavfi', '-i', `color=${c}:s=160x90`, '-frames:v', '1']);
});

const regions = ['UK', 'US', 'FR', 'DE', 'ES', 'IT', 'PT', 'NL', 'TR', 'PL', 'SE', 'IN', 'AR', 'BR', 'RO', 'GR', 'CA', 'IE'];
const themes = ['ENTERTAINMENT', 'SPORTS', 'MOVIES', 'NEWS', 'KIDS', 'DOCUMENTARY', 'MUSIC'];
const words = { ENTERTAINMENT: 'Lantern', SPORTS: 'Touchline', MOVIES: 'Reelhouse', NEWS: 'Dispatch', KIDS: 'Puddle', DOCUMENTARY: 'Fieldnote', MUSIC: 'Overtone' };
const a = ['Copper', 'Silent', 'Northern', 'Paper', 'Glass', 'Hollow', 'Winter', 'Crimson', 'Distant', 'Velvet', 'Broken', 'Golden', 'Midnight', 'Salt', 'Second'];
const b = ['Harbour', 'Orchard', 'Signal', 'Meridian', 'Lighthouse', 'Garden', 'Verdict', 'Crossing', 'Letters', 'Tide', 'Cartographer', 'Station', 'Sparrow', 'Engine', 'Witness'];
const shows = ['Morning Table', 'The Long Desk', 'Harbour Lights', 'Quiz Yard', 'Second Helping', 'Night Ferry', 'Open Ground', 'The Allotment', 'Late Edition', 'Field and Fell'];
const host = (req) => `http://${req.headers.host}`;

let version = 1, broken = 0;   // broken: 0 none, 1 the first version of every channel gives an error, 2 it connects but sends nothing, 3 every version fails, 4 only well-known players may have video
function live() {
  const cats = [], items = []; let id = 1000;
  for (const r of regions) for (const t of themes) {
    const cid = String(cats.length + 1); cats.push({ category_id: cid, category_name: `${r} | ${t}`, parent_id: 0 });
    items.push({ stream_id: id++, name: `##### ${r} ${t} #####`, category_id: cid });
    for (let n = 1; n <= 32; n++) for (const q of ['FHD', 'HD', 'SD']) items.push({ stream_id: id++, name: `${r}| ${words[t]} ${n} ${q === 'HD' ? 'ᴴᴰ' : q}`, category_id: cid, epg_channel_id: `${words[t]}${n}.${r.toLowerCase()}`, n: n + q.length });
  }
  cats.push({ category_id: '900', category_name: 'ADULT XXX' }); for (let n = 1; n < 40; n++) items.push({ stream_id: id++, name: `Late Channel ${n}`, category_id: '900' });
  if (version > 1) { cats.push({ category_id: '950', category_name: 'UK | WINTER EVENTS' }); for (let n = 1; n < 9; n++) items.push({ stream_id: id++, name: `UK| Ski Cam ${n} HD`, category_id: '950' }); }
  return { cats, items };
}
const title = (i) => `${a[i % 15]} ${b[Math.floor(i / 15) % 15]}${i >= 225 ? ' ' + (Math.floor(i / 225) + 1) : ''}`;
const groups = (n) => regions.slice(0, n).flatMap((r) => ['DRAMA', 'COMEDY', 'ACTION', 'FAMILY'].map((g) => `${r} | ${g}`)).map((g, i) => ({ category_id: String(i + 1), category_name: g }));

const pad = (n) => String(n).padStart(2, '0');
const stamp = (t) => { const d = new Date(t); return `${d.getUTCFullYear()}${pad(d.getUTCMonth() + 1)}${pad(d.getUTCDate())}${pad(d.getUTCHours())}${pad(d.getUTCMinutes())}00 +0000`; };
// One invented match, worded differently on each channel, as real guides do. It is on in the slot that covers three hours from now.
const game = (r, t, n, at, len) => { const d = Date.now() + 3 * 3600e3 - at; return r === 'UK' && t === 'SPORTS' && n < 4 && d >= 0 && d < len ? ['', 'Live: Northgate v Harbour Town', 'Live Football', 'Northgate v Harbour Town Highlights'][n] : ''; };
async function xmltv(res) {
  const start = Math.floor(Date.now() / 1800e3) * 1800e3 - 6 * 3600e3;
  res.write('<?xml version="1.0"?><tv>');
  for (const r of regions) for (const t of themes) for (let n = 1; n <= 32; n++) {
    let s = '', at = start, k = n;
    while (at < start + 36 * 3600e3) { const len = [30, 60, 45, 90][k % 4] * 60e3; s += `<programme start="${stamp(at)}" stop="${stamp(at + len)}" channel="${words[t]}${n}.${r.toLowerCase()}"><title lang="en">${game(r, t, n, at, len) || shows[k % 10]}</title><desc>${n === 2 && game(r, t, n, at, len) ? 'Northgate vs Harbour Town from the Quayside. Kick-off 3pm. ' : ''}Episode ${k} of ${shows[k % 10]} &amp; friends. A made-up programme for testing.</desc></programme>\n`; at += len; k++; }
    if (!res.write(s)) await new Promise((d) => res.once('drain', d));
  }
  res.end('</tv>');
}

function file(req, res, name, type) {
  const size = fs.statSync(f(name)).size, m = /bytes=(\d+)-(\d*)/.exec(req.headers.range || '');
  const from = m ? +m[1] : 0, to = m && m[2] ? +m[2] : size - 1;
  res.writeHead(m ? 206 : 200, { 'content-type': type, 'accept-ranges': 'bytes', 'content-length': to - from + 1, ...(m ? { 'content-range': `bytes ${from}-${to}/${size}` } : {}) });
  fs.createReadStream(f(name), { start: from, end: to }).pipe(res);
}

let refusals = 0, cut = 0, busy = 0, many = false; const watching = new Set();
http.createServer(async (req, res) => {
  const u = new URL(req.url, 'http://x'), q = u.searchParams, p = u.pathname.split('/').filter(Boolean);
  const json = (o) => { res.writeHead(200, { 'content-type': 'application/json' }); res.end(JSON.stringify(o)); };
  if (p[0] === '_version') { version = +p[1]; return json({ version }); }
  // How many screens the account says are in use.
  // Films in mkv come with 30 subtitles instead of one.
  if (p[0] === '_subs') { many = p[1] === 'many'; return json({ many }); }
  if (p[0] === '_busy') { busy = +p[1]; return json({ busy }); }
  if (p[0] === '_refusals') { const n = refusals; refusals = 0; return json(n); }
  // Cuts off everyone who is watching, then refuses the next n requests for video.
  if (p[0] === '_cut') { cut = +p[1]; for (const s of watching) s.destroy(); return json({ cut }); }
  if (p[0] === '_broken') { broken = +p[1]; return json({ broken }); }
  if (p[0] === 'img') return file(req, res, p[1], 'image/jpeg');
  // Older style of address, without "live" in it.
  if (p.length === 3 && p[0] === 'demo' && /^\d+$/.test(p[2])) { console.log('plain address'); p.unshift('live'); }
  const ok = (p[1] || q.get('username')) === 'demo' && (p[2] || q.get('password')) === 'demo';
  if (p[0] === 'player_api.php') {
    if (!ok) return json({ user_info: { auth: 0 } });
    switch (q.get('action')) {
      case null: return json({ user_info: { username: 'demo', password: 'demo', auth: 1, status: 'Active', exp_date: String(Math.floor(Date.now() / 1000) + 200 * 86400), max_connections: '2', active_cons: broken === 6 ? '2' : String(busy) }, server_info: { url: 'demo', timezone: 'UTC' } });
      case 'get_live_categories': return json(live().cats);
      case 'get_live_streams': return json(live().items.map((i) => ({ ...i, stream_icon: i.n ? `${host(req)}/img/logo${i.n % 8}.png` : '', tv_archive: i.n % 3 === 0 ? 1 : 0, tv_archive_duration: '3', added: '1700000000' })));
      case 'get_vod_categories': return json(groups(12));
      case 'get_vod_streams': return json(Array.from({ length: 30000 }, (_, i) => ({ stream_id: 50000 + i, name: `${title(i)} (${1980 + (i % 46)})`, category_id: String((i % 48) + 1), rating: ((i * 7) % 100 / 10).toFixed(1), added: String(1.7e9 + i * 60), container_extension: i % 2 ? 'mkv' : 'mp4', stream_icon: `${host(req)}/img/poster${i % 8}.jpg` })));
      case 'get_series_categories': return json(groups(8));
      case 'get_series': return json(Array.from({ length: 6000 }, (_, i) => ({ series_id: 90000 + i, name: `The ${title(i)}`, category_id: String((i % 32) + 1), rating: ((i * 3) % 100 / 10).toFixed(1), last_modified: String(1.7e9 + i * 60), cover: `${host(req)}/img/poster${(i + 3) % 8}.jpg`, releaseDate: `${2000 + (i % 25)}-03-01` })));
      case 'get_vod_info': return json({ info: { plot: 'A harbour town wakes to find every clock an hour slow. One engineer sets out to learn why, and who benefits.', genre: 'Drama, Mystery', director: 'A. Placeholder', cast: 'Sam Example, Jo Sample', duration_secs: 600, releasedate: '2021-04-02' }, movie_data: {} });
      case 'get_series_info': return json({ info: { plot: 'Four strangers inherit the same lighthouse.', genre: 'Drama' }, episodes: Object.fromEntries([1, 2, 3].map((s) => [s, Array.from({ length: 8 }, (_, e) => ({ id: String(+q.get('series_id') * 100 + s * 10 + e), episode_num: e + 1, season: s, title: `Show - S0${s}E0${e + 1} - Part ${e + 1}`, container_extension: 'mp4', info: { duration_secs: 600, plot: 'The light goes out, then comes back on by itself.', movie_image: `${host(req)}/img/poster${(s + e) % 8}.jpg` } }))])) });
      case 'get_short_epg': return json({ epg_listings: [] });
      default: return json([]);
    }
  }
  if (p[0] === 'xmltv.php') { if (!ok) return res.writeHead(403).end(); res.writeHead(200, { 'content-type': 'text/xml' }); return xmltv(res); }
  if (p[0] === 'playlist.m3u') {
    const rows = live().items.slice(0, 800).map((i) => `#EXTINF:-1 tvg-id="${i.epg_channel_id || ''}" tvg-logo="${host(req)}/img/logo1.png" group-title="${live.c?.[i.category_id] || 'UK | MIX'}",${i.name}\n${host(req)}/live/demo/demo/${i.stream_id}.ts`);
    for (let i = 0; i < 50; i++) rows.push(`#EXTINF:-1 tvg-logo="${host(req)}/img/poster1.jpg" group-title="UK | FILMS",${title(i)} (2020)\n${host(req)}/movie/demo/demo/${i}.mp4`);
    for (let i = 0; i < 24; i++) rows.push(`#EXTINF:-1 group-title="UK | BOX SETS",Night Ferry S0${1 + Math.floor(i / 8)} E0${1 + i % 8}\n${host(req)}/series/demo/demo/${i}.mp4`);
    res.writeHead(200); return res.end(`#EXTM3U url-tvg="${host(req)}/xmltv.php?username=demo&password=demo"\n` + rows.join('\n'));
  }
  if (!ok) return res.writeHead(403).end();
  // 5: refuses all video though the login is fine. 6: the same, because every screen is in use.
  if (cut > 0 && ['live', 'timeshift', 'movie', 'series'].includes(p[0])) { cut--; refusals++; console.log('refused after cut'); res.writeHead(401, { 'content-type': 'text/html' }); return res.end(); }
  watching.add(req.socket); req.socket.on('close', () => watching.delete(req.socket));
  if (broken >= 5) { refusals++; res.writeHead(401, { 'content-type': 'text/html' }); return res.end(); }
  if (broken === 4 && !/^VLC\/|ExoPlayer|AndroidXMedia3/.test(req.headers['user-agent'] || '')) { console.log('turned away', req.headers['user-agent']); res.writeHead(401, { 'content-type': 'text/html' }); return res.end('<html><title>No</title><body>Player not allowed for demo at 10.1.2.3 http://secret.example/x</body></html>'); }
  if (p[0] === 'live' || p[0] === 'timeshift') {
    const id = parseInt(p.at(-1)); console.log('stream', u.pathname);
    const best = (live().items.find((i) => i.stream_id === id)?.name || '').endsWith('FHD');
    if (broken === 3 || (broken === 1 && best)) return res.writeHead(404).end();
    if (broken === 2 && best) { res.writeHead(200, { 'content-type': 'video/mp2t' }); return res.flushHeaders(); }
    res.writeHead(200, { 'content-type': 'video/mp2t' });
    const c = spawn('ffmpeg', ['-v', 'error', '-re', '-stream_loop', '-1', '-i', f(`live${id % 2}.ts`), '-c', 'copy', '-f', 'mpegts', 'pipe:1'], { stdio: ['ignore', 'pipe', 'ignore'] });
    c.stdout.pipe(res); res.on('close', () => c.kill()); return;
  }
  if (p[0] === 'movie' || p[0] === 'series') { console.log('file', u.pathname, req.headers.range || ''); return p.at(-1).endsWith('.mkv') ? file(req, res, many ? 'many.mkv' : 'movie.mkv', 'video/x-matroska') : file(req, res, 'movie.mp4', 'video/mp4'); }
  res.writeHead(404).end();
}).listen(PORT, () => console.log(`Pretend provider ready on port ${PORT}`));
