// Netatmo-mellomledd for Sjekk været og Brattskog-vær (Cloudflare Worker).
//
// Appene er statiske sider og kan ikke holde på Netatmo-nøklene. Denne lille
// tjenesten holder nøklene hemmelig, henter utetemperatur fra offentlige
// Netatmo-stasjoner rundt et punkt og gir appen bare tallene.
//
// GET /?lat=60.39&lon=5.32&radius=3  ->  { count, median, nearest: {temp, dist, time}, stations: [...] }
//
// Innstillinger i Cloudflare (Settings -> Variables):
//   NETATMO_CLIENT_ID       (hemmelig)
//   NETATMO_CLIENT_SECRET   (hemmelig)
//   NETATMO_REFRESH_TOKEN   (hemmelig, bare første gang; nye lagres i KV)
//   KV-binding TOKENS       (lagrer tilgangsnøkkel og ny refresh token, push-nøkler og abonnenter)
//
// Varsler på mobil (Web Push):
//   GET  /push/key    -> { key }   offentlig nøkkel appen trenger for å slå på varsler
//   POST /push/sub    { sub, lat, lon, name, app, url, snow, cold }   lagre/oppdatere et abonnement
//   POST /push/unsub  { endpoint }
//   POST /push/test   { endpoint }  send et testvarsel med en gang
//
// Snødybde i Norge (NVE seNorge, beregnet for punktet ut fra målinger og vær, 1 km rutenett):
//   GET /snow?lat=61.3&lon=12.26  ->  { source, depth (cm), date, series: [{d, cm}] }  eller { depth: null } utenfor Norge
//   Cron-trigger (f.eks. hver time) sjekker varselet for hvert abonnement og sender ved mye snø eller sterk kulde.

const ALLOWED_ORIGINS = ["https://seriksso-maker.github.io"];
const CACHE_SECONDS = 600; // samme punkt hentes høyst hvert 10. minutt

export default {
  async fetch(request, env, ctx) {
    const origin = request.headers.get("Origin") || "";
    const cors = {
      "Access-Control-Allow-Origin": ALLOWED_ORIGINS.includes(origin) ? origin : ALLOWED_ORIGINS[0],
      "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type",
      "Vary": "Origin",
    };
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    const url = new URL(request.url);
    if (url.pathname.startsWith("/push/")) {
      try { return await pushRoute(request, url, env, cors); }
      catch (e) { return json({ error: String(e.message || e) }, 500, cors); }
    }
    if (request.method !== "GET") return json({ error: "Bare GET" }, 405, cors);
    if (url.pathname === "/snow") {
      try { return await snowRoute(url, cors); }
      catch (e) { return json({ error: String(e.message || e) }, 502, cors); }
    }

    const lat = parseFloat(url.searchParams.get("lat"));
    const lon = parseFloat(url.searchParams.get("lon"));
    if (!isFinite(lat) || !isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
      return json({ error: "Mangler gyldig lat og lon" }, 400, cors);
    }
    // Rekkevidde i km (standard 3, maks 15). Stasjoner innenfor tas med; er det færre enn 3, brukes de 8 nærmeste.
    const radius = Math.min(15, Math.max(0.5, parseFloat(url.searchParams.get("radius")) || 3));

    // Rund av til ca. 1 km, så nærliggende forespørsler deler svar og vi holder oss under Netatmos grenser.
    const rlat = Math.round(lat * 100) / 100, rlon = Math.round(lon * 50) / 50;
    const cacheKey = new Request(`https://netatmo-cache.local/?lat=${rlat}&lon=${rlon}&r=${radius}`);
    const cache = caches.default;
    const hit = await cache.match(cacheKey);
    if (hit) return withHeaders(hit, cors);

    const lastKey = `last:${rlat},${rlon},${radius}`;
    try {
      let stations = [];
      // Hvis Netatmo avviser tilgangsnøkkelen før den skulle gått ut, lag en ny og prøv én gang til.
      for (let attempt = 0; attempt < 2; attempt++) {
        const token = await accessToken(env, attempt > 0);
        try {
          for (const d of [Math.max(0.05, radius / 100), 0.15]) { // litt større enn rekkevidden, så ca. 15 km hvis det er få stasjoner
            stations = await publicTemps(token, lat, lon, d);
            if (stations.length >= 3) break;
          }
          break;
        } catch (e) {
          if (attempt === 0 && /\b(401|403)\b|access token/i.test(String(e.message || e))) continue;
          throw e;
        }
      }
      const result = summarize(stations, lat, lon, radius);
      const res = json(result, 200, { "Cache-Control": `public, max-age=${CACHE_SECONDS}` });
      ctx.waitUntil(cache.put(cacheKey, res.clone()));
      // Husk siste gode svar i 6 timer, til bruk når Netatmo er nede.
      if (result.count) ctx.waitUntil(env.TOKENS.put(lastKey, JSON.stringify({ at: Date.now(), result }), { expirationTtl: 6 * 3600 }).catch(() => {}));
      return withHeaders(res, cors);
    } catch (e) {
      // Netatmo nede (f.eks. 503): gi siste kjente svar for området i stedet for en feil.
      const last = await env.TOKENS.get(lastKey, "json").catch(() => null);
      if (last && last.result) return json({ ...last.result, stale: true, staleAt: last.at, error_now: String(e.message || e) }, 200, cors);
      return json({ error: String(e.message || e) }, 502, cors);
    }
  },

  // Cron-trigger: sjekk varselet for alle abonnenter.
  async scheduled(event, env, ctx) {
    ctx.waitUntil(checkAll(env));
  },
};

