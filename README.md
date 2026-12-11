<p align="center">
  <img src="docs/icon.png" width="112" alt="App-Symbol von Fr-De Vokabeln">
</p>

<h1 align="center">Fr-De Vokabeln</h1>

<p align="center">
  <b>Französisch-Vokabeln aus eigenen Excel-Listen lernen – mit toleranter Prüfung deutscher Antworten.</b><br>
  Excel-Import · Automatische Übersetzungen · Tippfehler- und Synonym-Erkennung · Spracheingabe
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-blue"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84">
  <a href="../../releases/latest"><img alt="Version 5.0" src="https://img.shields.io/badge/Version-5.0-success"></a>
  <img alt="Internet optional (DeepL, MyMemory)" src="https://img.shields.io/badge/Internet-optional%20(DeepL%2C%20MyMemory)-lightgrey">
</p>

---

Vokabeltrainer Französisch → Deutsch für Android. Du liest deine eigenen Vokabellisten aus Excel ein, die App
sucht die deutschen Übersetzungen selbst und fragt eine Vokabel nach der anderen ab. Dabei erkennt sie die vielen
Arten, eine deutsche Antwort zu schreiben: andere Wortstellung, andere Wortformen, Synonyme und kleine Tippfehler.
Auf dem Handy heißt die App **„Fr Vokabeln“**.

**Download:** Die APK liegt auf der [Releases-Seite](../../releases/latest). Benötigt Android 8.0 oder neuer.

<p align="center">
  <img src="docs/screenshots/1_abfrage.png" width="180" alt="Abfrage einer Vokabel">
  <img src="docs/screenshots/2_ergebnis.png" width="180" alt="Richtige Antwort mit Rechtschreibhinweis">
  <img src="docs/screenshots/3_falsch.png" width="180" alt="Falsche Antwort mit bester Übersetzung und Varianten">
  <img src="docs/screenshots/4_vokabelliste.png" width="180" alt="Vokabelliste mit Lernstand">
  <img src="docs/screenshots/5_einstellungen.png" width="180" alt="Einstellungen">
</p>

## Funktionen

- **Einlesen** von `.xlsx`, `.csv`, `.tsv` oder `.txt`: eine Datei, mehrere Dateien oder ein ganzer Ordner (auf Wunsch
  mit Unterordnern). Einlesen **ergänzt** immer – vorhandene Vokabeln und ihr Lernstand bleiben, Doppelte werden übersprungen.
- **Excel-Format:** Spalte A = Französisch, Spalte B = beste deutsche Übersetzung (optional), Spalten C ff. = weitere
  Übersetzungen (eine Zelle darf mehrere enthalten, getrennt mit `;`). Eine Kopfzeile wird erkannt. Eine Datei nur mit
  Spalte A geht auch.
- **Automatische Übersetzungen** im Hintergrund (Fortschritt in der Benachrichtigung), in dieser Reihenfolge:
  1. optionale, selbst geschriebene Liste `app/src/main/assets/curated.json` (nicht enthalten),
  2. **DeepL** (online, mit eigenem kostenlosem oder Pro-API-Schlüssel; Sammelanfragen zu je 50),
  3. nur wenn DeepL scheitert: das **eingebaute Offline-Wörterbuch**, optional **MyMemory** (online) und
     **Google ML Kit** (offline nach einmaligem Modell-Download).
- **Abfrage:** eine französische Vokabel nach der anderen, du tippst (oder sprichst) die deutsche Übersetzung.
  Nach 3 richtigen Antworten (einstellbar) gilt sie als gelernt und kommt in den Verlauf. Falsche kommen bald wieder,
  richtige später.
- **Tolerante Prüfung:**
  - Schablonen in Übersetzungen: `{a|b}` = Alternative, `(x)` = optional,
  - Artikel und Wortstellung egal, Platzhalter (`etwas`, `jdm.`, `+ Adjektiv`) nehmen ein beliebiges Wort auf,
  - Wortformen (CISTEM-Stemmer) und Synonyme (OpenThesaurus),
  - Tippfehler werden mit Hinweis akzeptiert – aber nur, wenn dabei kein anderes echtes deutsches Wort entsteht,
  - Hinweise zu Rechtschreibung, Umlaut/ß, Groß-/Kleinschreibung und Getrennt-/Zusammenschreibung,
  - **Schlüsselwörter:** einzelne Wörter einer Übersetzung als `[Wort]` markieren; enthält die Antwort alle markierten
    Wörter, ist sie richtig,
  - **„Doch richtig“** speichert deine Antwort als neue gültige Variante.
- **Bearbeiten und Löschen** von Vokabeln, Übersetzungen und Schlüsselwörtern; gelöschte Vokabeln werden nicht erneut
  eingelesen (in der Vokabelliste wiederherstellbar).
