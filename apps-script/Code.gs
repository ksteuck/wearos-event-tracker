/**
 * Google Apps Script companion for Wear OS Event Tracker.
 *
 * Setup:
 * 1. Open your Google Sheet -> Extensions -> Apps Script.
 * 2. Paste this file into Code.gs and save.
 * 3. (Optional) Set SECRET_TOKEN below to match your watch app settings.
 * 4. Click Deploy -> New deployment -> Web app:
 *    - Execute as: Me
 *    - Who has access: Anyone (required so the watch can POST without OAuth login)
 * 5. Copy the Web App URL into the Wear OS app's "Apps Script Web App URL" setting.
 */

const SHEET_NAME = 'Events';
const SECRET_TOKEN = ''; // Optional: set a shared secret string matching Watch Settings

function doGet() {
  return jsonResponse({
    ok: true,
    service: 'Wear OS Event Tracker',
    sheet: SHEET_NAME
  });
}

function doPost(e) {
  const lock = LockService.getScriptLock();
  lock.waitLock(10000);

  try {
    if (!e || !e.postData || !e.postData.contents) {
      return jsonResponse({ ok: false, error: 'Empty request body' });
    }

    const payload = JSON.parse(e.postData.contents);

    if (SECRET_TOKEN && payload.token !== SECRET_TOKEN) {
      return jsonResponse({ ok: false, error: 'Unauthorized: invalid token' });
    }

    const events = Array.isArray(payload.events) ? payload.events : [];
    if (events.length === 0) {
      return jsonResponse({ ok: true, appended: 0, skipped: 0 });
    }

    const sheet = getOrCreateEventsSheet();
    const existingIds = getExistingIds(sheet);
    const device = payload.device || 'WearOS';
    const syncedAt = new Date().toISOString();

    const rowsToAppend = [];
    let skipped = 0;

    for (let i = 0; i < events.length; i++) {
      const ev = events[i];
      const id = String(ev.id || '');
      if (id && existingIds.has(id)) {
        skipped++;
        continue;
      }
      if (id) {
        existingIds.add(id);
      }
      rowsToAppend.push([
        id,
        ev.timestampIso || '',
        ev.localTime || '',
        ev.timestampEpochMs || '',
        ev.label || 'Event',
        device,
        syncedAt
      ]);
    }

    if (rowsToAppend.length > 0) {
      const startRow = sheet.getLastRow() + 1;
      sheet
        .getRange(startRow, 1, rowsToAppend.length, rowsToAppend[0].length)
        .setValues(rowsToAppend);
    }

    return jsonResponse({
      ok: true,
      appended: rowsToAppend.length,
      skipped: skipped
    });
  } catch (err) {
    return jsonResponse({
      ok: false,
      error: err && err.message ? err.message : String(err)
    });
  } finally {
    lock.releaseLock();
  }
}

function getOrCreateEventsSheet() {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  let sheet = ss.getSheetByName(SHEET_NAME);
  if (!sheet) {
    sheet = ss.insertSheet(SHEET_NAME);
  }
  if (sheet.getLastRow() === 0) {
    sheet.appendRow([
      'ID',
      'Timestamp (ISO)',
      'Local Time',
      'Epoch (ms)',
      'Label',
      'Device',
      'Synced At'
    ]);
    sheet.setFrozenRows(1);
  }
  return sheet;
}

function getExistingIds(sheet) {
  const lastRow = sheet.getLastRow();
  const ids = new Set();
  if (lastRow <= 1) {
    return ids;
  }
  const values = sheet.getRange(2, 1, lastRow - 1, 1).getValues();
  for (let i = 0; i < values.length; i++) {
    const val = String(values[i][0] || '').trim();
    if (val) {
      ids.add(val);
    }
  }
  return ids;
}

function jsonResponse(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
