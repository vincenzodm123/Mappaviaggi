# MappaViaggi

App Android che mostra su un globo i paesi visitati, i viaggi anno per anno, i tragitti e i voli.

Fonti dati (tutto resta sul telefono):
- Cronologia di Google Maps: Impostazioni > Posizione > Servizi di localizzazione > Cronologia > Esporta
- Google Foto via Takeout: lo zip viene letto senza estrarre le immagini, solo i file .json
- Foto sul telefono: posizione dai dati EXIF

L'APK viene compilato da GitHub Actions ed è nelle Release.
Confini dei paesi: Natural Earth (pubblico dominio), scaricati durante la build.
