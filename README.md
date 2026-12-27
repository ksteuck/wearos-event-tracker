# Wear OS Event Tracker + Google Sheets

A standalone Wear OS app with a one-tap **Tile widget** that records event timestamps in the background without launching the app, and exports them directly to a Google Sheet via a companion **Google Apps Script**.

## Features
- **One-Tap Wear OS Tile (`EventTrackerTileService`)**: Add the **Quick Event Log** tile to your watch. Tapping the **LOG** button records the current timestamp immediately without opening the app, updates the tile's last-logged time and today's count, and queues a background sync.
- **Offline-Resilient Sync (`SyncWorker`)**: Uses `WorkManager` with a network constraint so events logged offline automatically upload once the watch reconnects.
- **Direct Google Sheets Export (`SheetsExporter` + `Code.gs`)**: POSTs JSON batches directly to your Google Apps Script Web App URL, handles Apps Script's `302` redirect, and deduplicates by event UUID so retries never create duplicate rows.
- **Watch App UI (`MainActivity`)**: View event history, see `Pending` vs `Synced` status, trigger manual export, or configure your Apps Script URL, label, and optional secret token.

## 1. Deploy the Companion Google Apps Script
1. Open or create a Google Sheet.
2. Go to **Extensions → Apps Script**.
3. Replace the default code with [`apps-script/Code.gs`](apps-script/Code.gs) and save.
4. *(Optional)* Set `SECRET_TOKEN` in `Code.gs` to a random string if you want request authentication.
5. Click **Deploy → New deployment**:
   - Type: **Web app**
   - Execute as: **Me**
   - Who has access: **Anyone**
6. Authorize the script when prompted and copy the **Web app URL** (`https://script.google.com/macros/s/.../exec`).

## 2. Build & Install the Wear OS App
```bash
gradle assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
*(Or open `/home/antigravity/wearos-event-tracker` in Android Studio and run on a Wear OS watch/emulator.)*

## 3. Configure on Your Watch
1. Open **Event Tracker** on the watch → **Sheet Settings**.
2. Paste your **Apps Script Web App URL** (and **Secret Token** if you set one) and tap **Save Settings**.
3. Swipe from your watch face to add the **Quick Event Log** tile.
4. Tap **LOG** on the tile anytime—the timestamp is recorded immediately without launching the app and synced to your Google Sheet.
