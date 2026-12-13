# GB Meteo

Previsioni meteo che fanno la media di più modelli (ECMWF, ICON, ICON-2I, Météo-France, GFS, UKMO, GEM via Open-Meteo, e MET Norway).

- `app/src/main/assets/index.html`: l'app web (funziona anche aperta da sola nel browser).
- L'app Android è una WebView che carica quella pagina. GitHub Actions compila l'APK a ogni push su `main` e lo pubblica nelle Release.
