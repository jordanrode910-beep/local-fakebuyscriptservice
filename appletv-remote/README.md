# TV Remote – Apple TV Fernbedienung für Android

Steuere dein Apple TV mit dem Handy – per **WLAN** (wie die iPhone-Fernbedienung, Koppeln mit Code auf dem TV) oder per **Infrarot** über den IR-Blaster deines Handys.

**APK herunterladen:** [`release/TV-Remote.apk`](release/TV-Remote.apk)

| Geräteauswahl | Fernbedienung | Infrarot | Einstellungen | Code-Eingabe |
|---|---|---|---|---|
| ![](docs/1_devices.png) | ![](docs/2_remote.png) | ![](docs/3_remote_ir.png) | ![](docs/4_settings.png) | ![](docs/5_pin.png) |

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

## Infrarot-Modus (nur Handys mit IR-Sender, z. B. Xiaomi/Redmi/Poco)
* Sendet die Codes der Apple Remote (NEC, 38 kHz, `0xEE 0x87 <Befehl> <ID>`).
* **Koppeln:** Einstellungen › Infrarot › „Koppeln“ (entspricht Menü + Rechts halten) – Handy auf das Apple TV richten.
* Neuere Apple TVs: *Einstellungen › Fernbedienungen und Geräte › Fernbedienung lernen* und die Tasten der App drücken.
* Im IR-Modus gibt es nur Richtung, OK, Zurück und Play/Pause (mehr kann die Apple-IR-Fernbedienung auch nicht).

## Technik
* `protocol/` – reines Kotlin: Apple *Companion Link* Protokoll (HAP Pair-Setup mit SRP-6a 3072/SHA-512,
  Ed25519, X25519, ChaCha20-Poly1305, OPACK), HID-Tasten.
* `app/` – Jetpack Compose UI, Bonjour-Suche (`_companion-link._tcp`), `ConsumerIrManager` für IR.
* `tools/fake_atv.py` – simuliertes Apple TV (basierend auf pyatv) zum Testen:
  ```
  pip install pyatv srptools==1.0.1
  python tools/fake_atv.py 49153 &
  ./gradlew :protocol:itest        # koppelt (PIN 1111), verifiziert, sendet Tasten
  ```
* Build: `./gradlew :app:assembleRelease` (Android SDK 34). Screenshots: `./gradlew :app:testDebugUnitTest`.

Nicht mit Apple Inc. verbunden.