/* ================= Varsler (Web Push) ================= */

const PUSH_SUBJECT = "https://seriksso-maker.github.io/vaerappen/";
const ALERT_GAP = 12 * 3600e3; // samme type varsel høyst hver 12. time per abonnent

async function pushRoute(request, url, env, cors) {
  const path = url.pathname;
  if (path === "/push/key") return json({ key: (await vapidKeys(env)).pub }, 200, cors);
  if (request.method !== "POST") return json({ error: "Bare POST" }, 405, cors);
  const body = await request.json().catch(() => ({}));
  const subs = (await env.TOKENS.get("subs", "json")) || {};

  if (path === "/push/sub") {
    const sub = body.sub;
    if (!sub || typeof sub.endpoint !== "string" || !/^https:\/\//.test(sub.endpoint) || !sub.keys || !sub.keys.p256dh || !sub.keys.auth) {
      return json({ error: "Ugyldig abonnement" }, 400, cors);
    }
    const lat = +body.lat, lon = +body.lon;
    if (!isFinite(lat) || !isFinite(lon)) return json({ error: "Mangler sted" }, 400, cors);
    if (Object.keys(subs).length >= 200 && !subs[sub.endpoint]) return json({ error: "For mange abonnenter" }, 429, cors);
    const old = subs[sub.endpoint] || {};
    subs[sub.endpoint] = {
      keys: { p256dh: String(sub.keys.p256dh), auth: String(sub.keys.auth) },
      lat: Math.round(lat * 100) / 100, lon: Math.round(lon * 100) / 100,
      name: String(body.name || "").slice(0, 60), app: String(body.app || "Sjekk været").slice(0, 40),
      url: /^https:\/\/seriksso-maker\.github\.io\//.test(body.url || "") ? body.url : PUSH_SUBJECT,
      snow: clampNum(body.snow, 1, 100, 5), cold: clampNum(body.cold, -50, 0, -20),
      last: old.last || {},
    };
    await env.TOKENS.put("subs", JSON.stringify(subs));
    return json({ ok: true }, 200, cors);
  }
  if (path === "/push/unsub") {
    if (subs[body.endpoint]) { delete subs[body.endpoint]; await env.TOKENS.put("subs", JSON.stringify(subs)); }
    return json({ ok: true }, 200, cors);
  }
  if (path === "/push/test") {
    const s = subs[body.endpoint];
    if (!s) return json({ error: "Fant ikke abonnementet" }, 404, cors);
    const r = await sendPush(env, body.endpoint, s, { title: s.app, body: `Testvarsel: varsler for ${s.name || "stedet ditt"} er slått på.`, url: s.url, tag: "test" });
    return json({ ok: r.ok, status: r.status }, r.ok ? 200 : 502, cors);
  }
  return json({ error: "Ukjent adresse" }, 404, cors);
}

