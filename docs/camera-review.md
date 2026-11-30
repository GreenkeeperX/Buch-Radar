# Kamera-Review (Stand d857f11, 30.11.2026)

Ein Team aus fünf Rollen hat den Kameramodus geprüft: CameraX/Performance,
Erkennung (OCR/Barcode), Bedienung für Ältere, Architektur/Test sowie Datenschutz/Robustheit.
Grundlage sind der Code und Messungen am Pixel 9a. Verwendet wurden öffentliche Fixtures
aus `tools/recognition` und lokale Fotos; aufgeführt sind nur Aggregate.

## Drei wichtigste Ursachen

1. **ISBN war Nebensache im Live-Takt.** Bis einschließlich 46eee94 hat jedes Kamerabild
   Barcode, Volltext-OCR, zwei gedrehte OCR-Durchgänge, Regal- und Stabilitätslogik
   durchlaufen. Das kostete 0,8–2,2 s pro Bild. In dieser Zeit wurde kein neues Bild auf
   Barcode oder ISBN geprüft. Eine gedruckte ISBN kam nur über den langsamen Textweg
   (ruhiges Bild, Text stabil, dann Suche).
2. **Mehrere ISBN-Kandidaten bedeuten „keine ISBN“.** `singleOrNull()` und
   `unambiguousIsbn` verwerfen Mehrdeutigkeiten, danach folgt eine Titelsuche über den
   Impressumstext. Mehrdeutig wird es oft künstlich:
   - Die ISBN-10-Regel erlaubt Leerzeichen zwischen allen Ziffern. Druckzahlenleisten wie
     `9 8 7 6 5 4 3 2 1  2020` ergeben in etwa 10 % eine prüfsummengültige Schein-ISBN.
   - Ein QR-Code mit zehnstelliger ID kann ebenfalls zur Schein-ISBN werden.
3. **Live-Text als Bedienkonzept.** Ruhig halten, Wackeln setzt zurück, und der Text
   ändert sich kurz vor dem Tippen. Hinzu kommen ein Panel, dessen Inhalt das Layout
   verschiebt, eine kleinere Vorschau sowie ein Regal-Kriterium, das schon bei wenigen
   senkrechten Fehllesungen anschlägt (auch bei Impressumsseiten).

## Messwerte (Pixel 9a)

| Messung | vorher (46eee94) | nachher (d857f11, WIP) |
|---|---|---|
| Rechenzeit pro Live-Bild (6 öffentliche Fixtures) | 0,8–2,2 s | 0,3–0,9 s |
| EAN-13 aus Standbild | – | 65–250 ms |
| Einzelbuch-Foto (OCR 0/90/270) | – | 2,0–3,1 s |
| Regalfoto mit 22 Rücken | – | ca. 22 s |
| Foto mit zwei ISBNs | Textsuche | Textsuche (offen, Befund E1) |

## Befunde nach Schweregrad

Zusammengeführt, Doppelungen aufgelöst. Jede Zeile nennt die Rolle(n) und, wo vorhanden,
die Stelle im Code.

**Hoch**

- **A1 Bitmap wird recycelt, während ML Kit sie noch liest.** Betroffen sind „Nochmal“,
  Schließen, Live-ISBN und Drehen während der Fotoauswertung. Das kann zu Abstürzen führen.
  Rollen: Architektur, CameraX.
- **A2 Decode und Drehung des Fotos laufen auf dem Main-Thread**, ebenso `coverCopy`.
  Das kostet bis zu etwa 40 MB Spitze und lässt die Oberfläche ruckeln. Rollen: CameraX, Datenschutz.
- **E1 Mehrere ISBNs führen zur Textsuche.** Sie sollten eine eigene Auswahl bekommen.
  Rolle: Erkennung.
- **E2 Schein-ISBN-10 aus Zahlenleisten und QR-IDs.** Rolle: Erkennung.
- **E3 Keine Rangfolge unter den Kandidaten.** Gewünscht ist: Barcode vor ISBN mit Label,
  dann 978/979, dann ISBN-10 ohne Label. Rolle: Erkennung.
