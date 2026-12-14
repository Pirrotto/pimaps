# Architettura di PiMaps

## Responsabilità

Il telefono e Android Auto condividono una sola sessione di navigazione. La sessione coordina posizione, itinerario scelto, avanzamento, orario di arrivo e manovre. Ogni interfaccia presenta gli stessi dati con i controlli appropriati al dispositivo.

| Area logica | Responsabilità |
|---|---|
| app, ui, androidauto | Avvio, interfacce e ciclo di vita |
| core | Funzioni comuni, database, rete, posizione, impostazioni e privacy |
| map | Rendering, stili, livelli e mappe locali |
| routing | Motore, alternative, restrizioni, ottimizzazione e previsioni |
| traffic | Fornitori, incidenti, chiusure, congestioni e validazione |
| navigation | Guida, voce, gallerie, arrivo e ricalcolo |
| search, favorites | Ricerca, Casa, Lavoro e preferiti |
| vehicle, weather | Profili veicolo e meteo nelle fasi successive |
| tests, docs | Scenari riproducibili, risultati e decisioni |

Queste aree descrivono responsabilità. Creare moduli Gradle separati solo se offrono un vantaggio misurabile.

## Tecnologie candidate

| Ambito | Scelta da convalidare |
|---|---|
| Applicazione | Kotlin, Jetpack Compose, Coroutines e C++ solo dove utile |
| Mappa | MapLibre Native, OpenFreeMap e dati OpenStreetMap |
| Routing locale | Confronto BRouter e Valhalla su dati indipendenti |
| Persistenza | Room con SQLite per dati strutturati, DataStore per preferenze |
| Audio e automobile | Android TextToSpeech e Android for Cars App Library |
| Compilazione e automazione | Gradle e GitHub Actions |

## Confini tra componenti

Il motore di routing produce percorsi e manovre senza conoscere il fornitore grafico. Il traffico restituisce eventi e stime con provenienza e validità. Il coordinatore accetta solo risultati riferiti al viaggio e alla versione del percorso correnti. Un cambio di destinazione invalida le risposte pendenti.

Tutte le richieste esterne passano attraverso un controllo comune di connettività e consenso. Un guasto di rete deve lasciare disponibili i dati locali. Nessun servizio remoto deve essere indispensabile per guidare nelle aree scaricate.

Prima della scelta definitiva verificare licenze, distribuzione diretta, formato dei dati, prestazioni e manutenzione. Consultare i vincoli [offline](OFFLINE.md) e di [privacy](PRIVACY.md).