function clampNum(v, lo, hi, def) { const n = parseFloat(v); return isFinite(n) ? Math.min(hi, Math.max(lo, n)) : def; }

async function checkAll(env) {
  const subs = (await env.TOKENS.get("subs", "json")) || {};
  const entries = Object.entries(subs);
  if (!entries.length) return;
  const fc = new Map(); // ett varsel per sted
  let changed = false;
  for (const [endpoint, s] of entries) {
    const k = s.lat + "," + s.lon;
    if (!fc.has(k)) fc.set(k, await forecast24(s.lat, s.lon).catch(() => null));
    const f = fc.get(k);
    if (!f) continue;
    const now = Date.now(), parts = [], last = s.last || {};
    if (f.snow >= s.snow && !(now - (last.snow || 0) < ALERT_GAP)) { parts.push(`${fmt(f.snow)} cm nysnø neste 24 timer`); last.snow = now; }
    if (f.tmin <= s.cold && !(now - (last.cold || 0) < ALERT_GAP)) { parts.push(`ned mot ${fmt(f.tmin)}° neste 24 timer`); last.cold = now; }
    if (!parts.length) continue;
    const title = (f.snow >= s.snow && parts[0].includes("snø") ? "Snøvarsel" : "Kuldevarsel") + (s.name ? " · " + s.name : "");
    const r = await sendPush(env, endpoint, s, { title, body: cap(parts.join(", ")) + ".", url: s.url, tag: "vaer" });
    if (r.status === 404 || r.status === 410) delete subs[endpoint];
    else s.last = last;
    changed = true;
  }
  if (changed) await env.TOKENS.put("subs", JSON.stringify(subs));
}
const fmt = v => (Math.round(v * 10) / 10).toLocaleString("nb-NO").replace("-", "−");
const cap = t => t.charAt(0).toUpperCase() + t.slice(1);

// Snitt av ECMWF, ICON og Yr-modellen (MET Nordic via Open-Meteo) for de neste 24 timene.
export async function forecast24(lat, lon) {
  const models = ["ecmwf_ifs025", "icon_seamless", "metno_seamless"];
  const r = await fetch(`https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}&hourly=temperature_2m,snowfall&forecast_hours=24&timezone=GMT&models=${models.join(",")}`);
  if (!r.ok) throw new Error("Open-Meteo " + r.status);
  return summarizeForecast(await r.json(), models);
}
export function summarizeForecast(j, models) {
  const snows = [], tmins = [];
  for (const m of models) {
    const S = (j.hourly && j.hourly["snowfall_" + m]) || [], T = (j.hourly && j.hourly["temperature_2m_" + m]) || [];
    const s = S.filter(v => typeof v === "number"), t = T.filter(v => typeof v === "number");
    if (s.length >= 18) snows.push(s.reduce((a, b) => a + b, 0));
    if (t.length >= 18) tmins.push(Math.min(...t));
  }
  if (!snows.length && !tmins.length) return null;
  const mean = a => a.reduce((x, y) => x + y, 0) / a.length;
  return { snow: snows.length ? mean(snows) : 0, tmin: tmins.length ? mean(tmins) : 99 };
}

/* ---- Nøkler: lages automatisk første gang og lagres i KV ---- */
async function vapidKeys(env) {
  const saved = await env.TOKENS.get("vapid", "json");
  if (saved) return saved;
  const kp = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const jwk = await crypto.subtle.exportKey("jwk", kp.privateKey);
  const pub = b64u(new Uint8Array(await crypto.subtle.exportKey("raw", kp.publicKey)));
  const keys = { jwk, pub };
  await env.TOKENS.put("vapid", JSON.stringify(keys));
  return keys;
}

