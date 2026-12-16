# Sicurezza

## Firma delle release

Ogni APK di PiMaps è firmato con la stessa chiave della PiMaps precedente (fork di CoMaps), con
l'identificativo Android `app.pimaps.dev`. Per questo un nuovo APK si installa come aggiornamento e
conserva dati, impostazioni e permessi. La chiave privata è solo nei Secrets di GitHub e non è mai
nel repository.

La compilazione (`.github/workflows/build-next.yml`) si ferma se il certificato dell'APK non è
quello qui sotto. La riga con `SHA-256:` è letta dal workflow: non cambiarne il formato.

```
SHA-256: 9b0b1e0c8005345014fc0896df2f87d3165d01ca99af61aea9c544172be6421f
SHA-1:   6f100dd784c71012825d891afedcc969bafe91ba
```

Per controllare un APK prima di installarlo:

```
apksigner verify --print-certs PiMaps-<versione>-arm64-v8a.apk
```

`apksigner` fa parte degli Android SDK build-tools. La riga da confrontare è
`Signer #1 certificate SHA-256 digest`.

Per [AppVerifier](https://github.com/soupslurpr/AppVerifier):

```
app.pimaps.dev
9B:0B:1E:0C:80:05:34:50:14:FC:08:96:DF:2F:87:D3:16:5D:01:CA:99:AF:61:AE:A9:C5:44:17:2B:E6:42:1F
```

## Segnalare un problema di sicurezza

Usa la segnalazione privata delle vulnerabilità di GitHub (scheda *Security* del repository,
*Report a vulnerability*). Non aprire issue pubbliche per problemi di sicurezza.

*English: every PiMaps release is signed with the certificate above (package `app.pimaps.dev`).
Report vulnerabilities privately through GitHub's "Report a vulnerability".*
