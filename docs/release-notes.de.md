# BlindExplorer Versionshinweise

Versionen vor 0.13.0 stehen in den englischen Versionshinweisen, release-notes.md.

## Version 0.16.15

- Die Routenführung kann eine eigene Stimme und Lautstärke haben: Stimme für die Routenführung und Lautstärke der Routenführung, auf der Seite Sprachausgabe. Hinweise haben jetzt außerdem immer Vorrang. Die Live-Erkundung unterbricht nie einen. Danke an Ravi.
- Öffentliche Verkehrsmittel sagen jetzt klar, wenn es in deiner Gegend keine Fahrten gibt, statt „der Verkehrsdienst hat nicht geantwortet“. Die Anfrage wird außerdem zuerst einfacher noch einmal versucht. Danke an Ravi.
- Du kannst Orte aus anderen Karten-Apps hinzufügen. Wähl in Google Maps, Apple Maps, OsmAnd oder Organic Maps Teilen und dann BlindExplorer. Der Ort öffnet sich in Zu Favoriten hinzufügen mit seinem Namen. Danke an Sebahittin.
- Die Suche auf dem Tab Wohin zeigt deine Favoriten zuerst, also findet Zuhause das Zuhause, das du gespeichert hast.
- Entfernungen starten jetzt so, wie man sie dort angibt, wo du bist: Meter und Kilometer außerhalb der USA und des Vereinigten Königreichs. Danke an Pranav.
- Sag report a problem zur Sprachsteuerung, um Ein Kartenproblem melden zu öffnen. Danke an Ravi.
- Die Play-Store-Version hat oben auf dem Tab Einstellungen und Hilfe die Schaltfläche Im Play Store nach Updates suchen.

## Version 0.16.14

- In der Kartenverwaltung hat ein Land mit mehreren Karten jetzt oben in seiner Liste eine Taste Alle herunterladen, wie Alle 6 Karten für Indien herunterladen. Danke an Pranav.

## Version 0.16.13

- Bei Ankunft einen Anruf anbieten bei hat eine neue Wahl, Jedes Mal fragen. Sie bietet an, was du von Aira und Be My Eyes installiert hast, und du wählst bei der Ankunft.
- Der Schalter zum automatischen Öffnen nennt jetzt die App, wie Be My Eyes bei Ankunft automatisch öffnen. Er erscheint nur, wenn du eine App gewählt hast, nicht bei Jedes Mal fragen oder Aus.
- Kreuzungen zu Fuß hat jetzt auch Nur die Querstraße, genau wie Kreuzungen im Fahrzeug.
- Die Bedienungsanleitung sagt jetzt, dass sie im Tab Einstellungen und Hilfe unter der Überschrift Hilfe ist.

## Version 0.16.12

- Einstellungen mit mehreren Möglichkeiten funktionieren jetzt wie bei SandFly: Wähl eine, und BlindExplorer übernimmt sie sofort und geht zurück zur Seite. Du brauchst Nach oben oder die Zurück-Geste nicht mehr. Schalter bleiben, wo sie sind.
- Kreuzungen können jetzt sagen, wohin jede Straße geht. Bei Ausführlich, der neuen Startwahl, hörst du die Art der Kreuzung, die Straße, auf der du bist, dann jede andere Straße im Uhrzeigersinn von vorne. Zum Beispiel: "3-Wege-Kreuzung. Hauptstraße, mit Ulmenweg vorne und Eichenallee rechts."
- Zu Fuß und im Fahrzeug haben jetzt ganz getrennte Einstellungen für Kreuzungen: Kreuzungen zu Fuß und Kreuzungen im Fahrzeug. Kreuzungen im Fahrzeug hat außerdem Nur die Querstraße, die Fahrzeug-Ansage von vor 0.16.10, wie "Eichenallee." Die Einstellung Querstraßen im Fahrzeug aus 0.16.10 ist weg.
- Jedes hat auch einen eigenen Entfernungsschalter, Entfernung zu Kreuzungen zu Fuß sagen und Entfernung zu Kreuzungen im Fahrzeug sagen. Sie fügen wie früher hinzu, wie weit jede Kreuzung weg ist und in welcher Richtung, wie "30 Meter, vorne". Beide sind am Anfang aus.

## Version 0.16.11

- Der Wechsel zurück in den Fußgängermodus nach einer Bus- oder Autofahrt nutzt jetzt den Bewegungssensor des Telefons. BlindExplorer fragt daher nicht mehr nach der Berechtigung für körperliche Aktivität.

## Version 0.16.10