export async function sendPush(env, endpoint, sub, payload, keys) {
  keys = keys || await vapidKeys(env);
  const body = await encryptPayload(new TextEncoder().encode(JSON.stringify(payload)), sub.keys.p256dh, sub.keys.auth);
  const jwt = await vapidJwt(new URL(endpoint).origin, keys.jwk);
  return fetch(endpoint, {
    method: "POST",
    headers: {
      Authorization: `vapid t=${jwt}, k=${keys.pub}`,
      "Content-Encoding": "aes128gcm", "Content-Type": "application/octet-stream",
      TTL: "43200", Urgency: "high",
    },
    body,
  });
}

async function vapidJwt(aud, jwk) {
  const enc = o => b64u(new TextEncoder().encode(JSON.stringify(o)));
  const unsigned = enc({ typ: "JWT", alg: "ES256" }) + "." + enc({ aud, exp: Math.floor(Date.now() / 1000) + 12 * 3600, sub: PUSH_SUBJECT });
  const key = await crypto.subtle.importKey("jwk", jwk, { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]);
  const sig = new Uint8Array(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, new TextEncoder().encode(unsigned)));
  return unsigned + "." + b64u(sig);
}

// RFC 8291 (aes128gcm): krypterer innholdet så bare mottakerens nettleser kan lese det.
export async function encryptPayload(plain, p256dhB64, authB64) {
  const uaPub = unb64u(p256dhB64), auth = unb64u(authB64);
  const as = await crypto.subtle.generateKey({ name: "ECDH", namedCurve: "P-256" }, true, ["deriveBits"]);
  const asPub = new Uint8Array(await crypto.subtle.exportKey("raw", as.publicKey));
  const uaKey = await crypto.subtle.importKey("raw", uaPub, { name: "ECDH", namedCurve: "P-256" }, false, []);
  const shared = new Uint8Array(await crypto.subtle.deriveBits({ name: "ECDH", public: uaKey }, as.privateKey, 256));
  const te = new TextEncoder();
  const hkdf = async (salt, ikm, info, bits) => {
    const k = await crypto.subtle.importKey("raw", ikm, "HKDF", false, ["deriveBits"]);
    return new Uint8Array(await crypto.subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt, info }, k, bits));
  };
  const ikm = await hkdf(auth, shared, concat(te.encode("WebPush: info\0"), uaPub, asPub), 256);
  const salt = crypto.getRandomValues(new Uint8Array(16));
  const cek = await hkdf(salt, ikm, te.encode("Content-Encoding: aes128gcm\0"), 128);
  const nonce = await hkdf(salt, ikm, te.encode("Content-Encoding: nonce\0"), 96);
  const aes = await crypto.subtle.importKey("raw", cek, "AES-GCM", false, ["encrypt"]);
  const ct = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce }, aes, concat(plain, new Uint8Array([2]))));
  const header = new Uint8Array(21); header.set(salt, 0); new DataView(header.buffer).setUint32(16, 4096); header[20] = asPub.length;
  return concat(header, asPub, ct);
}
function concat(...a) { const out = new Uint8Array(a.reduce((n, x) => n + x.length, 0)); let o = 0; for (const x of a) { out.set(x, o); o += x.length; } return out; }
function b64u(u8) { let s = ""; for (const b of u8) s += String.fromCharCode(b); return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, ""); }
function unb64u(str) { const s = atob(str.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((str.length + 3) % 4)); return Uint8Array.from(s, c => c.charCodeAt(0)); }

// Én fornyelse om gangen per instans, så to samtidige oppslag ikke bruker samme refresh token
// (Netatmo bytter den ved hver fornyelse, og da kan den lagrede bli ugyldig).
let refreshing = null;
async function accessToken(env, force) {
  const saved = force ? null : await env.TOKENS.get("access", "json");
  if (saved && saved.expires > Date.now() + 60000) return saved.token;
  if (!refreshing) refreshing = renewToken(env).finally(() => { refreshing = null; });
  return refreshing;
}

