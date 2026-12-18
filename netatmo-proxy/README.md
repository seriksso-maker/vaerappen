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

## 4. Varsel på mobil

Den samme tjenesten sender varsler ved mye snø eller sterk kulde. Nøklene til varslene lages automatisk første gang, så du trenger ingen nye hemmeligheter.

1. Lim inn den nyeste `worker.js` på samme måte som i punkt 2.4 (**Edit code**, slett alt, lim inn, **Deploy**).
2. Gå til **Settings → Trigger events** (iblant **Triggers**) → **Add** → **Cron trigger**.
3. Velg **Hourly** (hver time), eller skriv `0 * * * *`, og lagre.
4. Åpne appen i Chrome, rull helt ned til «Varsel på mobil» og trykk **Slå på varsler**. Trykk **Send testvarsel** for å sjekke at det kommer fram.

Varselet sjekker snitt av tre modeller (ECMWF, ICON og Yr/MET) for de neste 24 timene. Samme type varsel sendes høyst én gang per 12 timer.

## 5. Snødybde i Norge (NVE)

Samme tjeneste henter snødybde for akkurat punktet fra NVE (seNorge, samme som xgeo.no). Det trengs ingen nøkkel.

1. Åpne tjenesten i Cloudflare → **Edit code**.
2. Merk alt (Ctrl+A), lim inn hele den nye `worker.js` fra denne mappen, og trykk **Deploy**.
3. Sjekk: åpne `https://netatmo-vaer.seriksso.workers.dev/snow?lat=61.32&lon=12.27`. Du skal få noe som `{"source":"NVE seNorge","depth":31,...}`.

Til dette er gjort viser appene bare svenske SMHI-målinger, og bare når stasjonen er under 40 km unna.

## 6. Hvis Netatmo slutter å virke

Åpne `https://netatmo-vaer.seriksso.workers.dev/?lat=61.32&lon=12.27`. Står det `Netatmo-innlogging feilet: invalid_grant`, har innloggingen gått ut:

1. Gå til https://dev.netatmo.com → **My apps** → appen din → **Token generator**. Velg **read_station**, trykk **Generate token** og godkjenn. Kopier **refresh token**.
2. I Cloudflare: workeren `netatmo-vaer` → **Settings → Variables and Secrets** → rediger `NETATMO_REFRESH_TOKEN`, lim inn den nye og lagre.
3. Lim inn nyeste `worker.js` (**Edit code**, slett alt, lim inn, **Deploy**) hvis du ikke har gjort det etter desember 2026. Den nye versjonen prøver selv den nye nøkkelen når den gamle er ugyldig.
4. Åpne lenken over igjen. Nå skal du se `"count"` og `"median"`.

## 7. Telle besøk på appene

Appene melder fra til tjenesten hver gang de åpnes (eller hentes fram igjen etter mer enn 30 minutter). Det sendes bare hvilken app det er, om det er Android-appen eller nettleseren, og om det er første gang i dag på den enheten. Ingen informasjonskapsler, ingen posisjon og ingen ID.

1. Åpne tjenesten `netatmo-vaer` i Cloudflare → **Edit code**.
2. Merk alt (Ctrl+A), lim inn hele den nye `worker.js` fra denne mappen, og trykk **Deploy**.
3. Sett et passord: **Settings → Variables and Secrets → Add**, type *Secret*, navn `STATS_KEY`, og skriv et passord du finner på selv. Lagre.
4. Åpne oversikten: `https://netatmo-vaer.seriksso.workers.dev/stats` og skriv inn passordet. Etterpå står passordet i adressen (`?key=…`), så du kan lagre den som bokmerke og slippe å skrive det igjen. Ikke del den adressen med andre.

Oversikten viser besøk og enheter for i dag, siste 7 og siste 30 dager, og en tabell dag for dag for Sjekk været, Brattskog-vær og TUVær. Tallene lagres i KV-området `TOKENS` og slettes etter 400 dager.

Gratisplanen hos Cloudflare tillater 1000 lagringer i KV per døgn. Hvert besøk bruker én, så telleren holder til rundt 900 besøk om dagen til sammen. Blir det flere, stopper bare tellingen for resten av døgnet; appene virker som før.
