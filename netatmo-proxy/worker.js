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
//   KV-binding TOKENS       (lagrer tilgangsnøkkel og ny refresh token)

const ALLOWED_ORIGINS = ["https://seriksso-maker.github.io"];
const CACHE_SECONDS = 600; // samme punkt hentes høyst hvert 10. minutt

export default {
  async fetch(request, env, ctx) {
    const origin = request.headers.get("Origin") || "";
    const cors = {
      "Access-Control-Allow-Origin": ALLOWED_ORIGINS.includes(origin) ? origin : ALLOWED_ORIGINS[0],
      "Access-Control-Allow-Methods": "GET, OPTIONS",
      "Vary": "Origin",
    };
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    if (request.method !== "GET") return json({ error: "Bare GET" }, 405, cors);

    const url = new URL(request.url);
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

    try {
      const token = await accessToken(env);
      let stations = [];
      for (const d of [Math.max(0.05, radius / 100), 0.15]) { // litt større enn rekkevidden, så ca. 15 km hvis det er få stasjoner
        stations = await publicTemps(token, lat, lon, d);
        if (stations.length >= 3) break;
      }
      const result = summarize(stations, lat, lon, radius);
      const res = json(result, 200, { "Cache-Control": `public, max-age=${CACHE_SECONDS}` });
      ctx.waitUntil(cache.put(cacheKey, res.clone()));
      return withHeaders(res, cors);
    } catch (e) {
      return json({ error: String(e.message || e) }, 502, cors);
    }
  },
};

async function accessToken(env) {
  const saved = await env.TOKENS.get("access", "json");
  if (saved && saved.expires > Date.now() + 60000) return saved.token;

  const refresh = (await env.TOKENS.get("refresh")) || env.NETATMO_REFRESH_TOKEN;
  if (!refresh) throw new Error("Mangler NETATMO_REFRESH_TOKEN");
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
  const j = await r.json();
  if (!r.ok || !j.access_token) throw new Error("Netatmo-innlogging feilet: " + (j.error || r.status));
  // Netatmo gir ny refresh token ved hver fornyelse; den gamle slutter å virke.
  if (j.refresh_token) await env.TOKENS.put("refresh", j.refresh_token);
  await env.TOKENS.put("access", JSON.stringify({ token: j.access_token, expires: Date.now() + (j.expires_in || 10800) * 1000 }));
  return j.access_token;
}

async function publicTemps(token, lat, lon, d) {
  const q = new URLSearchParams({
    lat_ne: (lat + d).toFixed(4), lon_ne: (lon + d * 2).toFixed(4),
    lat_sw: (lat - d).toFixed(4), lon_sw: (lon - d * 2).toFixed(4),
    required_data: "temperature", filter: "true",
  });
  const r = await fetch("https://api.netatmo.com/api/getpublicdata?" + q, { headers: { Authorization: "Bearer " + token } });
  const j = await r.json();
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
