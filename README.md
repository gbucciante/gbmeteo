# GB Meteo

Previsioni meteo che fanno la media di più modelli (ECMWF, ICON, ICON-2I, Météo-France, GFS, UKMO, GEM via Open-Meteo, e MET Norway).

- `app/src/main/assets/index.html`: l'app web (funziona anche aperta da sola nel browser).
- L'app Android è una WebView che carica quella pagina. GitHub Actions compila l'APK a ogni push su `main` e lo pubblica nelle Release.

## Widget

Sette widget per la schermata home (Riepilogo, Adesso, Ora per ora, Settimana, Pioggia, Allerte, Sole e aria): `Widgets.java` li disegna con i dati che `WeatherCore.java` salva nelle preferenze, circa ogni 30 minuti e all'apertura dell'app. Le immagini `drawable-nodpi/pv_*.png` sono le anteprime nel selettore di Android e nella scheda Fonti.

## Chiave di firma

L'APK viene firmato solo in GitHub Actions, con la chiave nei secrets del repository: `KEYSTORE_BASE64` (il file .p12 in base64), `KEYSTORE_PASSWORD` e, facoltativo, `KEY_ALIAS` (predefinito `gbmeteo`). Senza questi secrets la compilazione si ferma. La chiave non è nel repository: conservane una copia, perché senza la stessa chiave gli aggiornamenti non si installano sopra la versione già presente.