async function renewToken(env) {
  const stored = await env.TOKENS.get("refresh");
  // Prøv den lagrede først. Virker den ikke, prøv den som står under Settings → Variables and Secrets,
  // så holder det å lime inn en ny token der hvis innloggingen har gått ut.
  const candidates = [...new Set([stored, env.NETATMO_REFRESH_TOKEN].filter(Boolean))];
  if (!candidates.length) throw new Error("Mangler NETATMO_REFRESH_TOKEN");
  let lastErr = "";
  for (const refresh of candidates) {
    const r = await fetch("https://api.netatmo.com/oauth2/token", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded;charset=UTF-8" },
      body: new URLSearchParams({
        grant_type: "refresh_token",
        refresh_token: refresh,
        client_id: env.NETATMO_CLIENT_ID,
        client_secret: env.NETATMO_CLIENT_SECRET,
      }),
    });
    const j = await r.json().catch(() => ({}));
    if (r.ok && j.access_token) {
      // Netatmo gir ny refresh token ved hver fornyelse; den gamle slutter å virke.
      await env.TOKENS.put("refresh", j.refresh_token || refresh);
      await env.TOKENS.put("access", JSON.stringify({ token: j.access_token, expires: Date.now() + (j.expires_in || 10800) * 1000 }));
      return j.access_token;
    }
    lastErr = j.error || r.status;
  }
  throw new Error("Netatmo-innlogging feilet: " + lastErr + (lastErr === "invalid_grant" ? " (lag ny refresh token på dev.netatmo.com)" : ""));
}

async function publicTemps(token, lat, lon, d) {
  const q = new URLSearchParams({
    lat_ne: (lat + d).toFixed(4), lon_ne: (lon + d * 2).toFixed(4),
    lat_sw: (lat - d).toFixed(4), lon_sw: (lon - d * 2).toFixed(4),
    required_data: "temperature", filter: "true",
  });
  let r;
  // Netatmo svarer iblant 502/503 en kort stund; prøv én gang til etter et lite øyeblikk.
  for (let i = 0; i < 2; i++) {
    r = await fetch("https://api.netatmo.com/api/getpublicdata?" + q, { headers: { Authorization: "Bearer " + token } });
    if (r.status < 500 || i) break;
    await new Promise(ok => setTimeout(ok, 1500));
  }
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error("Netatmo svarte " + r.status + (j.error && j.error.message ? ": " + j.error.message : ""));
  return parseStations(j.body || []);
}

// Plukker ut siste utetemperatur per stasjon fra getpublicdata-svaret.
export function parseStations(body) {
  const out = [];
  for (const st of body) {
    const loc = st.place && st.place.location;
    if (!loc || !st.measures) continue;
    for (const m of Object.values(st.measures)) {
      if (!m.type || !m.res) continue;
      const i = m.type.indexOf("temperature");
      if (i < 0) continue;
      const times = Object.keys(m.res).map(Number).sort((a, b) => b - a);
      if (!times.length) continue;
      const t = m.res[times[0]][i];
      if (typeof t !== "number") continue;
      out.push({ lat: loc[1], lon: loc[0], temp: t, time: times[0] * 1000, alt: st.place.altitude ?? null });
      break;
    }
  }
  return out;
}

export function summarize(stations, lat, lon, radius = 3) {
  const all = stations
    .filter(s => Date.now() - s.time < 2 * 3600e3)
    .map(s => ({ ...s, dist: distKm(lat, lon, s.lat, s.lon) }))
    .sort((a, b) => a.dist - b.dist);
  const inside = all.filter(s => s.dist <= radius);
  const fresh = (inside.length >= 3 ? inside : all.slice(0, 8)).slice(0, 40);
  if (!fresh.length) return { count: 0 };
  const temps = fresh.map(s => s.temp).sort((a, b) => a - b);
  const mid = Math.floor(temps.length / 2);
  const median = temps.length % 2 ? temps[mid] : (temps[mid - 1] + temps[mid]) / 2;
  const round = (v, n = 1) => Math.round(v * 10 ** n) / 10 ** n;
  return {
    count: fresh.length,
    radius,
    median: round(median),
    nearest: { temp: fresh[0].temp, dist: round(fresh[0].dist), time: fresh[0].time },
    maxDist: round(fresh[fresh.length - 1].dist),
    // Bare temperatur, avstand og tid går til appen, ikke nøyaktig plassering av folks stasjoner.
    stations: fresh.map(s => ({ temp: s.temp, dist: round(s.dist), time: s.time })),
  };
}

