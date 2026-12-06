# Contribuire a PiMaps / Contributing

*English below.*

## Issue e pull request

- **Problemi e idee**: apri una issue su <https://github.com/Pirrotto/pimaps/issues/new/choose> con il modello giusto
  (segnalazione problema o richiesta funzione). Non incollare log con dati personali: i log esportati dall'app sono
  già ripuliti.
- **Pull request**: una modifica per pull request, descritta in poche righe. Controlla che passino i workflow
  "Quick Java/resources check" e "Core tests (C++)".
- **Sicurezza**: non aprire issue pubbliche, segui [SECURITY.md](SECURITY.md).

## Stile del codice

- Segui lo stile esistente: `.clang-format` per C++, le regole in [docs/JAVA_STYLE.md](docs/JAVA_STYLE.md) per Java.
- Ogni modifica al codice che arriva da CoMaps è segnata con un commento che inizia con `PiMaps:` e spiega il
  perché. Così si riconosce subito cosa è di PiMaps quando si importano gli aggiornamenti.
- Tocca il codice di CoMaps il meno possibile: preferisci nuove classi `PiMaps*` e piccoli punti di aggancio.
- Non rinominare package (`app.organicmaps`), namespace, classi o file di CoMaps: servono per importare gli
  aggiornamenti senza conflitti.
- Nessuna chiave o segreto nel codice: la chiave TomTom la mette l'utente, gli id OAuth arrivano dai secret del
  repository.

## Importare gli aggiornamenti da CoMaps

1. Avvia il workflow **Import CoMaps upstream** (Actions → *Import CoMaps upstream* → *Run workflow*, ramo o tag di
   CoMaps, di solito `main`). Copia CoMaps nel ramo `upstream`, con i file di PiMaps (README, SECURITY,
   CONTRIBUTING, PRIVACY) al loro posto, NOTICE e CONTRIBUTORS di CoMaps con l'intestazione PiMaps di
   `docs/pimaps/` in cima, `.forgejo/` spostato in `docs/upstream-forgejo/` e senza `funding.json`.
2. In locale: `git fetch origin && git checkout -b sync-upstream main && git merge origin/upstream`.
3. Risolvi i conflitti tenendo le parti segnate `PiMaps:`; poi fai girare i due workflow di controllo.
4. Apri una pull request da `sync-upstream` verso `main`.

---

## English

- **Issues and ideas**: <https://github.com/Pirrotto/pimaps/issues/new/choose>. Do not paste logs with personal data;
  logs exported by the app are already cleaned. Security problems: see [SECURITY.md](SECURITY.md).
- **Pull requests**: one change per pull request; the "Quick Java/resources check" and "Core tests (C++)" workflows
  must pass.
- **Style**: keep the existing style (`.clang-format`, [docs/JAVA_STYLE.md](docs/JAVA_STYLE.md)); mark every change
  to CoMaps code with a `PiMaps:` comment; touch CoMaps code as little as possible; never rename CoMaps packages,
  namespaces, classes or files; no keys or secrets in the code.
- **Importing CoMaps**: run *Import CoMaps upstream* (it fills the `upstream` branch with the PiMaps README,
  SECURITY, CONTRIBUTING and NOTICE kept, `.forgejo/` moved to `docs/upstream-forgejo/` and no `funding.json`), then
  merge `origin/upstream` into a branch from `main`, keep the `PiMaps:` parts in conflicts, run the checks and open a
  pull request.

Il vecchio documento per i contributori di CoMaps resta in [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md).

## Translations

PiMaps texts and how to translate or review them: [docs/pimaps/TRANSLATIONS.md](docs/pimaps/TRANSLATIONS.md).
