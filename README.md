<div align="center">
<h1>PiMaps</h1>
<p><b>Navigatore open source per Android e Android Auto, basato su CoMaps e OpenStreetMap.</b></p>
<p>Mappe offline · traffico facoltativo con la tua chiave TomTom · Android Auto</p>
<p><a href="https://github.com/Pirrotto/pimaps/releases">Scarica</a> ·
<a href="PRIVACY.md">Privacy</a> ·
<a href="https://github.com/Pirrotto/pimaps/issues/new/choose">Segnala un problema</a> ·
<a href="#english">English</a></p>
</div>

> **PiMaps non è CoMaps.** È un progetto indipendente costruito sul codice di CoMaps (Apache 2.0). Per problemi di
> PiMaps scrivi qui, non al progetto CoMaps.

## Cos'è

PiMaps è un'app di mappe e navigazione per Android che funziona anche senza rete: scarichi le regioni che ti
servono e poi la mappa, la ricerca e il calcolo del percorso funzionano offline. Ha un'interfaccia ridisegnata
("profondità e vetro") e un supporto completo ad Android Auto.

## Funzioni principali

- **Mappe offline** da OpenStreetMap, con ricerca e percorsi senza connessione.
- **Navigazione** in auto, a piedi e in bici, con istruzioni vocali.
- **Android Auto** con schermata essenziale durante la guida (svolta, distanza e tempo, controlli).
- **Traffico in tempo reale facoltativo** con la tua chiave TomTom gratuita: colori sul percorso, ritardi,
  incidenti e chiusure; il percorso cambia solo dopo la tua conferma.
- **Traffico Google facoltativo** sul percorso in navigazione, presente in tutte le versioni ma spento di default e
  attivo solo dopo il tuo consenso. È una funzione non ufficiale, non collegata a Google: può smettere di funzionare
  in qualsiasi momento, e in quel caso PiMaps usa TomTom.
- **Arrivo e gallerie gestiti bene**: "Sei arrivato!" a destinazione, posizione stimata nelle gallerie.
- **Modalità Eco** per telefoni e schermi auto meno potenti.
- **Privacy**: nessun account, nessuna pubblicità, nessuna statistica; i log esportati sono ripuliti.

## Installazione

1. Apri la pagina [Release](https://github.com/Pirrotto/pimaps/releases) dal telefono.
2. Scarica l'ultimo file `.apk` e aprilo. Android chiede di consentire l'installazione da quella app (browser o
   gestore file): consentila solo per questa volta.
3. Per Android Auto: installa con un programma che registra l'app come proveniente da uno store (per esempio
   KingInstaller), altrimenti Android Auto non mostra le app installate a mano. In alternativa attiva le
   "Origini sconosciute" nelle impostazioni sviluppatore di Android Auto.
4. Le impronte del certificato di firma sono nelle note di ogni release e in [SECURITY.md](SECURITY.md).

## Chiave TomTom (facoltativa)

Senza chiave PiMaps funziona normalmente, solo senza traffico in tempo reale.

1. Crea l'account gratuito su <https://developer.tomtom.com/user/register>.
2. Nella dashboard copia la tua chiave API.
3. In PiMaps: **Impostazioni → Navigazione → Traffico in tempo reale (chiave TomTom)**, tocca
   **Incolla dagli appunti** e poi **Salva**. L'app prova la chiave e ti dice se funziona.

La chiave resta solo sul telefono e non va nel backup sul cloud. Il piano gratuito di TomTom basta per l'uso
personale; nella stessa schermata vedi quante richieste hai fatto oggi.

## Privacy in breve

Posizione, percorsi, segnalibri e chiave restano sul telefono. Verso l'esterno parte solo ciò che attivi: TomTom
(con la tua chiave), Google se accendi il traffico Google (posizione e destinazione arrotondate, solo in
navigazione), i server di CoMaps per scaricare le mappe, OpenStreetMap se fai login per modificare la mappa.
Dettagli completi nella [pagina privacy](PRIVACY.md).

## Crediti e licenze