- Im Fahrzeug sagen Querstraßen jetzt, auf welcher Seite sie liegen, wie "Eichenallee, links", oder "kreuzt", wenn die Straße auf beiden Seiten abgeht. Eine neue Einstellung, Querstraßen im Fahrzeug, wählt, wie viel gesagt wird. Ausführlich sagt zuerst auch die Straße, auf der du bist. Danke an Saqib.
- Wenn du aus dem Bus oder Auto steigst, wechselt BlindExplorer jetzt nach etwa 30 Sekunden in den Fußgängermodus, sobald der Schrittzähler des Telefons merkt, dass du gehst, statt zwei Minuten zu warten. Android fragt dafür einmal nach der Berechtigung für körperliche Aktivität. Danke an Saqib.

## Version 0.16.9

- Beim Hinzufügen eines Favoriten wird jetzt zuerst nach dem Namen gefragt: Ein Fenster öffnet sich mit der Tastatur und dem vorgeschlagenen Namen, eingetragen und markiert, sodass du einfach darüber tippen oder diktieren kannst. Text löschen steht direkt neben dem Feld, dann Abbrechen und Speichern. Das Umbenennen eines Favoriten funktioniert genauso.
- Behoben: Bei eingeschalteten BlindExplorer-Kartengesten reagierte das Telefon manchmal nicht mehr auf Berührungen, obwohl der Screenreader weiter sprach. Die Kartengesten nehmen Berührungen jetzt nur noch an, solange BlindExplorer im Vordergrund und der Bildschirm an ist.
- Pause zu drücken sagt nicht mehr manchmal stattdessen Fortgesetzt. Danke an Ravi für die Meldung.
- In Ein Kartenproblem melden schließt Fertig auf der Tastatur sie jetzt, sodass Meldung senden und Abbrechen leicht zu erreichen sind. Die Erklärung steht jetzt zuerst, und das Feld für Details zuletzt, direkt über den Tasten.
- Die Bedienungsanleitung ist im Stil der Anleitungen von HumanWare neu geschrieben, mit nummerierten Kapiteln und Abschnitten, Schritt-für-Schritt-Anleitungen, Kapiteln zu Fehlerbehebung, Sicherheit und Datenschutz, und einfacheren Worten.

## Version 0.16.8

- Routen von einer Karte in eine andere, etwa von New Hampshire nach Maine, lassen sich jetzt offline berechnen, wenn du beide Karten hast. BlindExplorer verbindet die beiden Karten dort, wo eine Straße von einer in die andere führt.
- Wenn du eine Route über zwei Karten startest, fragt BlindExplorer, ob sie online, am genauesten, oder offline, ohne Internet, berechnet werden soll. Um einmal für alle Strecken zu wählen, geh zu Einstellungen und Hilfe, Routen von einer Karte in eine andere. Danke an Douglas für die Idee.

## Version 0.16.7

- Routen von einer Karte in eine andere, etwa von New Hampshire nach Maine, funktionieren jetzt. Vorher schlugen sie fehl. Diese Routen werden online berechnet und brauchen eine Internetverbindung.

## Version 0.16.6

- Wenn du BlindExplorer ohne Karten öffnest, ermittelt es deinen Standort und fragt, ob es die Karte dafür herunterladen soll. Wähle Ja, und der Download beginnt.
- Offline-Karten heißt jetzt Kartenverwaltung und ist die erste Taste im Tab Einstellungen und Hilfe.
- Du kannst mehrere Karten gleichzeitig herunterladen, und der Fortschritt jeder Karte steht unter deinen Karten.
- Die Suche findet Straßennamen, die so geschrieben sind, wie sie klingen.
- Wenn auf deinen Karten nichts passt, sucht BlindExplorer online. Liegt es auf einer Karte, die du nicht hast, sagt es, auf welcher, und bietet an, sie herunterzuladen.
- Die Suche findet jetzt auch etwas, wenn deine Eingabe ein Leerzeichen zu viel hat.
- Die automatische Fortbewegungsart erkennt jetzt nach etwa 20 Sekunden mit Fahrtempo, dass du im Fahrzeug bist, auch auf Straßen mit Ampeln und Stoppschildern, und sagt beim Wechsel Motorisierter Modus oder Fußgängermodus.

## Version 0.16.5

- Interne Änderungen und Fehlerbehebungen.

## Version 0.16.4

- Interne Änderungen und Fehlerbehebungen.

## Version 0.16.3

- Adressen werden in dem Ort gefunden, an den ihre Post geht, auch außerhalb seiner Grenzen. Ein nicht kartiertes Haus wird jetzt gefunden, auch wenn es dieselbe Adresse in einem anderen Ort gibt.

## Version 0.16.2

- Die Suche findet Orte und Adressen mit dem Ort am Ende, ohne in oder Komma, etwa Rewe Schwabing. Bundesland, Postleitzahl oder Land am Ende werden ignoriert, und ein Ort allein bringt dich zu seiner Mitte.
- In den USA werden Adressen in Straßen ohne kartierte Häuser jetzt über die Hausnummernbereiche des Census Bureau gefunden.

