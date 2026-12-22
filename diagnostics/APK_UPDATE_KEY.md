# One fixed key, so a new APK installs over the old one

Cause: every GitHub build made its own throw-away debug key, and Android refuses to update an app signed with another key.

- `app/build.gradle.kts` uses the key given by the environment variables `APK_KEYSTORE_FILE` and `APK_KEYSTORE_PASSWORD`; without them it uses the default debug key as before.
- `.github/workflows/midi-song-quick-apk.yml` reads one repository secret, `APK_SIGNING_KEY` = `password:base64 of the PKCS12 file`. The build page says which key was used. A damaged secret stops the build instead of silently using another key.
- The key is not in this repository (it is public) and must never be committed.
- SHA-256 of the public certificate: `FD:BF:C5:9A:80:89:38:3C:CB:5C:28:1D:86:3D:98:C2:31:A2:6C:C2:69:96:C7:8B:F7:77:B3:E0:35:70:4A:13`
- The first APK with this key still needs one uninstall. After that, updates keep the app data.
