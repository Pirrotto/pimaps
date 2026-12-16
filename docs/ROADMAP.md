# PiMaps · Piano di sviluppo

Specifica 1.0 · 14 dicembre 2026

Le fasi riguardano la nuova base indipendente. Le funzionalità del progetto precedente costituiscono riferimenti per il collaudo. Ogni intervento richiede l'approvazione prevista in [AGENTS.md](../AGENTS.md).

## 0 · Analisi e progettazione

- [x] Esaminare il lavoro precedente e le principali dipendenze da CoMaps.
- [x] Analizzare i requisiti funzionali senza importare codice da altri navigatori.
- [x] Confrontare preliminarmente i motori di routing.
- [x] Svolgere una prima ricerca di fonti gratuite di traffico e pacchetti offline.
- [x] Presentare le specifiche e ottenere l'approvazione per creare la base locale e i dieci documenti.
- [ ] Convalidare tecnologie, licenze, download diretti, ricerca offline e disponibilità dei dati per territorio.

## 1 · Base indipendente

- [x] Preparare uno spazio di lavoro locale separato per pimaps-next.
- [ ] Creare la base applicativa Kotlin e Compose tenendo conto di Android Auto.
- [ ] Provare MapLibre, visualizzare la mappa e verificare la posizione GPS.
- [ ] Compilare e collaudare il primo APK.

## 2 · Cartografia e ricerca

- [ ] Definire stile PiMaps, tema giorno e notte e accessibilità.
- [ ] Implementare ricerca indirizzi e punti di interesse, Casa, Lavoro e preferiti.
- [ ] Verificare download, aggiornamento e utilizzo offline delle aree selezionate.

## 3 · Navigazione

- [ ] Calcolare e confrontare percorsi e alternative sul dispositivo.
- [ ] Generare manovre e voce, provare il ricalcolo e gli svincoli complessi.
- [ ] Collaudare gallerie, ripresa del GPS, soste e riconoscimento dell'arrivo.

## 4 · Traffico

- [ ] Integrare le sole fonti autorizzate. Documentare copertura e lacune.
- [ ] Visualizzare congestioni, incidenti, cantieri e chiusure.
- [ ] Verificare conflitti, dati obsoleti, duplicati e perdita del servizio.
- [ ] Misurare l'errore di arrivo e il beneficio delle deviazioni proposte.

## 5 · Android Auto

- [ ] Verificare mappa, ricerca, alternative, guida, audio e avvisi.
- [ ] Provare aggiunta di tappe, disconnessione, riconnessione e continuità sul telefono.

## 6 · Estensioni

- [ ] Studiare profili veicolo, consumi, costo del viaggio e pedaggi.
- [ ] Valutare meteo, soste, apprendimento locale e previsioni avanzate.

## 7 · Collaudo e pubblicazione

- [x] Eseguire test automatici e verificare che la navigazione parta davvero (test JVM e prova su emulatore nella CI, 0.14.0).
- [ ] Provare dispositivi reali, Android Auto, confini e perdita di connettività.
- [ ] Misurare prestazioni, consumi, privacy e tempi rispetto ad altri navigatori.
- [ ] Completare almeno sette giorni di uso normale senza crash sulla candidata.
- [ ] Presentare risultati e limiti prima di chiedere l'autorizzazione alla prima release stabile.

## Fase M · PiMaps Next diventa PiMaps (0.15.0)

- [x] Identificativo `app.pimaps.dev` e chiave della PiMaps precedente: si installa come aggiornamento. versionCode 30 000 000 + build.
- [x] Prima apertura: segnalibri KML/KMZ importati, vecchie mappe offline eliminate solo dopo conferma (solo le cartelle misurate, solo dentro la sandbox dell'app).
- [x] Licenza Apache 2.0, NOTICE, README, SECURITY.md.
- [ ] Riorganizzazione del repository: `main` → `classic`, `pimaps-next` → `main` (in attesa di conferma).
- [x] Prova reale dell'aggiornamento sopra la PiMaps precedente (0.15.0): domanda sulle mappe comparsa, Casa e Lavoro mancanti, corretto nella 0.16.0.
- [ ] Prova della 0.16.0: Casa e Lavoro dalle preferenze vecchie, nuova importazione, Imposta come Casa/Lavoro.

## Prossime fasi (da approvare)

- **Fase 2**: GPS dell'auto su Android Auto (posizione dell'auto quando fresca e precisa); servizi di riserva Valhalla per i percorsi e Nominatim per la ricerca esplicita; testi delle schermate del telefono (impostazioni e pannelli) nelle risorse.
- **Fase 3**: mappa Android Auto fluida con disegno continuo; studio di BRouter, Valhalla e GraphHopper per i percorsi offline, senza implementare.

## Stato della versione di prova 0.14.0 (Fase 1)

- Build release firmata con R8 e riduzione delle risorse, installabile sopra la 0.13.0 (stesso identificativo e certificato). La CI prova l'APK release su emulatore: avvio, mappa, ricerca, percorso e guida.
- Test JVM su parseRoutes, Route, Guide, Tunnel, ReplanGate, alternative, tabella delle manovre, corsie, testi e voce di riserva.
- Android Auto: tipo di manovra completo dai dati OSRM e corsie disegnate con l'immagine delle frecce entro 600 m, senza testo sulle corsie.
- Galleria: durante la stima la voce dice gli avvisi in anticipo; la frase alla manovra e l'arrivo aspettano un GPS vero, senza ripetizioni al rientro. Le posizioni di rete non fermano più voce e ricalcolo.
- Testi di guida, auto e messaggi in `strings.xml` (inglese e italiano). Le etichette delle impostazioni e dei pannelli sono ancora nel codice, in italiano.
- Ricalcolo automatico con nuovi tentativi dopo 5, 15 e 30 s e al ritorno della rete. Scritta "senza traffico" accanto all'arrivo su telefono, notifica e Android Auto.
- Da provare su strada: tutto quanto sopra, in particolare Android Auto, gallerie e rete assente.

## Stato della versione di prova 0.8.0

- Ricerca per parole e civico, con ordinamento per prossimità sul telefono. Il servizio di ricerca riceve il testo secondo le opzioni scelte.
- Schede espandibili, dettagli delle attività dove disponibili e confronto dei tempi, delle distanze e degli arrivi. Si confrontano al massimo tre percorsi distinti proposti dal motore online.
- Indicazioni vocali di corsia quando una sola corsia è indicata come valida. Anteprima della manovra successiva su telefono e Android Auto.
- Il modulo di valutazione accetta più fonti di eventi. Le prove con dati sintetici coprono scadenze, duplicati, chiusure e indisponibilità di una fonte. Non sono configurate fonti live. La consultazione del traffico su una mappa esterna resta separata dalle stime.
- Simulazioni locali su quattro percorsi e sulla sequenza avvio, pausa, ripresa e fine. Restano da verificare su dispositivo la guida, le notifiche, l'audio, Android Auto e i consumi.
