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

Impronte del certificato di firma PiMaps (dalla release dev-29). La build pubblica usa la stessa chiave, quindi le
impronte sono le stesse per tutte le release:

```
SHA-256: 9b0b1e0c8005345014fc0896df2f87d3165d01ca99af61aea9c544172be6421f
SHA-1:   6f100dd784c71012825d891afedcc969bafe91ba
```

Per [AppVerifier](https://github.com/soupslurpr/AppVerifier):

```
app.pimaps
9B:0B:1E:0C:80:05:34:50:14:FC:08:96:DF:2F:87:D3:16:5D:01:CA:99:AF:61:AE:A9:C5:44:17:2B:E6:42:1F
```

Le build di sviluppo attuali si installano come `app.pimaps.dev`, con lo stesso certificato.

*English: every official release is signed with the PiMaps certificate. The fingerprints are computed by the build
workflow with `apksigner verify --print-certs` and also written in each release's notes; compare them with the
command above before installing. The public build is signed with the same key, so the fingerprints above are the same
for every release.*
