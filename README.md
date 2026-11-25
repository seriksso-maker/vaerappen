# Sjekk været

En enkel værapp for mobil som henter varselet for der du er fra flere leverandører og viser snittet.

**Kilder (ingen API-nøkler):** Yr/MET Norway, SMHI, og via Open-Meteo: ECMWF, DWD ICON, NOAA GFS, Météo-France, UK Met Office og DMI.
Stedsnavn fra BigDataCloud, stedsøk fra Open-Meteo.

Appen er én statisk side (`index.html`) med manifest og service worker, så den kan legges på hjemskjermen.
Den publiseres med GitHub Pages fra `main`.

Adresse: https://seriksso-maker.github.io/vaerappen/

Ved hver publisering: øk `BUILD` i index.html og `build` i version.json med 1, og bytt cache-navnet i sw.js. Da laster åpne apper inn ny versjon av seg selv.
