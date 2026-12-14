# Prestazioni e consumi

## Obiettivi da misurare

| Indicatore | Obiettivo iniziale |
|---|---:|
| APK per architettura, esclusi pacchetti facoltativi | < 80 MB |
| Avvio a freddo fino alla mappa utilizzabile | < 2 s |
| Fluidità ordinaria su dispositivo compatibile | 60 fotogrammi/s |
| Modalità Eco | 30 fotogrammi/s |
| Memoria del processo durante la navigazione ordinaria | < 300 MB |
| Ricalcolo locale sugli itinerari di riferimento | < 2 s |
| Rete con mappe locali e traffico attivo | ≤ 10 MB/ora |
| Attività superflue in background | Nessuna |

## Metodo di prova

Registrare modello, versione Android, versione dell'app, dati geografici, percorso, condizioni di rete e temperatura iniziale. Ripetere le prove su un telefono meno potente e su uno di riferimento, anche con Android Auto. Distinguere avvio a freddo da riapertura e ricalcolo breve da viaggio internazionale.

Riportare mediana e 95° percentile dei tempi, fotogrammi in ritardo, memoria PSS compresi i picchi, byte trasferiti, consumo della batteria e temperatura. Separare il download iniziale dai consumi durante la guida. Verificare che i lavori periodici si fermino a navigazione terminata.

## Strategie

Caricare progressivamente le aree visibili, limitare le cache e spostare calcoli e accessi ai dati fuori dal thread dell'interfaccia. Usare la GPU per il rendering. Evitare richieste duplicate e interrompere i calcoli superati da un itinerario più recente.

In modalità Eco o in caso di surriscaldamento ridurre frequenza di rendering, animazioni, trasparenze, effetti e oggetti 3D. Preservare posizione, tempestività delle manovre e avvisi importanti.
