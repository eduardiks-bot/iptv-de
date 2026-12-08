# IPTV DE

Android-App für Handy und Android TV, die aus einem Xtream-Codes-Zugang **nur die deutschen Inhalte** zeigt:

| Bereich | Standard-Filter (Kategorie-Name enthält …) |
|---|---|
| Live-Sender | `EU | Germany` |
| Filme | `[DE]` |
| Serien | `[GE]` |

Die Filter lassen sich in der App unter ⚙ ändern (mehrere Begriffe mit Komma, Groß-/Kleinschreibung und Leerzeichen egal).

## Funktionen
- Live TV, Filme, Serien (mit Staffeln und Folgen, nächste Folge startet automatisch)
- Favoriten: **lange auf OK drücken** (Fernbedienung) bzw. **lange tippen** (Handy)
- Suche im jeweiligen Bereich
- Im Live-Player: **Hoch/Runter** oder **Kanal +/−** schaltet den Sender um
- M3U-Link einfügen → Server, Benutzername und Passwort werden automatisch übernommen
- Es werden nur die deutschen Kategorien vom Server geladen (schnell, wenig Speicher)

## APK mit GitHub bauen lassen
1. Auf github.com ein neues Repository anlegen (z. B. `iptv-de`).
2. Alle Dateien aus diesem Ordner hochladen („Add file → Upload files“, Ordner per Drag & Drop hineinziehen).
   **Wichtig:** Der Ordner `.github` muss mit hochgeladen werden.
3. Unter **Actions** läuft automatisch „APK bauen“ (ca. 5 Minuten).
4. Fertige APK:
   - im Actions-Lauf unten bei „Artifacts“, oder
   - unter **Releases → Neueste Version → IPTV-DE.apk**
   - Bei öffentlichem Repository fester Link:
     `https://github.com/DEIN-NAME/iptv-de/releases/download/latest/IPTV-DE.apk`

## Auf Android TV installieren
1. Im Play Store die App **Downloader** (von AFTVnews) installieren.
2. In den TV-Einstellungen „Unbekannte Apps installieren“ für Downloader erlauben.
3. In Downloader den Release-Link eingeben → installieren.

Updates: Code ändern und hochladen → neue APK → einfach über die alte installieren (gleicher Signaturschlüssel).

> Zugangsdaten stehen **nicht** im Code – sie werden nur in der App auf dem Gerät gespeichert.
