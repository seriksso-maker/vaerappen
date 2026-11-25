# Netatmo i Sjekk været og Brattskog-vær

Netatmo gir bare ut data til innloggede apper. Nøklene kan ikke ligge i selve appen, for da kan hvem som helst lese dem. Derfor går appen via en liten gratis tjeneste hos Cloudflare (`worker.js`), som holder nøklene hemmelige og bare sender temperaturene videre.

Dette tar ca. 15 minutter, og du gjør det én gang.

## 1. Lag en Netatmo-app (nøkler)

1. Gå til https://dev.netatmo.com og logg inn med en Netatmo-konto. Du kan lage en gratis konto selv om du ikke har stasjon.
2. Trykk på kontonavnet ditt og velg **My apps** → **Create**.
3. Fyll inn navn (f.eks. «Sjekk været»), en kort beskrivelse og e-posten din. Kryss av for vilkårene og lagre.
4. Noter **client ID** og **client secret**.
5. Nederst på app-siden finner du **Token generator**. Velg scope **read_station**, trykk **Generate token** og godkjenn.
6. Noter **refresh token**. Del den ikke med noen.

## 2. Lag tjenesten hos Cloudflare

1. Lag en gratis konto på https://dash.cloudflare.com.
2. Gå til **Storage & Databases → KV**, og lag et område (namespace) som heter `TOKENS`.
3. Gå til **Compute (Workers) → Create → Create Worker**. Gi den navnet `netatmo-vaer` og trykk **Deploy**.
4. Trykk **Edit code**. Slett alt som står der, lim inn hele innholdet fra `worker.js` og trykk **Deploy**.
5. Gå til **Settings → Bindings → Add → KV namespace**. Variabelnavn: `TOKENS`, og velg området du lagde.
6. Gå til **Settings → Variables and Secrets** og legg til tre hemmeligheter (type *Secret*):
   - `NETATMO_CLIENT_ID`
   - `NETATMO_CLIENT_SECRET`
   - `NETATMO_REFRESH_TOKEN`
7. Kopier adressen til workeren. Den ser slik ut: `https://netatmo-vaer.DITTNAVN.workers.dev`.

Test den ved å åpne `https://netatmo-vaer.DITTNAVN.workers.dev/?lat=59.91&lon=10.75` i nettleseren. Da skal du se tall med `"count"` og `"median"`.

## 3. Koble appene til

Send adressen fra punkt 2.7 til Claude. Den settes inn som `NETATMO_URL` i `index.html` og `brattskog/index.html`.

## Hva appen viser

Under «Virkelig temp. nå» står for eksempel «Netatmo −2,3° (5 stasjoner innen 3 km)». Tallet er medianen av de nærmeste offentlige stasjonene som har målt de siste 2 timene. Medianen gjør at én stasjon som står i sola eller inntil en husvegg, ikke drar tallet skjevt. Tjenesten sender bare temperatur, avstand og tid videre til appen, ikke nøyaktig hvor folks stasjoner står.

Netatmo tillater et begrenset antall oppslag i timen. Tjenesten husker svaret for samme område i 10 minutter, så det holder godt til eget bruk.