- **C1 Kein Zoom und keine Kamerasteuerung.** Kleine ISBNs haben auf 1920 px oft weniger
  als 16 px Zeichenhöhe. Abhilfe: ZoomSuggestion bzw. 2×. Rolle: CameraX.
- **U1 Vorschau zu klein oder springend.** FIT_CENTER und das Panel mit bis zu 45 % Höhe
  verkleinern sie, das Foto ist anders ausgerichtet als die Live-Vorschau. Rolle: UX.
- **U2 Wackeln setzt die gedruckte ISBN zurück.** Besser wäre „2 aus 3“ bzw. ein
  Zeitfenster. Rollen: UX, CameraX, Erkennung.

**Mittel**

- C2: Kein Tap-to-Focus und kein Fokus vor der Aufnahme.
- C3: Drei OCR-Durchgänge auch im Buch-Modus; das Regal-Budget ist zu hoch.
- U3: Suchknöpfe nur 40 dp statt 48 dp; ausgegraute Knöpfe im Live-Zustand.
- U4: Kein Rahmen um die erkannte ISBN und kein Fortschritt während der Auswertung.
- U5: Bei 200 % scrollt die Moduswahl weg, Hinweise werden abgeschnitten.
- U6: Der Auslöser verdeckt den unteren Bildrand.
- U7: TalkBack bekommt keine Live-Region.
- E4: QR wird ohne Einschränkung ausgewertet; EAN sollte Vorrang vor QR haben.
- E5: Gedruckte ISBN wird nur aufrecht gelesen.
- E6: Impressum wird als Regal eingestuft.
- E7: Zwei Cover werden zu einem einzigen Text zusammengeführt.
- D1: OCR läuft dauerhaft; das kostet Akku und erzeugt Wärme.
- D2: Ein OutOfMemoryError wird nicht abgefangen.
- D3: Live wird jede gültige ISBN-10 auch ohne Label übernommen.

**Niedrig**

- Toter Code (alte Stabilitätslogik).
- `ScannerLifecycleTest` ist veraltet.
- Taschenlampe fehlt.
- Detektoren werden vor dem Join geschlossen.
- Die Bedeutung des Kommentars zur Cover-Schwelle ist unklar.

## Zielbild

1. Live sucht die Kamera nur nach einer ISBN, im ganzen Bild und in jedem Modus:
   - EAN-13 hat Vorrang vor QR.
   - Eine gedruckte ISBN wird erkannt, wenn sie in 2 von 3 Bildern auftaucht.
   - Kandidaten werden nach der Rangfolge aus E3 gewählt.
   - Ein Rahmen markiert die Fundstelle, die Übernahme wird mit Vibration bestätigt.
2. Text, Cover und Regal kommen aus einem eingefrorenen Foto. Es wird per Auslöser aufgenommen,
   vorher wird fokussiert, und Live-Vorschau und Foto sind gleich ausgerichtet. Das
   Ergebnis ändert sich danach nicht mehr; „Nochmal“ verwirft es.
3. Auto ist der Standard und entscheidet auf dem Foto:
   - Mehrere ISBNs führen zu einer Auswahl.
   - Eine Buchseite oder ein Impressum gilt nie als Regal.
   - Regal nur bei überwiegend senkrechtem Text in mehreren schmalen Spalten.
   - Buch und Regal bleiben als Übersteuerung verfügbar.
4. Das Layout bleibt fest:
   - Vorschau in voller Breite, 3:4, oben ausgerichtet.
   - Auslöser in einem eigenen Streifen.
   - Knopfreihe mit 48 dp.
   - Moduswahl immer sichtbar, auch bei 200 %.
5. Robustheit:
   - Ein Besitzer für jedes Bild.
   - Rechenarbeit nicht auf dem Main-Thread.
   - OCR gedrosselt und mit Pausen.
   - Messbar über einen Benchmark ohne private Daten.

## Plan in kleinen Schritten

