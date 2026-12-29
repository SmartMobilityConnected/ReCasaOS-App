# ReCasaOS for Android

**Beta** · Android 8.0 and up · [Download the APK](https://github.com/SmartMobilityConnected/ReCasaOS-App/releases/download/v1.0.1-beta.5/ReCasaOS-1.0.1-beta.5.apk) · [GitHub release](https://github.com/SmartMobilityConnected/ReCasaOS-App/releases/tag/v1.0.1-beta.5)

Manage your ReCasaOS NAS from your phone. Check system health, install services from the App Store, change server settings and move files between your NAS and Android storage.

The APK bundles the ReCasaOS dashboard and runs it inside Android System WebView. Android handles navigation, network changes, file access and the app lock. You need a reachable ReCasaOS server and an account on it. The app comes with no preset server, account or NAS certificate.

<p align="center">
  <img src="docs/home.png" width="31%" alt="Mobile dashboard with system widgets and app tiles">
  <img src="docs/files.png" width="31%" alt="File manager with NAS and phone storage">
  <img src="docs/phone.png" width="31%" alt="The same Files grid on Android storage">
</p>

*The dashboard, NAS and phone storage with sample data.*

## Connect your server

1. Download the **APK** from [Releases](https://github.com/SmartMobilityConnected/ReCasaOS-App/releases). Open it on your phone and allow installation from the download app if Android asks.
2. Enter your NAS address in **NAS-Adresse im WLAN**. Use the root address, for example `https://nas.example.org`, with a port if needed. Leave out paths and credentials. A bare host uses HTTPS.
3. Optionally add a second address under **Mobile Daten**. Leave it empty to use the same address everywhere. For Tailscale, connect the VPN on your phone first.
4. Tap **Verbinden** and sign in to your server. To change addresses later, open **Einstellungen → Verbindung**. You can also reach the connection form from the login screen.

Use HTTPS. Explicit HTTP addresses send your login details and data unencrypted. Different server origins keep separate sessions, so you may need to sign in once at each address.

### Self-signed NAS certificates

Android-trusted certificates work without extra steps. If your NAS uses a self-signed HTTPS certificate, the app may show **Zertifikat nicht bestätigt** before sign-in.

1. Tap **Zertifikat prüfen**. Get the SHA-256 fingerprint independently from your NAS or its administrator through a trusted channel.
2. Compare all 64 characters. Cancel if you cannot verify the fingerprint or if any character differs. If the certificate covers both configured addresses, you can optionally select the second address too.
3. Select **Der Fingerabdruck stimmt überein** and tap **Speichern**. The app saves the certificate locally for the selected addresses. Then sign in.

The certificate must be valid and list the exact IP address or hostname in its subject alternative names. If it changes, verify the replacement independently. To remove an old approval for the active address, use **Verbindung → Gespeichertes Zertifikat → Entfernen**, then check the new fingerprint. A certificate issued by a private CA is a different case. Ask your administrator for a certificate chain trusted by Android.

## Update the Android app

If you use Beta 1 or cannot sign in to Beta 2, download the APK above and install it over the existing app to preserve your settings. After sign-in, you can update from **Einstellungen → Aktualisierungen → Android-App**.

1. Tap **Auf GitHub prüfen** to look for newer releases, including betas.
2. Tap **Update herunterladen**. The app downloads the APK from GitHub and checks its SHA-256 digest, package name, version and signing certificate.
3. Tap **Jetzt installieren**. If prompted, allow ReCasaOS Beta to install apps from this source, then confirm the installation in Android.

Checking is manual. No NAS credentials or server addresses are sent to GitHub. The Android app update runs separately from server and module updates. Read-only NAS accounts can also update the phone app.

## What you can do

| In the app | Available controls |
| --- | --- |
| Dashboard | Check system widgets including upload and download rates, resize and reorder tiles, organize favorites and reorder or hide bottom navigation items in Display settings. Settings stays accessible. |
| App Store | Browse the catalogue, review details and install apps. Close the store from its header or use Android Back. |
| Files | Browse the NAS, phone storage and available SD cards. Copy or move files and folders, upload and download. |
| Settings | Manage the server using the dashboard controls available to your account. Search settings to find mobile options alongside server options. |
| Connection | Switch automatically between Wi-Fi and mobile data, choose a fixed address or enable fallback when Wi-Fi cannot reach the server. |
| App lock | Set a local password, choose when the app locks and optionally enable biometric unlock on compatible devices. |

### Android features

- Under **Verbindung → NAS verwalten**, add named NAS profiles with separate Wi-Fi and mobile addresses. Login sessions belong to each origin. Removing a profile keeps its saved login.
- Use **Anzeige → Android-Widgets** to add system or network widgets. They show the last dashboard reading and its timestamp. Tap to reopen the dashboard.
- Under **Konten und Zugriff**, turn on **Kritische Aktionen** to require biometric confirmation for shutdown, restart, file deletion, emptying the trash and cross-storage moves. This controls actions in this app. Server permissions still apply.
- Enable **Android-Dateizugriff** in the same category to expose DATA in the Android document picker. Open existing files or create new files and folders. New files upload on close. Access ends when the session changes or the process exits. With app lock enabled, background access is suspended.
- Select files in another app and use **Share → ReCasaOS Beta**. Choose a destination under DATA and confirm the server and folder.
- Open **Übertragungen** in the Files sidebar or Connection settings to pause, resume or cancel Android copy, move and share jobs. The foreground service can continue while you use other apps. Jobs and history are held in memory and do not survive process termination. The original dashboard uploader and server-side tasks retain their own controls.

### Files on your phone

Open the **Files** sidebar and choose a location under **Standort**. Switch between **NAS**, **Handyspeicher** (phone) and any mounted SD card. All three use the ReCasaOS file browser. Use the eye to show or hide dotfiles, the arrows to sort by name, size, type or modification date and the view button to switch between grid and list. Tap an image, video, audio file or PDF to preview it in the app. Preview downloads the file into private cache first and needs sufficient free space and a compatible Android decoder. Use the circles to select items, choose copy or move, switch to your destination and paste. Check the transfer summary before confirming.

Local folders are rendered on the device in an isolated copy of the bundled file browser. NAS services such as shared folders and the NAS recycle bin only apply to server files. Deleting a local item permanently removes it after confirmation.

Android limits which folders apps can access. Pick a folder with the system picker or grant the optional all-files permission on supported devices for broader file management. Camera and microphone access are requested for web apps that need them. The local lock protects access on this phone. Your NAS account still determines which server operations are available.

## Beta scope

- The mobile controls and initial setup are currently in German. Dashboard translations depend on the bundled UI.
- This build targets [ReCasaOS CasaOS-UI v0.4.365](https://github.com/ReCasaOS/CasaOS-UI/tree/v0.4.365). Available services and administration features depend on your server version, permissions and installed apps.
- Keep Android System WebView up to date. Hardware-specific storage, VPN routing and biometrics may vary between devices.
- [Report an issue](https://github.com/SmartMobilityConnected/ReCasaOS-App/issues) with your Android and ReCasaOS versions and steps to reproduce it. Remove server addresses, personal files and credentials from screenshots and logs.

## Build from source

Use Git, JDK 17, Android SDK 36 with Build Tools 36.0.0, Gradle 8.14.5, Python 3.10+ and Node.js 22.12+ with npm. Set `ANDROID_HOME` and add the tools to your path. The build downloads the dashboard revision and pnpm version pinned in [APP_PROJECT.json](APP_PROJECT.json). It checks the upstream commit before applying the mobile changes.

On Windows with PowerShell 7.2 or newer, run from the repository root.

```powershell
./android/Build.ps1 -Variant staging
```

This runs local Java and JavaScript checks, assembles the dashboard and verifies the test-signed APK in `android/app/build/outputs/apk/staging/`. To create an unsigned release build on any platform, run the following commands and sign the resulting APK with your own Android signing key.

```sh
python -B android/dashboard/prepare.py
gradle -p android :app:assembleRelease :app:lintRelease
```

For the optional certificate tests, put OpenSSL 3 on your path. After the release build, run these commands from the repository root in PowerShell. The tests generate temporary certificates in memory and do not contact your NAS.

```powershell
$sdk = Join-Path $env:ANDROID_HOME 'platforms/android-36/android.jar'
$classes = (New-Item _work/checks -ItemType Directory -Force).FullName
$src = 'android/app/src/main/java/local/recasaos/mobile'
$config = 'android/app/build/generated/source/buildConfig/release/local/recasaos/mobile/BuildConfig.java'
javac -encoding UTF-8 -cp $sdk -d $classes "$src/Endpoint.java" "$src/ServerTrust.java" $config android/test/CertificateChecks.java
java -cp ($classes + [IO.Path]::PathSeparator + $sdk) local.recasaos.mobile.CertificateChecks
```

## Credits

The Android app adapts the [ReCasaOS dashboard](https://github.com/ReCasaOS/CasaOS-UI) and its icon for mobile use. The upstream [license](third_party/CasaOS-UI/LICENSE) and [notice](third_party/CasaOS-UI/NOTICE) are also packaged in the APK. This is a community Android client.
