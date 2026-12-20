# oc-remote-wg-android (OC Remote WG)

![OC Remote WG](docs/oc-remote-wg-hero.png)

![How it works](docs/oc-remote-wg-how.png)

Android app for **OC WireGuard** (the OpenCreator plugin for the Flashforge Creator 5):
WireGuard built in + the printer page, nothing else to install or configure.

**Download the APK:** [Releases](https://github.com/pappicio/oc-remote-wg-android/releases) (Android 8.0 or newer;
not on the Play Store, so allow installing from this source when Android asks).

## Needed on the printer: the OC WireGuard plugin

The app talks to the **OC WireGuard** plugin running on the Creator 5:
https://github.com/pappicio/oc-wireguard

Install it on the Creator 5 (SoC) from an SSH shell:

```sh
oc-plugin install https://github.com/pappicio/oc-wireguard.git
```

In tunneled mode the installer also sets up the SBC part over SSH (one password).
Then, once:

1. Static IP (or DHCP reservation) on the Creator 5 and on the SBC.
2. Router: forward **UDP 51820** from WAN to the Creator's IP.
3. Open `http://<SoC IP>:8792`, create the admin, set your public IP or a DDNS service as Endpoint.

## Use the app

1. On the plugin page `http://<SoC IP>:8792` create a user, choose its role and show its QR code.
2. In the app: **Scan QR** (or QR from image / .conf file / paste), give the printer a name.
3. Tap the printer: the VPN starts and the page opens. What you see depends on the role
   the admin gave you: viewer (live), operator (live + pause/cancel/reprint),
   full control (+ Mainsail), admin (+ users and QR codes).

Closing the app (Back from the list) closes the VPN. **Disconnect** closes it at once.

## Screenshots

**The app** (full control role, tunneled mode): camera, print status, Mainsail button

<img src="docs/app-full-control.png" width="320">

**The OC WireGuard plugin page on the Creator 5** (admin, `http://<SoC IP>:8792`):
users with roles and QR codes, settings, firewall status.
This page belongs to the plugin, not to the app: install the plugin first (see above).

![OC WireGuard plugin page on the Creator 5](docs/plugin-admin.png)

## Build

No Android Studio needed: every push builds the APK with GitHub Actions
(tab *Actions* → last run → artifact `oc-remote-wg-apk`). A tag `v0.1.0` also publishes it in *Releases*.
The APK is signed with the key in `app/ocremote.jks`, so new builds install over the old one.

WireGuard: `com.wireguard.android:tunnel` (userspace Go backend, no root). QR: ZXing.
