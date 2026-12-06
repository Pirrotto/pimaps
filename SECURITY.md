# Sicurezza di PiMaps / PiMaps security

## Segnalare una vulnerabilità

Non aprire una issue pubblica per i problemi di sicurezza. Usa la segnalazione privata di GitHub:

1. vai su <https://github.com/Pirrotto/pimaps/security>;
2. scegli **Report a vulnerability** (*Private vulnerability reporting*);
3. descrivi il problema, la versione di PiMaps e come riprodurlo.

Risponderò appena possibile. PiMaps è un progetto indipendente: i problemi che riguardano il codice di CoMaps vanno
segnalati anche al progetto CoMaps.

*English: do not open a public issue for security problems. Use GitHub's private vulnerability reporting at
<https://github.com/Pirrotto/pimaps/security> → "Report a vulnerability", with the PiMaps version and the steps to
reproduce.*

## Verificare l'APK / Verifying the APK

Ogni release ufficiale è firmata con il certificato PiMaps. Le impronte vengono calcolate dal workflow di build con
`apksigner verify --print-certs` e scritte anche nelle note di ogni release. Prima di installare puoi confrontarle:

```
apksigner verify --print-certs PiMaps.apk
```

`apksigner` fa parte degli Android SDK build-tools (`$ANDROID_HOME/build-tools/<versione>/apksigner`). Le righe da
confrontare sono quelle con `certificate SHA-256 digest` e `certificate SHA-1 digest` (per esempio
`V2 Signer: certificate SHA-256 digest: …`).

Impronte del certificato di firma PiMaps (da riempire alla prima build pubblica, copiandole dalle note della
release `public-N` o dall'output del comando qui sopra):

```
SHA-256: (da riempire alla prima build pubblica)
SHA-1:   (da riempire alla prima build pubblica)
```

Con [AppVerifier](https://github.com/soupslurpr/AppVerifier) usa il nome del pacchetto e l'impronta SHA-256 con i due
punti, nello stesso formato dell'output di `apksigner`.

*English: every official release is signed with the PiMaps certificate. The fingerprints are computed by the build
workflow with `apksigner verify --print-certs` and also written in each release's notes; compare them with the
command above before installing. The values above are filled in at the first public build.*
