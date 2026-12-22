# Run Ride Hatch

Monster-Sammelspiel für Läufer und Radfahrer: Echte Kilometer beim Laufen, Gehen oder Radeln brüten Monster aus, trainieren sie und bringen sie ins Würfelduell.

- Spiel (Web): https://fidel23castro.github.io/Run-Ride-Hatch/
- Android-App (neuester Build): https://github.com/fidel23castro/Run-Ride-Hatch/releases/latest/download/RunRideHatch.apk
- Datenschutz: https://fidel23castro.github.io/Run-Ride-Hatch/datenschutz.html

## Update veröffentlichen
1. `index.html` ändern, Versionsnummer im Kopfkommentar, in der Fußzeile und bei `APP_VER` erhöhen.
2. Dieselbe Nummer in `version.json` eintragen (muss genau zu `APP_VER` passen). `sw.js` bleibt unverändert.
3. `index.html` nach `android/app/src/main/assets/www/` kopieren. Für eine neue Store-Version `versionCode` und `versionName` in `android/app/build.gradle.kts` erhöhen.
4. Hochladen – die App holt das Update im Hintergrund, aktiv wird es beim nächsten Start. Die Android-App startet immer vom Handy (eingebaute oder zuletzt geladene Version).

Schriften: Baloo 2 und Nunito (SIL Open Font License), in `index.html` eingebettet.

Hervorgegangen aus Pedal Pals (v0.40).
