# PiMaps · Piano di sviluppo

Specifica 1.0 · 14 dicembre 2026

Le fasi riguardano la nuova base indipendente. Le funzionalità del progetto precedente costituiscono riferimenti per il collaudo. Ogni intervento richiede l'approvazione prevista in [AGENTS.md](../AGENTS.md).

## 0 · Analisi e progettazione

- [x] Esaminare il lavoro precedente e le principali dipendenze da CoMaps.
- [x] Studiare i comportamenti di Vela Maps senza importarne il codice.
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

- [ ] Eseguire test automatici e verificare che la navigazione parta davvero.
- [ ] Provare dispositivi reali, Android Auto, confini e perdita di connettività.
- [ ] Misurare prestazioni, consumi, privacy e tempi rispetto ad altri navigatori.
- [ ] Completare almeno sette giorni di uso normale senza crash sulla candidata.
- [ ] Presentare risultati e limiti prima di chiedere l'autorizzazione alla prima release stabile.
