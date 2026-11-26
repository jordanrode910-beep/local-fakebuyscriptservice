# TV Remote – Apple TV Fernbedienung für Android

Steuere dein Apple TV mit dem Handy – per **WLAN** (wie die iPhone-Fernbedienung, Koppeln mit Code auf dem TV) oder per **Infrarot** über den IR-Blaster deines Handys.

**APK herunterladen:** [`release/TV-Remote.apk`](release/TV-Remote.apk)

| Geräteauswahl | Fernbedienung | Auf TV zeigen | Wiedergabe | Infrarot | Einstellungen | Code-Eingabe |
|---|---|---|---|---|---|---|
| ![](docs/1_devices.png) | ![](docs/2_remote.png) | ![](docs/7_cast_menu.png) | ![](docs/6_casting.png) | ![](docs/3_remote_ir.png) | ![](docs/4_settings.png) | ![](docs/5_pin.png) |

## Installation
1. `TV-Remote.apk` aufs Handy laden und öffnen.
2. „Installation aus unbekannten Quellen“ für den Browser/Dateimanager erlauben.
3. App öffnen.

## WLAN-Modus (jedes Android-Handy)
1. Handy und Apple TV ins **gleiche WLAN**.
2. App öffnen → dein Apple TV aus der Liste wählen.
3. Auf dem Apple TV erscheint ein **4-stelliger Code** → in der App eingeben. Fertig.
4. Das Handy erscheint auf dem Apple TV unter dem Namen, den du in den **Einstellungen › Gerätename** festlegst
   (Einstellungen › Fernbedienungen und Geräte). Nach einer Namensänderung „Mit diesem Namen neu koppeln“ tippen.

Funktionen: Touchpad (wischen = Richtung, tippen in der Mitte = OK, gedrückt halten = langes Drücken),
Zurück, TV/Home (halten = Kontrollzentrum), Play/Pause, Lauter/Leiser, Ruhezustand.

## Auf dem Apple TV zeigen (AirPlay)
Über den Cast-Knopf oben rechts – oder in Galerie/Browser/YouTube auf **Teilen › TV Remote**:

* **Foto** – wird auf dem Handy in ein kurzes Standbild-Video umgewandelt (das Apple TV nimmt per AirPlay nur Videos an) und bis zu 30 Min. angezeigt.
* **Video** – Videos aus der Galerie (MP4/MOV, H.264/HEVC) werden direkt vom Handy gestreamt, mit Pause und Fortschritt.
* **Link** – YouTube-Links öffnen die YouTube-App auf dem Apple TV (Fernbedienungs-Kopplung nötig), direkte `.mp4`/`.m3u8`-Links laufen per AirPlay. Normale Webseiten kann das Apple TV nicht anzeigen – dafür „Bildschirm“.
* **Bildschirm** – spiegelt den Handy-Bildschirm als Live-Stream (ca. 3–6 s Verzögerung, ohne Ton).

Falls das Apple TV AirPlay nur für bestimmte Personen erlaubt, erscheint einmalig ein AirPlay-Code auf dem TV. Am einfachsten: auf dem Apple TV *Einstellungen › AirPlay und HomeKit › Zugriff erlauben* auf „Jeder im selben Netzwerk“.

## Infrarot-Modus (nur Handys mit IR-Sender, z. B. Xiaomi/Redmi/Poco)
* Sendet die Codes der Apple Remote (NEC, 38 kHz, `0xEE 0x87 <Befehl> <ID>`).
* **Koppeln:** Einstellungen › Infrarot › „Koppeln“ (entspricht Menü + Rechts halten) – Handy auf das Apple TV richten.
* Neuere Apple TVs: *Einstellungen › Fernbedienungen und Geräte › Fernbedienung lernen* und die Tasten der App drücken.
* Im IR-Modus gibt es nur Richtung, OK, Zurück und Play/Pause (mehr kann die Apple-IR-Fernbedienung auch nicht).

## Technik
* `protocol/` – reines Kotlin: Apple *Companion Link* Protokoll (HAP Pair-Setup mit SRP-6a 3072/SHA-512,
  Ed25519, X25519, ChaCha20-Poly1305, OPACK), HID-Tasten.
* `app/` – Jetpack Compose UI, Bonjour-Suche (`_companion-link._tcp`), `ConsumerIrManager` für IR.
* `protocol/` außerdem: AirPlay-2-Client (`AirPlayClient`: Transient-/PIN-Pairing, verschlüsseltes RTSP, Event-Kanal, NTP-Timing, `/play`),
  HTTP-Medienserver mit Range-Support und HLS/MPEG-TS-Muxer für die Bildschirmübertragung.
* `tools/fake_atv.py` / `tools/fake_airplay.py` – simulierte Apple TVs (basierend auf pyatv) zum Testen:
  ```
  pip install pyatv srptools==1.0.1
  python tools/fake_atv.py 49153 &
  ./gradlew :protocol:itest        # Fernbedienung: koppelt (PIN 1111), verifiziert, sendet Tasten
  python tools/fake_airplay.py 7000 [--require-pin] &
  ./gradlew :protocol:itest -PitestMain=ItestCastKt -PitestArgs="7000 test.h264 test.mp4 [pin]"
  ```
* Build: `./gradlew :app:assembleRelease` (Android SDK 34). Screenshots: `./gradlew :app:testDebugUnitTest`.

Nicht mit Apple Inc. verbunden.