- **Spracheingabe** auf Deutsch (Spracherkenner von Android, mehrere Erkennungsvorschläge werden geprüft).
- **Ausgabe:** je eingelesener Datei `<Name>_DE.xlsx` im Einlese-Format; der ganze Lernstand als
  `FrVokabeln_Lernstand_<Datum>.xlsx`. Ausgabeordner wählbar, sonst `Download/Fr Vokabeln`.
- **Hintergrund:** Einlesen und Übersetzen laufen im Hintergrund weiter; auf Wunsch Abfrage per Benachrichtigung mit
  Antwortfeld.
- **Debug-Protokoll** je Nutzung als `.txt` (Menü ⋮ → Debug-Protokoll: ansehen, teilen, speichern, kopieren). Der
  DeepL-Schlüssel erscheint darin nur gekürzt.
- Oberfläche in **11 Sprachen** (Standard Deutsch, in den Einstellungen änderbar), Knöpfe zum **Zurücksetzen** und
  **Beenden**, französische Sprachausgabe.

## Berechtigungen

| Berechtigung | Wofür |
|---|---|
| Internet, Netzwerkstatus | DeepL, MyMemory, einmaliger Download des ML-Kit-Modells (alles optional) |
| Mikrofon | Spracheingabe (nur nach Antippen des Mikrofons) |
| Benachrichtigungen, Vordergrunddienst | Fortschritt beim Einlesen/Übersetzen, optionale Abfrage per Benachrichtigung |
| Zugriff auf alle Dateien (optional) | Ausgabe direkt neben einzeln gewählten Dateien speichern |

Der DeepL-Schlüssel liegt nur in den privaten Einstellungen der App.

## Selbst bauen

Voraussetzungen: JDK 17 oder neuer, Android SDK 35 (Build-Tools 35), `local.properties` mit `sdk.dir=…`.

```
./gradlew assembleGithubRelease        # APK: app/build/outputs/apk/github/release/
./gradlew testGithubReleaseUnitTest    # Unit- und Robolectric-Tests (u. a. DeepL gegen einen lokalen Schein-Server)
./gradlew testGithubReleaseUnitTest -PreadmeScreenshots=true   # Bildschirmfotos nach app/build/readme-screens/
python3 tools/strings_i18n.py          # strings.xml aller 11 Sprachen neu erzeugen
```

Ohne `signing/github.properties` entsteht eine unsignierte Release-APK.

## Eingebautes Wörterbuch

Das Wörterbuch liegt gepackt und in Teilen zu je 5 MB unter `app/src/main/dictdata/` (`dict.db.gz.00`, `.01`, …),
weil GitHub so große Einzeldateien über die Web-Schnittstelle nicht annimmt. Beim Bauen setzt Gradle (Aufgabe
`unpackDict`) die Teile automatisch wieder zu `assets/dict.db` zusammen.

| Datei | Inhalt |
|---|---|
| `dict.db` (88 MB entpackt, gepackt ≈ 30 MB) | 96 823 französische Einträge, 165 760 Übersetzungen, 937 429 deutsche Wortformen, 47 955 Synonymgruppen |

Quellen: Wiktionary (deutsche und französische Ausgabe, über kaikki.org, CC BY-SA), FreeDict fra-deu / deu-fra (GPL),
OpenThesaurus (LGPL). Neu bauen mit `python3 tools/build_dict.py <Datenordner> dict.db`, dann packen mit
`python3 tools/pack_dict.py dict.db` und die ausgegebene Größe in `assets/dict.size` eintragen.

## Projektaufbau

- `core/` – Normalisierung, Schablonen, Schlüsselwörter, Textalgorithmen, Antwortprüfung (reines Kotlin)
- `data/` – Vokabel-Datenbank, Wörterbuch, DeepL, Übersetzer, Import, Excel/CSV lesen und schreiben, Export, Abfrage
- `io/` – Einstellungen, Debug-Protokoll
- `ui/` – Bildschirme, Bearbeiten, Schlüsselwort-Dialog, Spracheingabe
- `service/` – Hintergrunddienst, Abfrage per Benachrichtigung
- `tools/` – Generatoren für Texte und Wörterbuch

## Lizenz

Der Quellcode steht unter der **GNU General Public License v3.0** (siehe [`LICENSE`](LICENSE)). Das eingebaute Wörterbuch
`dict.db` ist aus Wiktionary (CC BY-SA), FreeDict (GPL) und OpenThesaurus (LGPL) zusammengestellt; diese Lizenzen sind
mit der GPL v3 vereinbar, die Namensnennung der Quellen steht oben. Verwendete Bibliotheken (AndroidX, Material
Components, Kotlin, Google ML Kit) behalten ihre eigenen Lizenzen bzw. Nutzungsbedingungen. DeepL und MyMemory sind
externe Dienste mit eigenen Bedingungen.
