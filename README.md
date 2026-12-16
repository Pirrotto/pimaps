# PiMaps

Navigatore per Android e Android Auto, gratuito e indipendente: niente account, niente pubblicità,
niente chiavi da inserire, niente server del progetto. Mappe e dati di
[OpenStreetMap](https://www.openstreetmap.org/copyright), codice originale con licenza Apache 2.0.

*English: a free, independent navigation app for Android and Android Auto. No account, no ads, no
keys, no project server. OpenStreetMap data, original code under the Apache License 2.0.*

## Cosa fa

- Mappa vettoriale con temi giorno e notte, satellite e rilievo, piste ciclabili, ferrovie, edifici 3D.
- Ricerca di indirizzi, civici, luoghi e coordinate, con suggerimenti facoltativi mentre scrivi.
  Casa, Lavoro, Salvati, Esplora (ristoranti, caffè, benzina, parcheggi, supermercati, farmacie).
- Percorsi in auto con fino a tre alternative, tappa intermedia, ricalcolo automatico (con nuovi
  tentativi quando manca la rete), indicazioni vocali con le corsie.
- Stima della posizione in galleria, con avvisi vocali anche senza GPS.
- Android Auto: mappa, manovre con l'icona giusta, corsie disegnate, ricerca, preferiti e recenti.
- Navigazione con schermo spento tramite notifica.

## Stato attuale

PiMaps è in sviluppo e le prove sono su un telefono e un'auto. Per ora:

- **niente mappe offline**: servono la rete per la mappa di zone nuove, per la ricerca e per i percorsi;
- **niente traffico live**: tempi e arrivi sono senza traffico e l'app lo scrive ("senza traffico");
- **GPS del telefono** anche su Android Auto (il GPS dell'auto è nella prossima fase).

Il piano è in [docs/ROADMAP.md](docs/ROADMAP.md).

## Servizi usati

| Servizio | A cosa serve | Cosa riceve |
| --- | --- | --- |
| [OpenFreeMap](https://openfreemap.org/) | Mappa | Le zone visualizzate |
| [NASA GIBS](https://www.earthdata.nasa.gov/data/tools/gibs), [swisstopo](https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices), [Mapzen Terrain Tiles](https://github.com/tilezen/joerd/blob/master/docs/attribution.md) | Satellite e rilievo, se scelti | Le zone visualizzate |
| [Photon](https://photon.komoot.io/) | Ricerca, solo con il consenso nelle impostazioni | Il testo cercato |
| [OSRM di FOSSGIS](https://routing.openstreetmap.de/) | Percorsi, solo con il consenso | Partenza, tappa, destinazione; nel ricalcolo la nuova posizione |
| [API di OpenStreetMap](https://www.openstreetmap.org/), Wikidata, Wikimedia Commons | Dettagli e foto di un luogo, su richiesta | L'identificativo del luogo |

Sono servizi pubblici gratuiti con proprie regole d'uso. Per ricerca, percorsi e dettagli PiMaps si
identifica con nome e versione, fa al massimo una richiesta al secondo per server e non fa richieste
in blocco. Le
attribuzioni sono sulla mappa e in Impostazioni > Informazioni > Licenze e crediti, e in [NOTICE](NOTICE).

## Privacy

Preferiti, impostazioni e log restano sul telefono. Nessuna telemetria e nessun invio automatico.
I log diagnostici sono facoltativi, si esportano a mano e non contengono indirizzi, coordinate o
testo cercato. I dati inviati ai servizi online sono solo quelli della tabella sopra. Ricerca, suggerimenti,
percorsi e dettagli dei luoghi si attivano e disattivano nelle impostazioni.

## Installazione

Gli APK sono nelle [release](https://github.com/Pirrotto/pimaps/releases): uno ZIP con l'APK per
telefoni ARM64. Ogni release è firmata con il certificato in [SECURITY.md](SECURITY.md).

PiMaps sostituisce la PiMaps precedente (fork di CoMaps, identificativo `app.pimaps.dev`) e si installa
come aggiornamento sopra di essa: i segnalibri vengono importati alla prima apertura, e le vecchie
mappe offline si eliminano solo dopo conferma. Chi aveva anche PiMaps Next (`app.pimaps.next`) annoti prima
Casa, Lavoro e Salvati, che non vengono trasferiti, e poi la disinstalli.

## Compilare

Serve JDK 17 e Android SDK 35.

```
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

L'APK di debug è in `app/build/outputs/apk/debug/`. Le release firmate si compilano su GitHub Actions
([build-next.yml](.github/workflows/build-next.yml)): test, lint, build release con R8, verifica di
identificativo, versione e firma, prova di avvio su emulatore, poi una release in bozza.

Il codice è in `app/src/main/java/app/pimaps/next/`. Regole di sviluppo in [AGENTS.md](AGENTS.md).

## PiMaps precedente

La PiMaps basata su CoMaps, con mappe offline, è conservata nel ramo
[classic](https://github.com/Pirrotto/pimaps/tree/classic) e non è più sviluppata.

## Licenza

[Apache License 2.0](LICENSE). Dati © OpenStreetMap contributors (ODbL); altre attribuzioni in [NOTICE](NOTICE).
