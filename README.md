# \# oc-remote-wg-android (OC Remote WG)

# 

# !\[OC Remote WG](docs/oc-remote-wg-hero.png)

# 

# !\[How it works](docs/oc-remote-wg-how.png)

# 

# Android app for \*\*OC WireGuard\*\* (the OpenCreator plugin for the Flashforge Creator 5):

# WireGuard built in + the printer page, nothing else to install or configure.

# 

# 1\. On the printer page `http://<SoC IP>:8792` create a user and show its QR code.

# 2\. In the app: \*\*Scan QR\*\* (or QR from image / .conf file / paste), give the printer a name.

# 3\. Tap the printer: the VPN starts and the page opens. What you see depends on the role

# &#x20;  the admin gave you: viewer (live), operator (live + pause/cancel/reprint),

# &#x20;  full control (+ Mainsail), admin (+ users and QR codes).

# 

# Closing the app (Back from the list) closes the VPN. \*\*Disconnect\*\* closes it at once.

# 

# \## Build

# 

# No Android Studio needed: every push builds the APK with GitHub Actions

# (tab \*Actions\* → last run → artifact `oc-remote-wg-apk`). A tag `v0.1.0` also publishes it in \*Releases\*.

# The APK is signed with the key in `app/ocremote.jks`, so new builds install over the old one.

# 

# WireGuard: `com.wireguard.android:tunnel` (userspace Go backend, no root). QR: ZXing.

