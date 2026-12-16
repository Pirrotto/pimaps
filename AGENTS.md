# Regole di sviluppo per PiMaps

Leggi la [visione](docs/PIMAPS_VISION.md), la [roadmap](docs/ROADMAP.md) e le specifiche pertinenti. Rispondi al proprietario in italiano.

## Prima di intervenire

Senza autorizzazione esegui solo analisi e verifiche in sola lettura. Non avviare strumenti che generano file, cache o artefatti durante queste analisi.

1. Controlla lo stato del progetto, il branch e la cartella di lavoro. Preserva le modifiche esistenti.
2. Spiega il problema, l'obiettivo e la soluzione proposta.
3. Elenca i file interessati, le operazioni, le dipendenze, i rischi e le verifiche previste.
4. Mostra un'anteprima quando possibile, anche per modifiche grafiche o di codice.
5. Chiedi e attendi il consenso esplicito del proprietario prima di apportare qualsiasi modifica.

## Ambito dell'autorizzazione

L'approvazione vale solo per le operazioni presentate e accettate. Chiedi nuovamente prima di ampliare l'intervento. Sono soggetti ad approvazione anche creazione, modifica o eliminazione di file, installazioni, configurazioni, operazioni sui branch, compilazioni, generazione APK, commit, push, pubblicazioni e attivazione di servizi esterni.

La PiMaps precedente (fork di CoMaps) resta intatta nel ramo `classic`. Non eliminare funzionalità senza autorizzazione. Un permesso di modifica non include automaticamente il commit o il push.

## Identità dell'app

- PiMaps (ex PiMaps Next) sostituisce la PiMaps precedente: applicationId `app.pimaps.dev`, nome "PiMaps", namespace Kotlin `app.pimaps.next`.
- Firma solo con la chiave della PiMaps precedente (Secrets `PIMAPS_KEYSTORE_B64` e `PIMAPS_KEYSTORE_PASSWORD`); certificato in `SECURITY.md`. Non cambiare chiave né applicationId: l'app installata non si aggiornerebbe più.
- versionCode = 30 000 000 + numero di build, sempre crescente.
- Non cancellare dati dell'utente senza conferma esplicita nell'app.

## Vincoli tecnici

- Nessuna dipendenza operativa da altre app di navigazione, dai loro repository o dai loro servizi proprietari. Restano esclusi CoMaps, Organic Maps, MAPS.ME e TomTom.
- Codice applicativo originale. Rispetta licenze, attribuzioni e condizioni di distribuzione di librerie e dati.
- Nessun server proprietario, account, registrazione, chiave richiesta, abbonamento, pubblicità o telemetria commerciale.
- Dai priorità a leggerezza, fluidità, stabilità, precisione, uso offline e protezione dei dati.

## Resoconto

Documenta le decisioni, le modifiche autorizzate, le verifiche svolte e i problemi aperti. Se la scrittura di file non è autorizzata, riferisci in chat. Distingui le proposte dalle funzioni implementate, dai test eseguiti e dalle prove su strada. Non dichiarare risolto un problema senza una verifica adeguata.
