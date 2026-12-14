# Traffico e viabilità

## Ammissione di una fonte

Per ogni territorio e tipo di dato documentare gestore, licenza, attribuzione, uso autorizzato da app di terzi, costo, copertura, frequenza, limiti, dimensione, continuità e data della verifica. Richiedere accesso gratuito e diretto dal dispositivo senza registrazione, chiavi o server intermedi gestiti da PiMaps. Una risposta pubblica da sola non dimostra il diritto di ridistribuzione.

Trattare separatamente velocità osservate, previsioni ed eventi. Per esempio, i dati [Digitraffic](https://www.digitraffic.fi/en/road-traffic/) e [DriveBC](https://api.open511.gov.bc.ca/help) riguardano territori diversi. Verificare la licenza specifica prima di integrare i [flussi 5T](https://opendata.5t.torino.it/get_fdt). La copertura mondiale rimane aperta.

## Valutazione locale

Conservare per ogni evento posizione, strada, direzione, estensione, fonte, pubblicazione, ricezione, validità, attendibilità, ritardo stimato e conferme indipendenti. Associare alla carreggiata corretta. Deduplicare le segnalazioni dello stesso fatto, comprese quelle ripubblicate da più servizi.

- Priorità critica per chiusure, incidenti e pericoli immediati. Dare precedenza alle chiusure ufficiali in vigore.
- Priorità alta per code, corsie chiuse, lavori, rallentamenti ed eventi atmosferici.
- Priorità media per eventi programmati, da rivalutare rispetto all'orario di passaggio.

Scartare misure invalide. Una velocità zero con accuratezza zero non dimostra una coda. Tenere conto dell'ora della misura anche se la risposta è appena arrivata. Eliminare eventi scaduti, segnalare conflitti e non dedurre una riapertura da un singolo aggiornamento mancante.

## Presentazione

| Colore | Significato |
|---|---|
| Verde | Scorrimento verificato |
| Giallo | Rallentamento leggero |
| Arancione | Traffico intenso |
| Rosso | Coda |
| Rosso scuro | Traffico quasi fermo |
| Nero con simbolo | Chiusura |
| Grigio | Dati insufficienti |

Accompagnare i colori con simboli, testi o tratti distinti. Ripetere l'avviso soltanto se cambia un'informazione importante per il conducente.

## Rete

Preferire filtri geografici sul percorso e sulle deviazioni plausibili, compressione e risposte condizionali. Rispettare la frequenza della fonte. In caso di errore distanziare i tentativi e continuare con le altre fonti disponibili o il [routing locale](ROUTING.md).