function distKm(a, b, c, d) {
  const R = 6371, r = Math.PI / 180, x = (d - b) * r * Math.cos((a + c) / 2 * r), y = (c - a) * r;
  return Math.sqrt(x * x + y * y) * R;
}
function json(obj, status, headers) {
  return new Response(JSON.stringify(obj), { status, headers: { "Content-Type": "application/json; charset=utf-8", ...headers } });
}
function withHeaders(res, headers) {
  const r = new Response(res.body, res);
  for (const [k, v] of Object.entries(headers)) r.headers.set(k, v);
  return r;
}

/* ---------- Snødybde fra NVE (seNorge via GridTimeSeries) ---------- */
async function snowRoute(url, cors) {
  const lat = parseFloat(url.searchParams.get("lat")), lon = parseFloat(url.searchParams.get("lon"));
  if (!isFinite(lat) || !isFinite(lon)) return json({ error: "Mangler gyldig lat og lon" }, 400, cors);
  const [x, y] = utm33(lat, lon).map(Math.round);
  const day = d => new Date(d).toISOString().slice(0, 10);
  const end = Date.now(), start = end - 150 * 864e5;
  const cacheKey = new Request(`https://nve-cache.local/sd/${x}/${y}/${day(end)}`);
  const cache = caches.default;
  const hit = await cache.match(cacheKey);
  if (hit) return withHeaders(hit, cors);
  const r = await fetch(`https://gts.nve.no/api/GridTimeSeries/${x}/${y}/${day(start)}/${day(end)}/sd.json`, { headers: { Accept: "application/json" } });
  if (!r.ok) return json({ depth: null, error: "NVE svarte " + r.status }, 200, cors);
  const j = await r.json();
  const data = j.Data || j.data || [], nodata = j.NoDataValue !== undefined ? j.NoDataValue : 65535;
  const unit = String(j.Unit || j.unit || "mm").toLowerCase();
  const toCm = v => unit.startsWith("cm") ? v : unit === "m" ? v * 100 : v / 10;
  const t0 = Date.parse(j.StartDate || j.startDate || day(start)), step = (j.TimeResolution || 1440) * 60e3;
  const series = [];
  data.forEach((v, i) => { if (typeof v === "number" && v !== nodata && v >= 0 && v < 60000) series.push({ d: day(t0 + i * step), cm: Math.round(toCm(v) * 10) / 10 }); });
  const last = series[series.length - 1];
  const body = last ? { source: "NVE seNorge", depth: last.cm, date: last.d, series } : { depth: null };
  const res = json(body, 200, { ...cors, "Cache-Control": "public, max-age=10800" });
  await cache.put(cacheKey, res.clone());
  return res;
}
/* WGS84 -> UTM sone 33 (EUREF89), som NVE bruker. */
function utm33(lat, lon) {
  const a = 6378137, f = 1 / 298.257222101, e2 = f * (2 - f), k0 = 0.9996, lon0 = 15 * Math.PI / 180;
  const phi = lat * Math.PI / 180, lam = lon * Math.PI / 180, n = f / (2 - f);
  const A = a / (1 + n) * (1 + n * n / 4 + n ** 4 / 64), e = Math.sqrt(e2);
  const t = Math.sinh(Math.atanh(Math.sin(phi)) - e * Math.atanh(e * Math.sin(phi)));
  const xi = Math.atan2(t, Math.cos(lam - lon0)), eta = Math.atanh(Math.sin(lam - lon0) / Math.sqrt(1 + t * t));
  const al = [n / 2 - 2 * n * n / 3 + 5 * n ** 3 / 16, 13 * n * n / 48 - 3 * n ** 3 / 5, 61 * n ** 3 / 240];
  let X = xi, Y = eta;
  for (let j = 0; j < 3; j++) { X += al[j] * Math.sin(2 * (j + 1) * xi) * Math.cosh(2 * (j + 1) * eta); Y += al[j] * Math.cos(2 * (j + 1) * xi) * Math.sinh(2 * (j + 1) * eta); }
  return [500000 + k0 * A * Y, k0 * A * X];
}
