# Run Ride Hatch – Android-App v1.0 (13.12.2026)

Fertige APK (automatisch gebaut): https://github.com/fidel23castro/Run-Ride-Hatch/releases/latest/download/RunRideHatch.apk

Die App lädt das Spiel von https://fidel23castro.github.io/Run-Ride-Hatch/ (Updates ohne neue APK). Ohne Netz und ohne gespeicherte Online-Version zeigt sie die eingebaute Fassung.

Native Android-Hülle für das Spiel. Die GPS-Fahrt läuft als Vordergrund-Dienst und zeichnet auch bei ausgeschaltetem Bildschirm oder im Hintergrund weiter auf. Die Benachrichtigung zeigt km und Zeit.

## Aufbau
- `app/src/main/assets/www/index.html` – das Spiel (Oberfläche, Spielstand im WebView-Speicher)
- `MainActivity.kt` – WebView, Berechtigungen, Schnittstelle `window.Android` (startRide, stopRide, getRide)
- `RideService.kt` – GPS-Aufzeichnung im Hintergrund (Filter: Genauigkeit ≤ 35 m, Schritte ≥ 8 m, Sprünge > 60 km/h werden nicht gezählt)

## Öffnen und aufs Handy bringen
1. Android Studio → File → Open → Ordner `android` wählen → Gradle-Sync abwarten.
   Schlägt Android Studio ein Update für Gradle/AGP vor: annehmen.
2. Handy per USB anschließen. Am Handy müssen die Entwickleroptionen und USB-Debugging aktiv sein.
3. Oben das Handy auswählen und auf ▶ Run klicken.
   Oder als Datei: Build → Build App Bundle(s) / APK(s) → Build APK(s). Die APK aufs Handy kopieren und installieren.
4. Beim ersten Start einer Fahrt erlauben: Standort („Bei Nutzung der App“ reicht), Benachrichtigungen und Ausnahme von der Akku-Optimierung.

## Update einspielen
1. Neue `index.html` nach `app/src/main/assets/www/` kopieren.
2. In `app/build.gradle.kts` `versionCode` +1 und `versionName` anpassen.
3. Run bzw. neue APK bauen. Die App wird überschrieben, der Spielstand bleibt erhalten.

Optional, für Updates ohne neue APK: in `MainActivity.kt` `GAME_URL` auf die gehostete Adresse setzen (z. B. GitHub Pages oder Cloudflare). Dann lädt die App die Oberfläche aus dem Netz. Der GPS-Dienst bleibt nativ. Achtung: Der Spielstand hängt an der Adresse und beginnt dann neu.

## Wenn die Aufzeichnung trotzdem abbricht
Samsung, Xiaomi und Huawei beenden Hintergrund-Apps besonders streng.
- Einstellungen → Apps → Run Ride Hatch → Akku → „Nicht eingeschränkt“
- Samsung zusätzlich: Gerätewartung → Akku → „Nie schlafende Apps“ → Run Ride Hatch hinzufügen
