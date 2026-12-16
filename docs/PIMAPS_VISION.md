# PiMaps · Visione del progetto

Specifica 1.0 · 14 dicembre 2026

PiMaps è un progetto di navigazione Android e Android Auto. Il suo obiettivo è aiutare le persone a raggiungere la destinazione nel minor tempo realistico, con indicazioni chiare e percorsi praticabili. Le specifiche descrivono il prodotto da costruire. La [roadmap](ROADMAP.md) registra lo stato dei lavori.

## Primo viaggio

Chi installa PiMaps deve poter aprire l'app, accordare i permessi necessari, cercare una destinazione e partire senza configurazioni tecniche. Rendere disponibili le lingue locali e mantenere leggibili le informazioni essenziali anche sui dispositivi meno potenti.

## Vincoli permanenti

- Nessun account PiMaps o di terzi, registrazione, chiave API, abbonamento, pubblicità o server PiMaps.
- Elaborazione locale prioritaria, controllo dell'utente sui dati e funzionamento offline nelle aree scaricate.
- Codice applicativo originale. Nessuna dipendenza operativa da altre app di navigazione, dai loro repository o dai loro servizi proprietari. Restano esclusi CoMaps, Organic Maps, MAPS.ME e TomTom. Usare i prodotti di riferimento solo per studiare comportamenti e requisiti. Rispettare licenze e attribuzioni di librerie e dati.
- Copertura mondiale come obiettivo. Distinguere per territorio disponibilità di mappe, ricerca, percorsi ed eventi in tempo reale. Comunicare apertamente le lacune.
- Privilegiare stabilità, fluidità, precisione e basso consumo di memoria, rete e batteria.

## Documenti di riferimento

- [Architettura](ARCHITECTURE.md) e [prestazioni](PERFORMANCE.md)
- [Percorsi](ROUTING.md), [traffico](TRAFFIC.md) e [voce](VOICE.md)
- [Navigazione offline](OFFLINE.md) e [privacy](PRIVACY.md)
- [Regole per gli assistenti](../AGENTS.md)
