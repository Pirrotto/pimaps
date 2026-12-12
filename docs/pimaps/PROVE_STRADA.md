# PiMaps — prove su strada per ogni build candidata

Da compilare per ogni build candidata (dev-N). Accanto a ogni prova: cosa deve succedere e quali righe cercare nel log
(Impostazioni → Invia log, poi `app.log` / `app.log.1` nello zip). Le righe del log sono in inglese.

Build: `dev-___`  Data: `____`  Telefono: `____`  Auto: `____` con Android Auto

## 1. Casa–lavoro all'ora di punta, con alternative

- [ ] In anteprima compaiono 2–3 percorsi, sul telefono e su Android Auto.
- [ ] Se arriva un'alternativa con l'etichetta "Più veloce", diventa lei la selezionata da sola (le card non cambiano
      ordine); "Inizia" parte con quella.
- [ ] Toccando un'altra card o un'altra riga su Android Auto, la scelta resta la tua.

Nel log:
- `PiMaps: corridor N tiles (M new) in X ms` (traffico del corridoio prima delle alternative)
- `PiMaps: alternatives start after N ms for the corridor traffic`
- se compare `alternatives not started, the route changed…`, subito dopo deve esserci
  `PiMaps: alternatives retried after the route changed` e poi le alternative (anche al primo percorso del giorno)
- `PiMaps: route option 1 selected as the fastest` (oppure `selected by the user` se hai scelto tu)

## 2. Una galleria di almeno 1 km

- [ ] Durante la galleria la freccia avanza a una velocità credibile (non scappa avanti, non si ferma).
- [ ] All'uscita la freccia torna sulla posizione vera, senza ricalcolo del percorso.
- [ ] Fermo in coda poco prima della galleria, poi ripartendo: la freccia non fa un salto in avanti.
- [ ] In coda dentro o vicino alla galleria: nessun ricalcolo e nessuna proposta di percorso più veloce.
- [ ] All'uscita la freccia non torna indietro di centinaia di metri (al massimo poche decine).

Nel log:
- `Tunnel: estimate started, tunnel N m, speed N km/h, source: car|GPS|limit` (inizio stima)
- `Tunnel: estimate ended, N m estimated, reason: GPS back` (fine stima)
- `Tunnel exit: moved back N m onto the route` oppure `Tunnel exit: fix not behind the estimate`
- NESSUNA riga `PiMaps: off the route, … counter …` nei 10 secondi dopo l'uscita
- `Tunnel: ignored fused fix, accuracy N m` (fix imprecisi o con velocità incoerente scartati vicino alla galleria)
- `Tunnel: ignored implausible fused fix` (durante la stima, fix senza direzione valida: la stima continua)
- `PiMaps: coarse fixes not counted as leaving the route: N` (al massimo una al minuto, fix peggiori di 40 m)
- `PiMaps: tunnel exit, moved back N m`: N piccolo (≤ 30–50 m), non più della stima
- NESSUNA riga `Tunnel: route iterator X m ahead of the estimate` (se compare, la posizione è scappata avanti:
  allegare il log)
- `Tunnel exit: re-matched at X m (estimate start Y m, iterator Z m)` solo se il riallineamento normale non basta

## 3. Una sosta con l'auto spenta lontano dalla meta, poi ripresa

- [ ] Auto spenta per più di 90 s lontano dalla destinazione: la navigazione sul telefono si ferma.
- [ ] Riaccendendo entro 1 h 30, Android Auto mostra lo stesso viaggio in anteprima; un tocco su "Inizia" riparte.

Nel log:
- `Car gone while navigating: pause in 90 s unless it comes back`
- `Trip paused: offered again at the next Android Auto connection within 90 min`
- `Paused trip offered again after N min`

## 4. Una proposta di cambio percorso in guida

- [ ] La domanda "Arrivi N min prima" spiega il perché ("Evitando la coda su A1" o "… una coda di X km").
- [ ] Compare solo se si guadagnano almeno 3 min; dopo un "No" non torna per 10 min con lo stesso percorso.
- [ ] Con "Suono per i cambi di percorso" attivo: un solo suono breve, anche con la voce spenta.

Nel log:
- `PiMaps: faster route found: N s earlier, queue avoided N m (road named)`
- `Suggesting a faster route, N s earlier`
- `PiMaps: faster route accepted` / `declined or expired`
- `Route-change sound (FASTER_ROUTE)` (solo con il suono attivo)

## 5. Avviso di coda annunciato una sola volta

- [ ] Una coda viene annunciata una volta sola: non si ripete mentre ci sei dentro né dopo un ricalcolo.
- [ ] Viene annunciata di nuovo solo se il ritardo cresce di almeno 5 minuti.
- [ ] Una coda che si allunga verso di te non viene annunciata di nuovo; tra due avvisi di coda passano almeno 3 min.
- [ ] Incidenti: nessun "Strada chiusa" per una chiusura su un'altra uscita della rotatoria o su una strada vicina.

Nel log:
- `Traffic jam alert: …` una volta per coda (contare le righe per la stessa coda)
- `Jam: same as an announced one, shared N%, M m from it` (coda riconosciuta come già annunciata; una riga al
  primo riconoscimento, poi solo se la quota cambia di 10 punti o il ritardo cresce)