- **Dati della mappa**: © contributori di [OpenStreetMap](https://www.openstreetmap.org/copyright), licenza ODbL.
- **Codice**: [CoMaps](https://codeberg.org/comaps/comaps) (Apache 2.0), basato su Organic Maps e MAPS.ME. Grazie a
  tutti i contributori elencati in [CONTRIBUTORS](CONTRIBUTORS).
- **Download delle mappe**: server di CoMaps e mirror dei partner (OpenStreetMap France, Cloud.ru e altri); i link
  di condivisione usano `comaps.at`.
- **Traffico**: TomTom, con la chiave personale dell'utente.
- **Rilievi**: NASA SRTM. **Descrizioni**: Wikipedia (CC BY-SA). **Foto**: Panoramax.
- **Caratteri e icone**: Roboto Flex (SIL OFL 1.1), Material Symbols (Apache 2.0).

PiMaps è distribuito con licenza [Apache 2.0](LICENSE); vedi anche [NOTICE](NOTICE). I file modificati rispetto a
CoMaps sono indicati da commenti `PiMaps:`. Il README originale di CoMaps è in
[docs/README_CoMaps.md](docs/README_CoMaps.md).

PiMaps esiste grazie al lavoro di CoMaps, OpenStreetMap e Organic Maps: se vuoi sostenere qualcuno, sostieni loro.

## Ringraziamenti

- A [CoMaps](https://codeberg.org/comaps/comaps), per il motore, le mappe e i server di download.
- A [Organic Maps](https://organicmaps.app/) e MAPS.ME, da cui il codice proviene.
- Ai volontari di [OpenStreetMap](https://www.openstreetmap.org/), che disegnano le mappe.
- A [Vela Maps](https://github.com/PimpinPumpkin/Vela), il cui approccio al traffico Google è stato studiato per
  PiMaps (il codice di PiMaps è scritto in proprio).

## Avvertenze

- **Guida**: valgono sempre i cartelli, il codice della strada e le condizioni reali. Non usare il telefono mentre
  guidi. Percorsi, limiti, traffico, chiusure e posizione in galleria sono indicazioni e possono essere sbagliati.
- **Controlli e autovelox**: in alcuni Paesi gli avvisi sono vietati (per esempio Svizzera e Germania). In PiMaps
  sono spenti di default e bloccati dove l'app sa che sono vietati; verificare la legge locale resta compito tuo.
- **Nessuna affiliazione**: PiMaps non è collegato né approvato da CoMaps, Organic Maps, Google, TomTom o Skoda.
  Android, Android Auto e Google Maps sono marchi di Google LLC; gli altri marchi sono dei rispettivi proprietari.
- **Nessuna garanzia**: le build sono di sviluppo, fornite "così come sono" (vedi [LICENSE](LICENSE)).

## Segnalare problemi

Usa [GitHub Issues](https://github.com/Pirrotto/pimaps/issues/new/choose) con il modello "Segnalazione problema".
Indica modello del telefono, versione di PiMaps e se usi Android Auto. Non incollare log con dati personali: i log
esportati dall'app sono già ripuliti. Per problemi di sicurezza leggi [SECURITY.md](SECURITY.md). Per contribuire
leggi [CONTRIBUTING.md](CONTRIBUTING.md).

---

## English

**PiMaps** is an open source navigation app for Android and Android Auto, based on CoMaps and OpenStreetMap:
offline maps, optional real-time traffic with your own free TomTom key, Android Auto. **PiMaps is not CoMaps**: it is
an independent project built on the CoMaps code (Apache 2.0); please report PiMaps problems here.

- **Install**: download the latest `.apk` from [Releases](https://github.com/Pirrotto/pimaps/releases). Signing
  certificate fingerprints are in each release's notes and in [SECURITY.md](SECURITY.md).
- **TomTom key** (optional): create a free account at <https://developer.tomtom.com/user/register>, copy the key,
  then *Settings → Navigation → Real-time traffic (TomTom key) → Paste from clipboard → Save*. The key stays on the
  phone and out of the cloud backup.
- **Google traffic** (optional, in every version, off by default, asks for consent): an unofficial feature, not
  connected to Google; it can stop working at any time, and then PiMaps uses TomTom.
- **Privacy**: no account, no ads, no statistics; only what you turn on is sent. See [PRIVACY.md](PRIVACY.md).
- **Credits**: map data © OpenStreetMap contributors (ODbL); code from CoMaps, Organic Maps and MAPS.ME
  (Apache 2.0); traffic by TomTom; SRTM, Wikipedia, Panoramax, Roboto Flex, Material Symbols. Licence:
  [Apache 2.0](LICENSE), see [NOTICE](NOTICE).
- **Thanks**: CoMaps, Organic Maps, MAPS.ME, the OpenStreetMap volunteers, and Vela Maps, whose approach to Google
  traffic was studied (PiMaps' code is its own).
- **Safety**: road signs, traffic laws and real conditions always come first; routes, limits, traffic and tunnel
  positions can be wrong. Speed camera and police alerts are illegal in some countries: off by default, and you are
  responsible for checking your local law.
- **No affiliation** with CoMaps, Organic Maps, Google, TomTom or Skoda; trademarks belong to their owners. Builds
  are provided "as is", without warranty.
- **Issues**: [GitHub Issues](https://github.com/Pirrotto/pimaps/issues/new/choose). Do not paste logs with personal
  data; logs exported by the app are already cleaned.

PiMaps exists thanks to CoMaps, OpenStreetMap and Organic Maps: if you want to support someone, support them.
