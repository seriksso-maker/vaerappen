# Android-appen (med widget)

Tre apper bygges fra samme kode: **Sjekk været**, **Brattskog-vær** og **FjellVær**. Hver av dem viser nettappen i fullskjerm
og har en widget for hjemskjermen med sted, temperatur, vær og nysnø neste 24 timer.

- Nettappen sender sted og snitt til widgeten (`window.AndroidApp.update(...)` i index.html).
- Widgeten oppdaterer seg selv hver halvtime med Yr/MET og modellene fra Open-Meteo.
- App-ikonet hentes fra `icon-maskable-512.png` (og `brattskog/` og `fjellvaer/`) ved hver bygging.

Bygges automatisk av GitHub Actions (`.github/workflows/android.yml`). Fra `main` legges APK-ene ut som nedlasting:

- https://github.com/seriksso-maker/vaerappen/releases/latest/download/SjekkVaeret.apk
- https://github.com/seriksso-maker/vaerappen/releases/latest/download/BrattskogVaer.apk
- https://github.com/seriksso-maker/vaerappen/releases/latest/download/FjellVaer.apk

Signeringsnøkkelen ligger ikke i repoet. Den hentes fra GitHub Secrets (VAER_KEYSTORE_BASE64, VAER_STORE_PASSWORD, VAER_KEY_ALIAS, VAER_KEY_PASSWORD).
Endringer i nettappen kommer automatisk inn i Android-appen. Bare endringer i widgeten krever ny APK.