- `Incident discarded: kind K, N m away, X of Y line points on the route` (incidente vicino ma non sul percorso)
- `PiMaps: persistent queues: chains X km, near incidents Y km, on route Z km` (code persistenti: con i lavori
  minori "near incidents" deve restare basso)

## 6. Riavvio a freddo con traffico attivo subito

- [ ] Chiudere l'app dalle app recenti e riaprirla: il traffico compare sulla mappa entro un minuto, senza toccare
      niente.
- [ ] In Impostazioni → Navigazione → Traffico in tempo reale, "Richieste di oggi" non è tornato a 0.

Nel log:
- `PiMaps: TomTom requests today N` (ogni 50 richieste)
- nessuna riga `TomTom traffic: API key rejected` o `quota exceeded`

## 7. Nessun crash in tutto il giorno

- [ ] L'app non si è mai chiusa da sola, né sul telefono né su Android Auto.
- [ ] Nello zip del log non ci sono file `crash_*.txt`.

## 8. Android Auto: aggiungi una tappa con l'Assistente durante la navigazione

- [ ] In navigazione, chiedere all'Assistente Google una tappa (per esempio un distributore): si apre una sola
      schermata di ricerca, anche se l'Assistente manda la richiesta più volte.
- [ ] Toccando "Aggiungi tappa", la navigazione continua nella stessa schermata con il percorso che passa dalla
      tappa; si sente "Tappa aggiunta". Non torna il percorso scelto prima e la navigazione non si chiude.
- [ ] Senza rete o con una tappa irraggiungibile: compare "Tappa non aggiunta" e la navigazione verso la meta di
      prima continua.
- [ ] Il pulsante di stop e l'avvio di un'altra app di navigazione fermano ancora la navigazione.

Nel log:
- `addStopWhileNavigating: re-planning`, poi `PiMaps: stop added while navigating, re-plan done`
- NESSUNA riga `State: NAVIGATION -> PREPARE` né `start` dopo l'aggiunta della tappa
- `Navigation intent search: PUSH`, poi `REFRESH_TOP` o `REPLACE` per le richieste ripetute
- `AA: host stop ignored, N ms after a route change` (solo se Android Auto prova a fermare subito dopo)
- `AA cancel from <punto>` prima di ogni chiusura della navigazione: deve corrispondere a un tocco del guidatore

## 9. Voce

La voce parla poco e solo quando serve; la freccia e le informazioni sullo schermo non cambiano.

- [ ] Rettilineo (autostrada o strada principale) con rampe e incroci: nessun "Prosegui dritto" e nessun "Tieni la
      destra" ripetuto.
- [ ] Biforcazione vera (per esempio A1 → A3): una sola frase per la manovra ("Tieni la destra"), con i suoi avvisi.
- [ ] Uscita dall'autostrada: 3 frasi, circa 2 km prima, circa 500 m prima e all'uscita, con il lato ("Prendi
      l'uscita a destra").
- [ ] In città: 2 frasi per svolta, circa 200 m prima e alla svolta.
- [ ] Dopo una manovra, se la prossima è lontana: una sola frase "Continua per X chilometri", poi silenzio. Non
      viene detta se il primo avviso della manovra successiva arriva entro circa un minuto.
- [ ] Prima della meta: "Tra duecento metri arriverai a destinazione".
- [ ] Due avvisi della stessa manovra mai a pochi secondi l'uno dall'altro (per esempio dopo un ricalcolo).
- [ ] "Prosegui dritto" in autostrada (anche a una biforcazione): solo a circa 500 m e alla manovra, mai a 2 km.
- [ ] Niente maiuscola in mezzo alla frase: "Tra cinquecento metri tieni la destra", "Poi tra cento metri gira a
      destra".

Nel log (nessun nome di via: al loro posto `<via>`):
- `Voice: <frase> | turn <tipo> idx <n> at <m> m, <km/h> km/h` per ogni frase detta
- `Voice: silent GoStraight idx <n>, reason same road` (o `main carriageway past a ramp`, `same phrase on the same
  road`) per le manovre rese mute
- in autostrada, per un'uscita: 3 righe `Voice:` con la stessa `idx` (circa 2000, 500 e meno di 150 m); in città 2
- `Voice: Continua per X chilometri. | turn …` una volta dopo una manovra, se la successiva è a più di 2 km e il
  suo primo avviso non è vicino
- `Voice: notice skipped for … idx <n>, N s and M m after the last one` quando un avviso troppo vicino al
  precedente viene saltato
- tipo, `idx` e distanza della riga `Voice:` sono quelli della manovra detta, mai di una resa muta
- all'avvio della navigazione: `Voice: volume N%, stream navigation guidance (media M%), output car|phone|bluetooth,
  music ducked yes|no` (se la voce è bassa con volume TTS 100%, il volume da alzare è quello dell'auto o del
  telefono)

---

## Regola per la pubblicazione

Una build diventa **"public-N"** solo se supera **tutta** questa lista e poi resta **senza crash per 7 giorni di uso
normale**. Prima di ogni release, inoltre, la build deve aver passato il job automatico `smoke-test` (emulatore) del
workflow "Build PiMaps APK".
