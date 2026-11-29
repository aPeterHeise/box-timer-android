# Box Timer

Eigenständige Android-App für Sparring, Sandsack und Reaktionsdrills. Beim ersten Start ist **Partner-Reaktion** mit sechs Runden à 2:00, 1:00 Pause, 0:30 Vorlauf und zufälligen Reaktionssignalen im Abstand von 20–30 Sekunden ausgewählt. Alle Werte sind einstellbar. Profile, optionale individuelle Runden und der Verlauf bleiben auf dem Gerät.

## Training und Musik

Musik in der gewünschten App starten, in Box Timer den **Soundcheck** öffnen und danach das Training starten. Für Signale fordert Box Timer kurzzeitig den Android-Audiofokus `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` an. Android senkt kompatible Musikplayer ab und hebt die Lautstärke anschließend wieder an. Falls ein Player dabei pausiert, lässt sich „Musik bei Signalen absenken“ unter **Einstellungen → Klänge und Musik** ausschalten. Die Signale werden dann ohne Absenkung zugemischt. Spotify Connect und direktes Casting können eine andere Audioquelle verwenden.

Der Timer läuft in einem Foreground-Service weiter. Bei einem erkannten Audioausfall oder einem stark verspäteten Phasenwechsel zeigt die App eine Unterbrechung an. Nach einem Prozessabbruch dient der letzte gespeicherte Zwischenstand als Grundlage zum bewussten Neustart der Runde. Hersteller-Akkubeschränkungen und erzwungener Tiefschlaf können den Audiotakt beeinträchtigen. Über **Einstellungen → Android-Akkueinstellungen** lassen sich die Systemeinstellungen öffnen.

## Build

- Android Studio Panda 3 Patch 1 oder neuer, JDK 17, Android SDK Platform 37.0 und Build Tools 36.0.0.
- Projektordner `box-timer-android` direkt in Android Studio öffnen oder `ANDROID_HOME` auf das installierte SDK setzen.
- `./gradlew assembleDebug testDebugUnitTest lintDebug`
- `./gradlew connectedDebugAndroidTest` mit einem Android-Gerät oder Emulator.
- `./gradlew bundleRelease` erstellt das Release-Bundle. Für die Verteilung muss es mit dem vorgesehenen Upload-Key signiert werden.
- Paketname `de.boxtimer.training`, Mindestversion Android 8.0 (API 26).

Die Timerlogik nutzt `elapsedRealtime()`, feste Ereigniszeiten pro Phase und ein Service-eigenes Zustandsmodell. Room speichert Profile, Zwischenstände und den Verlauf. DataStore hält Entwürfe und die gewählten App-Optionen. Profile und eigene kurze Sounds werden über die Android-Dateiauswahl als versioniertes ZIP ausgetauscht.

## Assets

- [Icon-Original](branding/box-timer-icon.png) ist der gewählte dritte Entwurf aus dem Chat. Die App nutzt dieselbe Grafik für das farbige Launcher-Symbol und die Wortmarke und enthält eine monochrome Variante.
- Glocken, Holzklack und elektronische Töne wurden für dieses Projekt synthetisiert. `python3 tools/generate_sounds.py` erzeugt die eingebauten WAV-Dateien ohne externe Samples.
- Importierte Aufnahmen gehören dem jeweiligen Nutzer und verbleiben auf dem Gerät, bis ein Profil mit ihnen ausdrücklich exportiert wird.

## Geprüfter Build

Die [Test-APK](dist/box-timer-1.0.0.apk) ist direkt installierbar. Das [Release-Bundle](dist/box-timer-1.0.0-release.aab) ist für die Signierung zur Veröffentlichung vorgesehen. Der Build mit Android SDK 37, sieben JVM-Tests und Android-Lint ohne Fehler ist durchgelaufen. Zwei Tests für Import und Export liefen erfolgreich auf einem Android-17-Emulator. Ein Android-16-Emulator hat den Wechsel vom Vorlauf in die Runde bei gesperrtem Bildschirm und die kurzzeitige Anforderung und Freigabe des Audiofokus protokolliert. Mit deaktivierter Host-Audioausgabe meldete ein separater Testplayer in allen 190 Stichproben laufende Wiedergabe. Android protokollierte seine Lautstärkeabsenkung bei Glocke, Countdown und Reaktionssignal. Drei Abweichungen der gemeldeten Wiedergabeposition lagen außerhalb der Signalzeitfenster. Der Höreindruck bleibt am physischen Gerät zu prüfen.

## Geräteprüfung vor Veröffentlichung

Spotify und einen weiteren Musikplayer auf einem physischen Pixel, Samsung und einem Gerät mit strengen Akkubeschränkungen jeweils mit Handylautsprecher und Bluetooth prüfen. Mindestens 30 Minuten Musik und Training mit gesperrtem Bildschirm, dann Pause, Fortsetzen und Abbruch. Musikposition muss fortlaufen, Signale müssen hörbar sein, die Musiklautstärke muss sich nach jeder Gruppe erholen. Telefonanruf, getrennten Audioausgang, verweigerte Benachrichtigungen und Doze separat prüfen. Hintergrundbetrieb, Audiofokus und Upload-Signatur gehören zur Play-Freigabe.

[Android Audio Focus](https://developer.android.com/media/optimize/audio-focus) · [Android 17 Hintergrundaudio](https://developer.android.com/about/versions/17/changes/bg-audio) · [Doze](https://developer.android.com/training/monitoring-device-state/doze-standby)
