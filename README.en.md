<div align="center">

# Servidor FTP — Android FTP/FTPS Server

**A native FTP/FTPS server for Android.** Reach every file on your phone from any
computer on the network — no cloud, no cable, no account anywhere.

[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Android 7+](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-3DDC84.svg)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF.svg)](https://kotlinlang.org)
[![APK 1.4 MB](https://img.shields.io/badge/APK-1.4%20MB-lightgrey.svg)](#install)
[![No FTP dependencies](https://img.shields.io/badge/protocol-written%20from%20scratch-orange.svg)](#the-protocol-is-written-from-scratch)

[Português](README.md) · [Install](#install) · [Security](#security) · [Tests](#tests) · [Engineering notes](#engineering-notes)

</div>

<div align="center">
<img src="docs/tela-principal.png" width="270" alt="Main screen showing the server address"/>
<img src="docs/tela-configuracoes.png" width="270" alt="Settings"/>
<img src="docs/tela-registro.png" width="270" alt="Live FTP command log"/>
</div>

> **Note:** the app's interface is in Brazilian Portuguese. The FTP protocol
> itself is language-neutral, so any client in any language works fine.

---

## Why it exists

The Android FTP servers on the app stores cover the basics but stumble exactly
where it hurts: they drop mid-transfer on large files, mangle accented
filenames, send the password in cleartext with no alternative offered, and get
killed in the background on recent Android versions, which tightened
foreground-service rules considerably.

This one fixes those four things and implements the protocol itself, with no
third-party FTP library.

## Features

- **Full storage access** — list, browse, download, upload, rename, move, create
  and delete. Including deleting a non-empty directory, which plain FTP has no
  command for and most servers refuse.
- **Explicit FTPS (`AUTH TLS`)** over TLS 1.3, protecting both the control and
  data channels. The self-signed certificate is generated once and kept stable,
  with its SHA-256 fingerprint shown on screen so you can pin it in your client.
- **It stays up.** A `specialUse` foreground service — the only type without a
  duration cap on Android 15+ — plus CPU and Wi-Fi wake locks. Survives screen
  off and being swiped out of recents.
- **Resumable transfers** (`REST`), passive and active mode, configurable
  passive port range.
- **Real UTF-8**: accents, spaces, CJK and emoji in filenames, nothing mangled.
- **Listens on every interface** — Wi-Fi, hotspot, USB tethering, VPN and mobile
  data, with each address listed and labelled on screen.
- **Live protocol log** of every command and reply, handy for debugging an odd
  client. The password never appears in it.
- A single universal 1.4 MB APK, no native code, Android 7 through 16.

## Install

Grab the APK from [**Releases**](../../releases) and open it on the phone.
Android will ask you to allow "install unknown apps" for your file manager —
normal for anything outside the Play Store.

Over a cable:

```bash
adb install -r servidor-ftp-1.0.apk
```

### First run

1. Tap **Conceder** (Grant) on the red notice. That opens Android's "All files
   access" screen. Without it the server only sees the app's private folder.
2. Tap **Gerar nova** (Generate new) to set your password.
3. Tap **Ignorar otimização de bateria** (Ignore battery optimisation).
   Otherwise Samsung, Xiaomi and friends will kill the service after a few hours.
4. **Iniciar servidor** (Start server). Tap the address to copy it.

Then use the address, username and password in any client: FileZilla, WinSCP,
Cyberduck, `lftp`, or by typing `ftp://192.168.0.15:2121` straight into the
Windows or Linux file explorer.

## Security

FTP dates from 1971, when nobody was picturing airport Wi-Fi. Taking that
seriously took some care:

- **The password is random from the very first run.** An install never starts
  wide open waiting for you to remember to close it.
- **Constant-time password comparison**, plus a 1.5 s delay on every failed
  attempt. That drops the achievable guess rate to a level where brute force
  stops being worth anyone's time.
- **Directory jail, and it's tested.** Every path is canonicalised before any
  access — `../../../..` stops at the root, and a symlink pointing outside is
  refused. Both cases have automated tests.
- **The password never reaches the log.** `PASS` shows up as `PASS ***` (visible
  in the third screenshot).
- **Stable TLS identity.** The certificate is generated once and stored in a
  PKCS#12 in the app's private storage, so the fingerprint doesn't change on
  restart — that fingerprint is what stands in for a certificate authority here.

**FTP without TLS puts your password on the wire in the clear.** On your home
network that's an acceptable trade. On café, hotel or airport Wi-Fi, turn on
**Exigir FTPS** (Require FTPS).

## On reaching it over mobile data

The server **does listen on every interface**, mobile data included. Verified on
the device: with Wi-Fi off, the socket is still on `*:2121` and the phone holds
an address on `rmnet_data0`.

The limit isn't the app, it's the carrier. The address they hand out looks like
`10.37.89.46` — a private address inside their CGNAT. Nobody on the internet can
open a connection to it, because it doesn't exist outside the carrier's network.
**No FTP app gets around this**, and be suspicious of any that claims otherwise.

What actually works:

1. **A VPN across your own devices** — Tailscale, ZeroTier or WireGuard. Each
   device gets a stable private address that works from anywhere on earth. The
   server picks it up automatically and lists it labelled "VPN". It's also far
   safer than exposing FTP to the open internet. This is the recommended route.
2. **The phone's own hotspot** — anything that joins it reaches the server
   directly.
3. **A public IP**, if your carrier offers one: fill in the "external IP" field
   and forward the port.

## Tests

A 35-check suite run against real hardware, not an emulator. Executed on a
**Galaxy S25 Ultra (SM-S938B, Android 16 / SDK 36)**:

```bash
python3 teste/teste_ftp.py 192.168.0.15 2121 android YOUR_PASSWORD
```

| Check | Result |
|---|---|
| 3 MB upload / download, SHA-256 verified | 16.7 / 14.4 MB/s |
| Same with the screen off | 8.3 / 10.3 MB/s, intact |
| App backgrounded and swiped from recents | service survives |
| Explicit FTPS including `PROT P` on the data channel | TLS 1.3 |
| `REST` — resuming an interrupted download | byte-exact |
| Filenames with accents, spaces, Japanese and emoji | preserved |
| Root escape via `../../..` and via `SIZE` outside the tree | blocked |
| Active mode (`PORT`) and 4 concurrent clients | ok |
| Deleting a non-empty directory | ok, recursive |
| Wrong password | rejected |

**35 of 35 passing.**

## Engineering notes

Four decisions worth explaining, because none of them is the obvious one.

### The protocol is written from scratch

No FTP library. Apache FTPServer would drag MINA along and several megabytes
into an app that is 1.4 MB in total, and it assumes a filesystem model that
isn't Android's. `FtpSession.kt` implements RFC 959 plus the extensions clients
actually use today: 3659 (`MLSD`/`SIZE`/`MDTM`/`REST`), 2428 (`EPSV`/`EPRT`),
2640 (UTF-8) and 4217 (FTPS).

### An X.509 certificate assembled as raw DER

Android exposes no public API for minting a self-signed certificate, and the
default answer would be BouncyCastle — megabytes to produce one certificate.
`SelfSignedCert.kt` writes the ASN.1 by hand: ~150 lines instead of a whole
dependency. Worth a read if you've never seen a certificate built byte by byte.

### `specialUse` rather than `dataSync`

Android 15 caps `dataSync` foreground services at 6 hours per day. An FTP server
needs to stay up indefinitely, so the correct type is `specialUse`, which has no
cap. That's the difference between the server surviving the night and not.

### The bug that only shows up once TLS is on

Worth recording, because it's the kind of thing an automated test catches and a
code review does not. The first version performed the data-channel TLS handshake
**before** sending `150` to the client. But the client waits for that `150`
before sending its `ClientHello`. Both ends sat waiting for each other until the
timeout fired.

With plain FTP nothing showed — every test passed. The fix was splitting
`openDataConnection()` (accept the socket) from `secureData()` (wrap it in TLS),
with the `150` in between.

## Building

Needs JDK 17 and the Android SDK (platform 35). Gradle comes via the wrapper.

```bash
git clone https://github.com/caducosilva/servidor-ftp-android.git
cd servidor-ftp-android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew assembleDebug
```

For a signed release, create your own key and an `app/keystore.properties`
pointing at it:

```bash
keytool -genkeypair -v -keystore app/my-key.jks -alias release \
  -keyalg RSA -keysize 4096 -validity 10950 -storetype PKCS12

cat > app/keystore.properties <<'EOF'
storeFile=app/my-key.jks
storePassword=YOUR_PASSWORD
keyAlias=release
keyPassword=YOUR_PASSWORD
EOF

./gradlew assembleRelease
```

`.gitignore` already blocks `*.jks` and `keystore.properties` — a signing key
never belongs in a repository.

## License

[MIT](LICENSE) — use, modify and redistribute freely, including commercially.
Just keep the copyright notice.

## Author

**Carlos Eduardo**
[GitHub @caducosilva](https://github.com/caducosilva) · [Instagram @caducosilva](https://www.instagram.com/caducosilva/)

If this was useful, a ⭐ helps other people find it.
