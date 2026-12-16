# PiMaps — Istruzioni per riprendere il progetto

Usa questo documento come istruzioni di progetto in Claude, Codex o in una nuova sessione di sviluppo. Rispondi al proprietario in italiano. Distingui sempre ciò che hai verificato nel codice, ciò che è stato riferito nelle prove, le decisioni di prodotto e le proposte ancora da approvare.

> **Prima di iniziare controlla i sorgenti.** Dal 16 dicembre 2026 PiMaps Next è PiMaps e sostituisce la PiMaps precedente (fork di CoMaps). I sorgenti completi sono su GitHub, sul ramo `pimaps-next`, che dopo la riorganizzazione del repository diventa `main`; la PiMaps precedente va nel ramo `classic`. Verifica ramo, ultimo commit e versione in `app/build.gradle.kts` prima di intervenire.

## 1. Prima risposta in una nuova sessione

1. Controlla in sola lettura repository, percorso, ramo, ultimo commit, differenze locali e file non tracciati. Il repository è [Pirrotto/pimaps](https://github.com/Pirrotto/pimaps). La base indipendente è sul ramo `pimaps-next`. Preserva il progetto storico in `main` e la cartella `/workspace/pimaps`.
2. Leggi [AGENTS.md](AGENTS.md), [visione](docs/PIMAPS_VISION.md), [roadmap](docs/ROADMAP.md) e le specifiche pertinenti. Alcune liste di attività risalgono alle prime fasi. Confrontale con i sorgenti effettivamente disponibili.
3. Controlla applicazione, versione, manifest, dipendenze e file principali. Nella copia locale di riferimento il commit `fa93fb9c` corrispondeva alla 0.4.0. Molto lavoro successivo era ancora fuori dai commit. I riferimenti Git locali possono essere obsoleti. Non eseguire automaticamente pull, reset, pulizia, cambio ramo o sovrascritture.
4. Riassumi in italiano cosa hai trovato, cosa manca, quali prove sono disponibili e da dove conviene riprendere. Se hai solo la documentazione, chiedi accesso alla copia aggiornata o a un archivio dei sorgenti. Non presumere che l'APK contenga il progetto completo.

## 2. Autorizzazioni e metodo

- Prima di modificare qualsiasi file presenta obiettivo, soluzione, file interessati, rischi, dipendenze, verifiche e un'anteprima quando utile. Per la grafica mostra il risultato previsto, distinguendo i bozzetti dalle schermate reali. Attendi l'approvazione esplicita del proprietario.
- Rispetta l'ambito approvato. Chiedi prima di ampliarlo. Senza consenso limita l'analisi alla lettura, evitando strumenti che generano cache o artefatti. Concorda anche build, installazioni, configurazioni e servizi esterni.
- Commit, push, pubblicazione, release e operazioni sui rami richiedono autorizzazione esplicita per ciascuna operazione prevista. Non inviare dati o artefatti a terzi di tua iniziativa. Proteggi le modifiche esistenti e le chiavi di firma.
- Al termine comunica modifiche, test eseguiti, risultati, limiti e cosa resta da provare. Non dichiarare una prova su strada sulla base di una compilazione o simulazione.

## 3. Identità e vincoli permanenti

PiMaps Next è un navigatore Android e Android Auto indipendente. L'obiettivo è far arrivare le persone a destinazione nel minor tempo realistico, con percorsi praticabili, indicazioni chiare e un'app leggera, fluida e affidabile anche su dispositivi meno potenti.

- Nessun account, registrazione, chiave API richiesta all'utente, abbonamento, pubblicità, telemetria commerciale o server gestito dal progetto.
- Codice applicativo originale. Nessuna dipendenza operativa dai navigatori precedenti, dai loro repository o dai loro servizi. Valgono le esclusioni di AGENTS.md. Le altre app servono a studiare esperienze d'uso. Evita riferimenti ai prodotti di confronto nel codice, nelle risorse e nell'interfaccia. Mantieni le attribuzioni dovute.
- Recupera dal progetto storico i comportamenti che funzionavano, soprattutto in galleria. Verifica provenienza e licenze prima di riutilizzare materiale. Mantieni separata la base indipendente.
- Preferisci fonti gratuite, affidabili e accessibili senza credenziali. Verifica licenze, limiti, disponibilità geografica, aggiornamento, condizioni d'uso e alternative in caso di indisponibilità. Evita promesse di copertura mondiale o richieste illimitate senza evidenze.
- Riduci consumo di rete, batteria, memoria e spazio. Privilegia elaborazione locale, privacy e accessibilità. Conserva la possibilità di usare l'app senza configurazioni tecniche iniziali complesse.

## 4. Base tecnica locale di riferimento

| Voce | Valore alla 0.16.0 |
| --- | --- |
| Identificativo Android | `app.pimaps.dev` (lo stesso della PiMaps precedente), nome "PiMaps", namespace `app.pimaps.next` |
| Versione | `0.16.0`, build 18, versionCode 30 000 018 (30 000 000 + build; release con R8) |
| Ambiente | Kotlin, Java 17, Jetpack Compose, Material 3 |
| Android | minSdk 26, compileSdk e targetSdk 35 |
| Mappa | MapLibre Native Android 12.1.2, OpenFreeMap, OpenMapTiles e dati OpenStreetMap |
| Auto | AndroidX Car App e app-projected 1.4.0 |
| Ricerca online | Photon |
| Percorsi online | OSRM di FOSSGIS |
| Voce | Sintesi vocale Android e ricerca vocale tramite Android |
| Testi | `res/values` (inglese, predefinito) e `res/values-it` (italiano), letti tramite `Texts.kt` |
| Test | JUnit4 in `app/src/test` con risposte OSRM di prova (`gen_fixture.py`) |

I file citati sotto sono relativi a `app/src/main/java/app/pimaps/next/` nella copia completa. Verifica le versioni prima di proporre aggiornamenti. Evita di sostituire l'architettura senza una ragione misurabile.

## 5. Evoluzione e prove dell'utente

- 0.1.x — Mappa mondiale, posizione, interazioni e diagnostica. Le prime prove in garage hanno mostrato posizione di rete approssimativa e mappa notturna troppo scura.
- 0.2.0 — Ricerca, destinazioni, calcolo e visualizzazione di percorsi. L'utente ha visto il tracciato anche in garage. La prima esperienza aveva troppi avvisi e una seconda finestra di ricerca.
- 0.4.0 — Commit locale con ricerca, navigazione e supporto sperimentale Android Auto.
- Versioni successive — Ricerca integrata, alternative, avvio con segnale debole, personalizzazione del veicolo, servizio di navigazione, lavoro sulle gallerie e sulla leggibilità. Nelle prove in auto la mappa seguiva la strada. Le deviazioni erano intenzionali. La voce era disattivata e la notifica a schermo bloccato non è stata confermata in quella prova.
- 0.10.0 — Cartografia semplificata, gerarchia dei dettagli e icone dei luoghi. L'utente ha chiesto più personalità e ha segnalato categorie vuote con la mappa molto allargata.
- Fino alla 0.12 — Scelta grafica B + C, ricerca in basso, meno verde, impostazioni e informazioni sull'app. Restavano oscillazioni della posizione al chiuso e menu da semplificare.
- 0.13.0 — Filtro della posizione visualizzata, nuovo pannello Livelli e impostazioni riorganizzate. Le prove su telefono e Android Auto di questa versione sono ancora da confermare.
- 0.14.0 (Fase 1) — Build release firmata con R8 e prova di avvio su emulatore nella CI. Test JVM. Su Android Auto manovre con il tipo giusto (rampe, biforcazioni, immissioni, rotonde antiorarie con la guida a destra, con numero d'uscita) e corsie disegnate. Avvisi vocali anche durante la stima in galleria. Testi nelle risorse con inglese e italiano, voce di riserva e voce in uso nelle impostazioni. Ricalcolo automatico che riprova dopo 5, 15 e 30 s e al ritorno della rete. Scritta "senza traffico" accanto all'arrivo. Journey senza ViewModel. Compilata e provata solo in CI e su emulatore: prove reali su telefono e in auto da fare.
- 0.15.0 (Fase M) — PiMaps Next diventa PiMaps: identificativo `app.pimaps.dev` e chiave della PiMaps precedente, così si installa come aggiornamento sopra di essa. Alla prima apertura importa i segnalibri KML/KMZ (Casa e Lavoro se riconoscibili, gli altri in Salvati) e chiede se eliminare le vecchie mappe offline, solo dopo conferma. Licenza Apache 2.0, NOTICE, README e SECURITY.md. Provata con test JVM e prova su emulatore nella CI: l'aggiornamento reale sopra la PiMaps vecchia, l'importazione e il dialogo sono ancora da provare sul telefono. La PiMaps vecchia era la variante `webBeta` di CoMaps, quindi `app.pimaps.dev`, non `app.pimaps`.
- 0.16.0 — Prova sul telefono della 0.15.0: la domanda sulle mappe vecchie compariva, Casa e Lavoro no. Causa: la PiMaps vecchia li teneva nelle preferenze `pimaps_places`, non nei KML. Ora vengono importati da lì (nuova importazione automatica una volta), i KML si leggono anche con il nome in ExtendedData, Casa e Lavoro si riconoscono da più parole e si possono impostare da Salvati. Conteggi dell'importazione nella diagnostica. Il traffico Google sulla mappa, chiesto dall'utente il 16/12, non è stato realizzato: richiederebbe di aggirare le condizioni e i controlli di Google. Da valutare fonti ufficiali (DATEX II e open data delle autorità stradali).

## 6. Esperienza grafica da preservare

- Stile originale, pulito e leggibile. Niente vetro, profondità pesante o pannelli che si confondono con la mappa. Mappa blu notte e tema diurno caldo. Pannelli antracite o bianchi, contrasto elevato. Limita il verde menta al marchio e agli elementi davvero importanti, come la rotta attiva.
- Logo con P integrata nel segnaposto, senza freccia bianca aggiuntiva. Accesso alle impostazioni dal logo in alto a sinistra. Livelli in alto a destra. Pochi comandi laterali, ricentramento facilmente raggiungibile e zoom opzionale.
- Home con pannello inferiore richiudibile, barra “Dove andiamo?”, microfono e azioni Casa, Lavoro, Salvati, Esplora. Evita categorie duplicate e pannelli permanenti che coprono la mappa.
- Strade principali riconoscibili, edifici discreti, etichette e icone colorate dei luoghi progressive con lo zoom. Prova contrasto e ingombri con tastiera, caratteri grandi, schermi piccoli e modalità orizzontale.
- Non mostrare costantemente precisione e dettagli tecnici GPS. Lasciali nella diagnostica. Mostra un breve stato quando serve all'utente per capire cosa succede.
- In `MapCredit.kt` i crediti hanno fondo trasparente. La versione di riferimento prevede 5 secondi e 2 di dissolvenza per la parte OSM e mantiene altri crediti. Verifica gli obblighi di ogni fonte prima della distribuzione. Mantieni visibili tutte le attribuzioni obbligatorie anche se ciò limita la dissolvenza.

## 7. Ricerca, luoghi e privacy

- Scrittura direttamente nella barra, senza una seconda finestra. Ricerca esplicita con Photon. Suggerimenti online facoltativi dopo almeno tre caratteri e una breve pausa. Gestisci richieste obsolete, errori, accenti, lingue e civici. Mantieni disponibili preferiti, recenti e selezione con pressione prolungata.
- Spiega nelle impostazioni, all'attivazione, quali dati vengono inviati. Con i suggerimenti online anche parti del testo digitato possono raggiungere il fornitore. Consenti la revoca, evita avvisi ripetitivi e rispetta la disattivazione. Distingui ricerca, voce, dettagli e percorsi. Non promettere riservatezza locale per servizi online.
- `PlaceSearch.kt`, `SearchOrder.kt`, `ExploreHome.kt`, `ExploreMap.kt`, `PlacesArt.kt` e `PlacePanel.kt` sono i riferimenti da controllare.
- Esplora comprende ristoranti, caffè, carburante, parcheggi, spesa e farmacie. I luoghi locali dipendono dalle tessere caricate. Sono stati introdotti ingrandimento automatico, aggiornamento della zona, ricerca per nome e fino a 20 risultati entro circa 2 km dal punto scelto. Verifica la resa quando si parte da una vista regionale. Distingui area ancora in caricamento e assenza di risultati.
- Dettagli e foto opzionali provengono, dove disponibili, da OpenStreetMap, Wikidata e Wikimedia. Verifica pertinenza, autore e licenza. Non associare foto di luoghi diversi. Non estrarre dati da servizi privi di autorizzazione.

## 8. Percorsi, guida e voce

- Controlla `Routing.kt`, `RouteReview.kt`, `Journey.kt`, `Guide.kt`, `TravelControls.kt` e `Speech.kt`. OSRM riceve partenza, meta ed eventuale tappa. Il ricalcolo può inviare la nuova posizione. Il calcolo attuale richiede rete.
- Mostra durata, distanza, arrivo, percorso selezionato, alternative e vie principali. Usa “Più veloce” rispetto ai tempi disponibili. Usa “Consigliato” solo se esiste un criterio spiegabile. Evita deviazioni per guadagni trascurabili e ricalcoli continui vicino a strade parallele.
- Mantieni “Avvia” disponibile quando il percorso è pronto anche con posizione approssimativa. Il vecchio tasto “Cerca GPS” bloccava l'utente in garage. In attesa di una posizione affidabile mostra lo stato e avvia automaticamente le indicazioni appena possibile. Evita manovre basate su dati incerti.
- Controlla indicazioni vocali anticipate, svolte ravvicinate, rotatorie, uscite, corsie disponibili, ricalcolo, pausa, ripresa e arrivo. Comando audio immediato e ben visibile. Verifica la voce sia sul telefono sia in auto, comprese interruzioni e ripresa dell'audio.
- `Vehicles.kt` offre sette opzioni di indicatore, incluse varianti a tema. Controlla leggibilità, orientamento, persistenza e diritti sulle immagini prima di distribuire pubblicamente.

## 9. Posizione e gallerie

- Esamina `Position.kt`, `DisplayFix.kt`, `MainActivity.kt` e `Tunnel.kt`. Il filtro introdotto nella 0.13 stabilizza il punto sul telefono. Tieni distinta la posizione visualizzata dai dati usati per guida, deviazioni e arrivo. Verifica separatamente Android Auto.
- Prova telefono fermo al chiuso, precisione di rete scarsa, salti improvvisi, uscita da un garage, ritorno del segnale e partenza reale. Misura sia le oscillazioni sia il ritardo introdotto dal filtro.
- La stima in galleria segue il tracciato con limiti di riferimento di 15 secondi o 250 metri. Con velocità del veicolo disponibile su Android Auto può arrivare a 180 secondi o 6 km. Verifica le condizioni nel codice. Fermati prima di una manovra incerta o della fine del percorso e riallinea la posizione al ritorno del segnale.
- Una stima resta una stima. Evita falsi arrivi, ricalcoli ingiustificati e istruzioni errate durante la perdita del segnale.

## 10. Livelli e cartografia

- Controlla `Layers.kt`, `BaseMap.kt`, `MapStyles.kt`, `Cartography.kt` e `MapScreen.kt`. Il tasto Livelli deve contenere solo scelte cartografiche. Le impostazioni generali restano separate.
- Standard, Satellite e Rilievo con anteprime. Immagini globali NASA GIBS Blue Marble a bassa risoluzione fino allo zoom 8. In Svizzera è prevista la copertura aerea swisstopo SWISSIMAGE agli zoom 8–19. Il rilievo usa dati Terrarium Mapzen su AWS. Verifica disponibilità, attribuzioni e comportamento fuori copertura.
- Opzioni per ciclabilità, ferrovie, edifici 3D, punti di interesse e accesso al traffico. Carica fonti aggiuntive solo quando servono. Verifica che cambio stile, rotazione e ripresa mantengano percorso, indicatore e livelli selezionati.
- Android Auto usa ancora la base standard. Le risposte HTTP dei campioni e la verifica strutturale dei sei stili non confermano la resa reale su dispositivo.

## 11. Traffico, incidenti e chiusure

- Obiettivo a lungo termine: copertura mondiale gratuita, affidabile e aggiornata di congestioni, incidenti, lavori e chiusure, con impatto sulle alternative e sull'ora di arrivo. Verifica prima Svizzera e Italia.
- Alla 0.13 il tasto Traffico propone di aprire Google Maps esternamente, previa conferma, con centro arrotondato a circa 0,01 gradi e zoom. Questa azione facoltativa non fornisce traffico live a PiMaps. Il navigatore deve funzionare anche se l'app esterna manca.
- Nessun flusso live integrato confermato. Le prove di ritardi e chiusure in `RouteReview.kt` sono simulazioni. Non presentare dati sintetici come reali. Mostra “Senza traffico live” quando appropriato.
- La preferenza espressa per dati Google è subordinata a condizioni ufficiali compatibili con i vincoli del progetto. Una richiesta settimanale non garantisce licenza, anonimato o aggiornamento. Non usare endpoint privati o aggirare limiti.
- Per ogni fonte valuta copertura, freschezza, direzione e segmento stradale, scadenza, duplicati, conflitti, diritti e interruzioni. Misura l'errore dell'orario di arrivo e il vantaggio effettivo delle deviazioni. Un'area senza dati non equivale a traffico scorrevole.

## 12. Android Auto e telefono bloccato

- `PiCarService.kt`, `CarMap.kt` e `GuideService.kt` sono i punti di partenza. Nelle prove precedenti si vedevano mappa, percorso, indicatore, durata, distanza, arrivo e comandi pausa, audio e fine. L'utente ha chiesto maggiore completezza e leggibilità.
- Verifica la prossima manovra, distanza alla svolta, orientamento, fluidità, ricerca, alternative, tappe, audio, ricentramento, aree sicure e continuità tra telefono e auto. Rispetta i modelli e le restrizioni di distrazione della piattaforma.
- Verifica servizio in primo piano, permessi, canale di notifica, visibilità a schermo bloccato, risparmio energetico, fine del viaggio e riconnessione. Il codice del servizio da solo non dimostra la comparsa della notifica su ogni dispositivo.

## 13. Impostazioni e diagnostica

- `SettingsScreen.kt` organizza le impostazioni in quattro gruppi con ricerca e dodici pagine. Mantieni menu semplici e coerenti. Informazioni deve mostrare la versione reale da BuildConfig, crediti, licenze e privacy. Verifica che gli eventuali collegamenti agli aggiornamenti puntino al prodotto corretto.
- `Diagnostics.kt`, `EventLog.java` e `Metrics.kt` gestiscono le verifiche diagnostiche. Log locali facoltativi, esportazione volontaria, nessun invio automatico. Evita indirizzi, query, coordinate precise e identificativi personali nei log o nel repository.
- Per ogni anomalia separa sintomo, evidenza, causa ipotizzata e prova riproducibile. Tieni conto di garage, gallerie, deviazioni volontarie, voce disattivata e modalità di risparmio energetico.

## 14. Compilazione e consegna

- La compilazione avviene su GitHub Actions (`.github/workflows/build-next.yml`). Un push su `pimaps-next` esegue test JVM, `assembleDebug`, `lintDebug`, `assembleRelease`, le verifiche dell'APK e la prova su emulatore, poi crea una release in bozza `next-N` con lo ZIP. Un push su `pimaps-next-verifica` fa le stesse verifiche senza release. Ogni push richiede l'autorizzazione del proprietario.
- La chiave di firma è quella della PiMaps precedente, solo nei Secrets di GitHub: `PIMAPS_KEYSTORE_B64` e `PIMAPS_KEYSTORE_PASSWORD` (alias letto dal keystore). Il workflow legge l'impronta da `SECURITY.md` (SHA-256 `9b0b1e0c…6421f`) e si ferma se chiave o APK non corrispondono. I Secrets `PIMAPS_NEXT_KEYSTORE_*` (chiave della prova `app.pimaps.next`) non servono più.
- La CI verifica Application ID `app.pimaps.dev`, versionCode di almeno 30 000 000, ABI arm64-v8a, release non debuggable, zipalign, apksigner, integrità dello ZIP e APK estratto identico. `tools/smoke.sh` avvia sull'emulatore lo stesso codice R8 (x86_64): mappa, consensi, ricerca, percorso e guida, e fallisce su crash, ANR o classi mancanti.
- Alla 0.14.0 lint segnala zero errori e nove avvisi (aggiornamenti di librerie, target SDK e altri già presenti nella 0.13). Non pubblicare keystore, password, credenziali o configurazioni private.
- L'utente preferisce un solo ZIP dal nome breve con dentro l'APK arm64-v8a, scaricabile direttamente dalla chat. Il precedente archivio si chiamava `PiMaps-0130.zip`. I link temporanei possono scadere. Controlla l'esistenza e il contenuto prima di offrire un link. Evita di suggerire la disinstallazione senza prima verificare firma, versione e rischio di perdita dei dati.

## 15. Da dove ripartire

1. Raccogli il riscontro dell'utente sulla 0.15.0 installata sopra la PiMaps precedente: importazione dei segnalibri, dialogo delle vecchie mappe, permessi e Android Auto riconosciuti senza nuove richieste, poi stabilità GPS, gallerie, manovre e corsie in auto, ricalcolo senza rete.
2. Fase 2 (da approvare): GPS dell'auto su Android Auto, servizi di riserva (Valhalla e Nominatim) e testi delle schermate del telefono nelle risorse. Fase 3 (da approvare): mappa Android Auto fluida e studio dei percorsi offline.
3. Misura affidabilità del ricalcolo e della voce su percorsi reali. Migliora ricerca e luoghi a zoom basso senza appesantire la mappa.
4. Valuta fonti autorizzate per il traffico e pianifica mappe regionali scaricabili, ricerca e calcolo locale. La navigazione completamente offline resta da realizzare.
5. Presenta un piano delimitato con verifiche e anteprime. Attendi l'approvazione prima di sviluppare.
