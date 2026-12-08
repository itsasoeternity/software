# Instant Photo Share

Event photography made instant: **shoot → auto-edit → QR code → guest has the photo** in a few seconds.

You take a photo with your camera. The app picks it up straight away, applies your edit style
(colour, contrast, warmth, sharpening, vignette, watermark, logo) and shows a big **QR code**.
The guest scans it with their phone and can download the photo or send it on WhatsApp. No app is
needed on the guest's side.

## Features

- **Auto-edit on arrival**: 6 presets (Natural, Wedding Warm, Bright & Airy, Vivid Party, Moody,
  Black & White) plus sliders to fine-tune. A photo is edited in about 0.3 s.
- **Branding**: a watermark text (for example the couple's names and date) and a logo.
- **QR per photo** and a **QR for the whole event gallery**.
- **Guest page**: Download, WhatsApp, native Share (on HTTPS) and "See all event photos".
- **Live dashboard** that works on a phone or a laptop. The newest photo and its QR show up
  automatically, so you can put the phone on the camera's cold-shoe mount, as in the reference video.
- **Re-edit** a photo that is already shared with a new style. Its QR link stays the same.
- Three ways to get photos in: **camera FTP**, a **hot folder** (USB tether or card reader) and
  **upload from the phone**.
- Originals are kept but never served to guests.

## Two versions

- **Android app** (`android/`): runs on the phone that sits on the camera, as in the reference video.
  The camera is plugged into the phone, and the phone edits each photo, shows the QR code and serves
  photos to guests over its own hotspot. See [Android app](#android-app) below.
- **Computer version** (`src/`, `public/`): a Node.js server for a laptop or a Raspberry Pi.

## Run it (computer version)

You need Node.js 18 or newer.

```bash
npm install
npm start
```

Then open the dashboard at `http://localhost:8080/admin`. From a phone on the same Wi-Fi, use the
address the server prints.

## Connect the camera

| Method | How |
|---|---|
| **FTP (wireless)** | Most Sony, Canon, Nikon and Fujifilm bodies have "FTP transfer". Set the server to the IP the app prints, port `2121`, user `camera`, password `camera` (change these, see below), with **passive mode on**. Turn on auto-transfer of each shot. |
| **USB tether / hot folder** | Anything written into `./hotfolder` is processed. For example, on Linux or a Raspberry Pi: `cd hotfolder && gphoto2 --capture-tethered --keep`. Lightroom, Capture One or Imaging Edge auto-import can also save into that folder. |
| **Phone** | Tap **Add photos** on the dashboard and pick photos, for example ones the camera's own app copied to the phone. |

Shoot **RAW + JPEG**. The JPEG is what gets edited and shared, and RAW files are skipped.

## Letting guests open the link

- **Same Wi-Fi (simplest)**: run the app on a laptop or phone hotspot that guests join. The QR
  points to the device's local IP.
- **Over mobile data**: expose the app with a tunnel and paste the HTTPS address in
  *Setup → Guest link address*. For example:
  ```bash
  cloudflared tunnel --url http://localhost:8080
  ```
  With HTTPS, guests also get the native "Share photo" button, which sends the actual image file.

## Settings (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | `8080` | Web port |
| `ADMIN_PIN` | *(none)* | Protects the dashboard. Open `/admin?pin=YOUR_PIN` once per device |
| `PUBLIC_URL` | *(LAN IP)* | Address used in QR codes (it can also be set in the dashboard) |
| `FTP` | on | `off` disables the built-in FTP server |
| `FTP_PORT` / `FTP_USER` / `FTP_PASS` | `2121` / `camera` / `camera` | Camera FTP login |
| `HOTFOLDER` | `./hotfolder` | Folder that is watched for new photos |
| `DATA_DIR` | `./data` | Where originals, edited photos and the database are stored |

Example for a real event:

```bash
ADMIN_PIN=4821 FTP_PASS=s3cret npm start
```

## How it is built

- `src/server.js`: web server, the photo queue, the hot-folder watcher, the FTP server and live
  updates (Server-Sent Events)
- `src/processor.js`: the edit pipeline (sharp/libvips)
- `src/presets.js`: edit presets. Add your own here
- `public/admin.html`: the photographer's dashboard
- `public/photo.html`, `public/gallery.html`: the pages guests see

Data is stored under `data/events/<event>/{originals,edited,thumbs}` with an index in `data/db.json`.

## Android app

The app does everything on the phone: it receives each photo, edits it, shows the QR code and runs
the web server that guests' phones download from.

### Getting photos into the phone

| Method | How |
|---|---|
| **USB cable**, as in the video | Connect the camera with a USB-C OTG cable. The app opens on its own and asks for USB access. Camera USB mode: **Sony** "PC Remote" (Still Img. Save Dest: PC+Camera). **Canon EOS**: normal connection; the app switches the camera to remote mode. **Nikon, Fujifilm, Panasonic, Olympus and others**: PTP / MTP. |
| **Camera Wi-Fi (FTP)** | Connect the camera to the phone's hotspot and set its FTP server to the address shown in Settings: port `2121`, passive mode, user and password from Settings. |
| **The camera maker's app** | Turn on "Import new photos from the phone's gallery" and the maker's automatic transfer (Creators' App, Camera Connect, SnapBridge, XApp). |
| **By hand** | Tap **Add photos**. |

### Getting photos to guests

1. Turn on the phone's **Wi-Fi hotspot** (or connect to the venue Wi-Fi).
2. Guests join that Wi-Fi and scan the QR code. The photo page lets them download the photo or send it on WhatsApp.
3. You can also tap **Send photo** to send the edited JPEG straight from the phone with WhatsApp,
   Telegram, Bluetooth, Nearby Share and so on.

Edited photos are also saved to the phone's gallery under `Pictures/InstantShare/<event>`.
The app keeps working with the screen off; a notification shows while it runs.

### Build the APK

- **Android Studio**: open the `android/` folder and press Run.
- **Command line** (Android SDK installed): `cd android && ./gradlew assembleRelease`. The APK is
  written to `android/app/build/outputs/apk/release/`.
- **GitHub**: Actions → "Build Android APK" → Run workflow, then download the APK from the run's artifacts.

The release APK is signed with the debug key so it installs directly. Use your own key before
publishing it on the Play Store.

### Notes

- The USB camera support uses PTP and has not yet been tested on real cameras. If your camera isn't
  detected, use FTP or gallery import, and report the model.
- Shoot JPEG or RAW+JPEG. RAW files are skipped.
- Phones without USB host (OTG) support cannot use the cable method.
