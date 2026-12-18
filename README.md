<p align="center">
  <img src="docs/bilder/symbol.svg" width="112" alt="">
</p>

<h1 align="center">LiCam</h1>

<p align="center">
  <b>Die Kamera wie am iPhone – Porträt mit Tiefe, Makro und Doppelaufnahme.</b><br>
  Android · ohne Internetberechtigung · ohne KI ab Werk · GPL-3.0<br>
  <a href="https://lisoftware.de/licam/">lisoftware.de/licam</a>
</p>

<p align="center">
  <a href="https://github.com/veritasX1/LiCam/releases/download/v0.8.86/LiCam-0.8.86.apk"><b>⬇ APK herunterladen</b></a> · Android · Version 0.8.86<br>
  <sub>SHA-256 0dfc7a0e14e19b15894a2c57deaf3aeb755a3da9473b94a220287f2f757249f7</sub><br>
  <sub><a href="https://github.com/veritasX1/LiCam/releases">alle Versionen</a> · auch auf <a href="https://lisoftware.de/licam/">lisoftware.de/licam</a></sub>
</p>

<p align="center">
  <img src="docs/bilder/01-hero.jpg" width="200" alt="LiCam: Sucher mit Raster, Zoomstufen und Modi wie am iPhone">
  <img src="docs/bilder/02-menue.jpg" width="200" alt="Schnellmenü">
  <img src="docs/bilder/03-portraet.jpg" width="200" alt="Porträt">
</p>

## Was LiCam kann

LiCam bedient sich wie die Kamera des iPhones: Modi wischen, antippen zum Scharfstellen, auslösen.
Fotos und Videos landen in deiner Galerie und nirgends sonst. Die Bedienelemente sind aus Glas wie in iOS 27.

- **Foto und Video** mit Zoom von 0,7× bis 5× und Schnellmenü.
- **Porträt mit Tiefe aus zwei Kameras:** LiCam vergleicht die Bilder zweier Kameras und berechnet, was vorne und was hinten ist. Tiefe nachträglich anpassen wie in Fotos am iPhone, Personenmaske für saubere Kanten (Beta).
- **Makro** schaltet von allein um, wenn du nah herangehst.
- **HDR:** mehrere Aufnahmen zu einem Bild verrechnet, ohne Geisterbilder bei Bewegung.
- **Doppelaufnahme:** Vorder- und Rückkamera gleichzeitig im Video.
- **Flüssig:** Sucher mit bis zu 120 Hz, schneller Start ohne schwarze Pause.
- **Wasserwaage und Raster** wie am iPhone, ein- und ausschaltbar.
- **Einstellungen beibehalten:** Modus, Makro und Belichtung bleiben, wie du sie verlassen hast.
- **Fotoansicht** zum Ansehen und Teilen.

## Datenschutz

LiCam hat **keine Internetberechtigung**. Was du fotografierst, liegt in deiner Galerie und geht nirgendwohin.
KI ist ab Werk aus: Wer will, lädt selbst ein Modell aufs Gerät.

## Grundsätze

Alle Li-Apps folgen demselben Kompass:

- **Privatsphäre:** Deine Daten bleiben auf deinem Gerät oder deinem eigenen Server.
- **Kontrolle:** Jede Funktion lässt sich abschalten, nichts geschieht ungefragt.
- **Einfachheit:** Bedienung nach Apples Human Interface Guidelines.
- **Kostenlos für immer:** keine Käufe, keine Abos, keine Werbung, keine Telemetrie.

## Laden

APK unter [Releases](https://github.com/veritasX1/LiCam/releases) oder auf [lisoftware.de/licam](https://lisoftware.de/licam/).
LiCam ist noch in Entwicklung.

## Bauen

LiCam bindet die gemeinsamen Bausteine [LiMaterial](https://github.com/veritasX1/LiMaterial) und LiUI als Nachbarordner ein
(`../LiMaterial`, `../LiUI`). LiUI ist noch nicht öffentlich.

```sh
./gradlew assembleRelease
```

## Lizenz

GNU General Public License, Version 3 ([LICENSE](LICENSE)). Fremde Bestandteile und ihre Lizenzen stehen in [NOTICE](NOTICE).

---

LiCam ist ein privates, nichtkommerzielles Projekt von LiSoftware und steht in keiner Verbindung zu Apple Inc. oder Google.
Genannte Namen gehören ihren Inhabern. Es werden keine Grafiken oder Schriften von Apple mitgeliefert.
Alle Bilder zeigen erfundene Beispieldaten.
