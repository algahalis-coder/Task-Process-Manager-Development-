# Task Process Manager

**English** | [Bahasa Indonesia](README.id.md)

An Android app for viewing and managing the processes on your phone, like Task Manager on a computer.
Built with Kotlin, Jetpack Compose and Shizuku. Designed and built entirely from a phone, without a PC.

- Languages: English and Indonesian (follows the phone language by default, can be changed in Settings).
- Android 11 (API 30) and above.
- Principle: the app is meant for reasonable use. Features that change the system have safeguards and a way to undo them.
  **Other apps, including Mini Apps, never get Shizuku or ADB access through Task Process Manager.**

## Core features

### Processes
- Process list as a tree, with two views (Settings): **App Tree** (default) and **Real Tree**.
- Each row shows its own CPU and RAM, colored by usage. The whole table scrolls sideways together.
- User apps are shown with their name and icon. You can give any process your own label.
- Double-tap or long-press menu: Kill Process, Kill Process Tree, Process Properties.
- The app cannot kill itself, and system processes cannot be killed.
- **Total Usage** bar on the Process page: CPU, Memory, Graphics, Disk and Network.

### Other pages
- **Process Detail**, **Service**, **Background Process** and **Log**.
- **Background Process** has a per-app **Mode** (Efficiency, Sleeping, Frozen, Free, Normal), with safeguards and a way to restore.
- **Performance Phone**: usage charts and an **Audio** tab (output and input devices, volume, and a sound level meter with a dB number). The Audio tab is read-only and changes nothing.
- Optional columns: disk read/write and per-app network, plus PSS.

### Supporting features
- **App Dictionary**: your own descriptions and info for apps, plus a built-in dictionary.
- **Logs** are saved in `/Task Process Manager/log/`. Old logs move to TMP automatically, then get deleted.
- **Backup** and app lock.
- **Lite / Normal mode** to save power.
- **New Task**: a view-only folder browser (preview) where Mini Apps are created.

## Mini Apps

A Mini App is an HTML page that runs as a small app inside Task Process Manager.

- Create one from an `.html` or `.packhtml` file with **Make App** in New Task. Up to 3 Mini Apps can run at the same time.
- Each Mini App has its own local address (`https://<code>.taskpro.localhost/...`) served only by Task Process Manager.
  Its data is separate from other Mini Apps, and no server or port is opened.
- **Per-app permissions**, revocable at any time: Internet (one site per app), Storage (read-only), Media (photo picker) and Notifications.
- **`TPM` bridge** for local pages: normal, background, info and silent notifications, and a **media notification** (with cover art),
  read-only process info, Events, and **Restore App Session** after the app was closed improperly.
- **Update Mini App** with version history, and rollback to a previous version.
- Built-in **downloads**: 10 parallel segments, a queue and automatic resume.
- Picture-in-picture (PiP), keep screen on, orientation, and per-app **Web Audio: Normal / Low Latency**.
- **Events** are recorded per app (major and minor) and cleaned up automatically.
- **APC (App Policies Connections)**: data exchange with other apps through code pairing and your approval.
  Data only, never system commands.

## Using the process features

1. Install the Shizuku app and start it through Wireless debugging (Android 11+) or ADB.
2. Open Task Process Manager and grant the Shizuku permission when asked.
3. To save logs, enable "All files access" in Settings.

## Building the APK through GitHub (no PC)

1. Upload the whole content of this folder to a GitHub repository (branch `main`).
2. Open the **Actions** tab. The **Build APK** workflow runs automatically (about 5 minutes).
   You can also run it manually with **Run workflow**.
3. When it turns green, open the **Releases** page of the repository. `app-debug.apk` is there.
4. Download and install it on your phone. Android asks once for the "install from unknown sources" permission.

If the build fails, open the red run, copy the error message from the **Build debug APK** step,
and send it to Claude.

## Building in Android Studio

Open this folder with **Open**, wait for the Gradle sync, then **Run**.