| # | Schritt | Wirkung | Messkriterium | Risiko |
|---|---|---|---|---|
| 1 | Bildbesitz (Lease/Join), Decode und `coverCopy` von Main nehmen, „Nochmal“ während der Auswertung sperren, OOM abfangen | Keine Abstürze, flüssige Oberfläche | Monkey-Test Auslöser/Nochmal/Schließen/Drehen ohne Fehler; keine „Skipped frames“ beim Auslösen | gering |
| 2 | ISBN-Kandidaten: engere ISBN-10-Regel, Rangfolge, EAN vor QR, QR nur mit 978/979 oder `isbn=`, Mehrfachauswahl statt Textsuche | Keine Fehlsuchen | JVM-Tests (Zahlenleisten, Telefonnummern, QR-URLs, zwei Ausgaben); Fixture mit zwei ISBNs ergibt Auswahl | mittel |
| 3 | Live-Gate „2 aus 3“ mit Reset je Generation; gedruckte ISBN in allen Drehungen auf dem Foto; Live nur 978/979 oder mit Label | Schnellere ISBN, weniger Fehlauslösungen | Zeit von erster Sichtung bis Übernahme; 0 Fehlauslösungen im Negativ-Set | gering |
| 4 | `Camera` behalten: ZoomSuggestion (≤ 3×), 2×-Taste, Tap-to-Focus, Fokus vor der Aufnahme | Kleine ISBNs lesbar | Trefferquote und Zeit an Impressum-Testbildern bei 1× gegenüber 2× | mittel |
| 5 | Layout: Vorschau 3:4 in voller Breite oben, Foto gleich ausgerichtet, Auslöser-Streifen, 48 dp, Moduswahl fest, kurze Hinweise, Live-Region, Rahmen und Fortschritt | Ruhige Bedienung | Screenshots bei 1,0/2,0; Pixel-Vergleich Vorschau und Foto; Audit mit Foto-Zuständen | gering |
| 6 | Auto-Entscheidung auf dem Foto: Buchseite nie Regal, Senkrecht-Anteil, Buch-Modus nur 0°-OCR, Regal-Budget kürzer | Schneller, weniger Fehleinstufungen | `PhotoReadingBenchmarkTest`: Buch < 1,5 s, Regal ≤ 12 s, richtige Einstufung der Fixtures | mittel |
| 7 | Aufteilung in Controller, Gate und `classifyPhoto` mit Unit-Tests; Lifecycle-Test erneuern; OCR drosseln und pausieren | Wartbar, akkuschonend | Neue Unit-Tests grün; Lifecycle-Test mit Schließen und Drehen während der Analyse | mittel |

Übernommen wird nur, was Cover- und Schrifttest nicht verschlechtert.

## Umsetzung und Messwerte (Schritte 1–7)

| Messung (Pixel 9a) | vorher | nachher |
|---|---|---|
| Rechenzeit pro Live-Bild | 0,8–2,2 s | 0,3–0,9 s (nach 90 s bzw. bei Wärme 1 Bild/s) |
| Barcode aus Foto | – | 67–248 ms |
| Foto mit zwei ISBNs | Textsuche | Auswahl „Welche Ausgabe?“ nach ca. 130 ms |
| Kleine gedruckte ISBN, synthetisches Impressum, kleinste Schriftgröße | 2/4 (1×) | 4/4 (2×) |
| Cover-Foto (Text) | 2,0–3,1 s | 3,0–3,5 s (Automatik, alle Drehungen) |
| Regalfoto, Referenzregal | 22 Rücken in 22 s | 21 Rücken in 16–19 s (Ursache der Abweichung offen) |
| Vorschau bei 200 % Schrift | 851 px breit | volle Breite, etwa 40 % mehr Fläche |

Noch offen:
- Rahmen um die erkannte ISBN im Live-Bild.
- Aufteilung in `ScannerController` und Kamera-Anbindung; bisher sind `LiveIsbnGate` und `PhotoClassifier` herausgelöst und getestet.
- Audit-Abbruch bei 200 % Schrift im Suchteil der Liste.