## Version 0.16.1

- Behoben: In jeder Sprache außer Englisch ließ sich die Kartenliste nicht laden, und Karten konnten nicht heruntergeladen oder aktualisiert werden. Danke an Shinji für die Meldung.
- Neue Einstellung: Orte, an denen du vorbeikommst, ansagen im Umkreis von, unter Ansagen und Ausführlichkeit: 15, 25, 50 oder 100 Meter.
- Neue Auswahl bei Entfernungen: Meter und Meilen.

## Version 0.16.0

- BlindExplorer spricht jetzt Türkisch. Es folgt der Sprache deines Telefons, oder wähle Türkçe unter Einstellungen und Hilfe, Sprachausgabe, Sprache.
- Eine neue Karte für die Türkei, für das ganze Land, mit türkischen Straßen- und Ortsnamen.
- In der Türkei werden Adressen mit der Straße zuerst gesagt, etwa Atatürk Caddesi 12.
- Die Sprachsteuerung versteht weiterhin nur Englisch.

## Version 0.15.0

- BlindExplorer spricht jetzt Deutsch. Es folgt der Sprache deines Telefons, oder wähle Deutsch unter Einstellungen und Hilfe, Sprachausgabe, Sprache. Bildschirme, alles, was BlindExplorer sagt, Routenanweisungen sowie Bedienungsanleitung und Versionshinweise sind auf Deutsch.
- Neue Karten für Deutschland, eine für jedes der 16 Bundesländer, mit deutschen Straßen- und Ortsnamen.
- In Deutschland werden Adressen auf deutsche Art gesagt, die Straße zuerst, etwa Leopoldstraße 12, und du kannst sie auch so suchen.
- Die Sprachsteuerung versteht weiterhin nur Englisch.

## Version 0.14.2

- Neue Einstellung: Nur Orte an der Straße ansagen, auf der du bist, unter Ansagen und Ausführlichkeit bei Orte, an denen du vorbeikommst. Orte um die Ecke oder in der Nachbarstraße werden nicht genannt. Dein Ziel wird während der Führung weiterhin angesagt. Danke an Janina.

## Version 0.14.1

- Autobahnausfahrten: Im Fahrzeug bei Autobahngeschwindigkeit werden die Ausfahrten auf deiner Straßenseite etwa 800 Meter vorher angesagt und noch einmal kurz davor. Es gibt einen Schalter Autobahnausfahrten bei den anderen Ansagen. Ausfahrten kommen mit Karten ab Ende Dezember 2026. Danke an Douglas.
- Routenanweisungen an einer Autobahnausfahrt nennen ihre Nummer und wohin sie führt.
- Sprachsteuerung: Wähle auf der Seite Sprachsteuerung unter Bluetooth-Mikrofon, welches Bluetooth-Mikrofon sie verwendet, etwa deine Brille. Dann verwendet sie nie das Mikrofon deines Autos, das alle im Auto hört.

## Version 0.14.0

- Öffnungszeiten, Telefonnummern und Websites von Geschäften aus der Offline-Karte, ohne Empfang und ohne Begrenzung.
- Orte in Suchergebnissen, Orte in der Nähe und Favoriten sagen, ob sie geöffnet sind, etwa Jetzt geöffnet, schließt um 21:00, oder Geschlossen, öffnet morgen um 07:00.
- Neue Aktionen für Orte: Öffnungszeiten listet die Zeiten jedes Tages; Anrufen öffnet deine Telefon-App mit eingetragener Nummer; Website öffnen öffnet die Seite des Geschäfts.
- Jede davon ist auch eine Screenreader-Aktion: bei Orten in Listen, beim Ziel oben auf dem Tab Aktive Route und in der Kartenerkundung beim Ort, auf dem du bist.
- Die Suche sucht in allen Karten, die du heruntergeladen hast, nicht nur in der, in der du bist. Füge einen Ort hinzu, um dort zu suchen, etwa Rewe in Schwabing.
- Im Fahrzeug werden Querstraßen etwas früher angesagt, etwa 6 Sekunden vorher, damit sie auch bei Autobahngeschwindigkeit rechtzeitig kommen.
- Filialen von Ketten, die in der Karte fehlen, werden aus deren eigenen Filialsuchen ergänzt.

## Version 0.13.0

- BlindExplorer spricht jetzt Spanisch, Arabisch und Japanisch sowie Englisch. Es folgt der Sprache deines Telefons.
- Die Sprachsteuerung versteht weiterhin nur Englisch, egal auf welche Sprache BlindExplorer eingestellt ist. Ihre Antworten werden in deiner Sprache gesprochen.
- Eine neue Karte für Panama, mit Straßen und Orten auf Spanisch.
