/**
 * Togg Companion — Daily + Weekly Google Drive Invoice Summary -> Cloudflare Worker Sync
 *
 * Setup (one-time, ~2 minutes):
 * 1. Open https://script.google.com and create a new project.
 * 2. Paste this file into Code.gs.
 * 3. Go to Project Settings -> Script Properties and add:
 *      - WORKER_URL      : https://togg-companion-trip-efficiency.<your-subdomain>.workers.dev
 *      - TRIP_API_TOKEN  : <your TRIP_API_TOKEN secret>
 *      - INVOICE_FOLDER_ID (optional): 1iPiz81ze_ZQQGRHqTBBdzv2PBuTxcll7
 * 4. Run syncDriveChargingInvoices() once to authorize Drive + UrlFetchApp and verify.
 * 5. Triggers -> Add Trigger:
 *      - Function: syncDriveChargingInvoices
 *      - Event source: Time-driven
 *      - Type: Day timer -> 7am to 8am (Europe/Istanbul)
 *
 * Safe to re-run: POST /api/v1/invoices is idempotent by invoice number and upgrades
 * temporary PayTR records to official e-Arşiv invoices automatically.
 */

function syncDriveChargingInvoices() {
  var props = PropertiesService.getScriptProperties();
  var workerUrl = (props.getProperty('WORKER_URL') || '').trim().replace(/\/+$/, '');
  var apiToken = (props.getProperty('TRIP_API_TOKEN') || '').trim();
  var folderId = (props.getProperty('INVOICE_FOLDER_ID') || '').trim();

  if (!workerUrl || !apiToken) {
    throw new Error('Set WORKER_URL and TRIP_API_TOKEN in Script Properties first.');
  }

  var folder = folderId
    ? DriveApp.getFolderById(folderId)
    : findFolderByPath(['Şahsi', 'Finans', 'Faturalar', 'Araç Şarj Faturaları']);

  if (!folder) {
    throw new Error('Invoice folder not found in Google Drive.');
  }

  var files = folder.getFiles();
  var latestWeeklyFile = null;
  var latestWeeklyName = '';
  var dailyFiles = [];

  while (files.hasNext()) {
    var file = files.next();
    var name = file.getName();
    if (/^sarj_kumulatif_haftalik_.*\.json$/i.test(name)) {
      if (!latestWeeklyFile || name > latestWeeklyName) {
        latestWeeklyFile = file;
        latestWeeklyName = name;
      }
    } else if (/^sarj_gunluk_\d{8}_\d{8}\.json$/i.test(name)) {
      dailyFiles.push({ file: file, name: name });
    }
  }

  var cutoffDate = new Date(Date.now() - 14 * 24 * 3600 * 1000);
  var cutoffStr = Utilities.formatDate(cutoffDate, 'Europe/Istanbul', 'yyyyMMdd');
  var weeklyMatch = latestWeeklyName.match(/(\d{8})/);
  var weeklyDateStr = weeklyMatch ? weeklyMatch[1] : '';

  var lastSyncedWeekly = props.getProperty('LAST_WEEKLY_FILE') || '';
  var isMonday = Utilities.formatDate(new Date(), 'Europe/Istanbul', 'u') === '1';

  var uploadQueue = [];
  if (latestWeeklyFile && (isMonday || latestWeeklyName !== lastSyncedWeekly)) {
    uploadQueue.push({ file: latestWeeklyFile, name: latestWeeklyName, isWeekly: true });
  }

  dailyFiles.sort(function (a, b) {
    return a.name.localeCompare(b.name);
  });
  for (var i = 0; i < dailyFiles.length; i++) {
    var df = dailyFiles[i];
    var m = df.name.match(/^sarj_gunluk_(\d{8})_(\d{8})\.json$/i);
    if (!m) continue;
    var endStr = m[2];
    if (endStr >= cutoffStr || (weeklyDateStr && endStr > weeklyDateStr)) {
      uploadQueue.push({ file: df.file, name: df.name, isWeekly: false });
    }
  }

  if (uploadQueue.length === 0) {
    Logger.log('No weekly or recent daily charging JSON files found.');
    return;
  }

  for (var j = 0; j < uploadQueue.length; j++) {
    var item = uploadQueue[j];
    var content = item.file.getBlob().getDataAsString('UTF-8');
    var response = UrlFetchApp.fetch(workerUrl + '/api/v1/invoices', {
      method: 'post',
      contentType: 'application/json; charset=utf-8',
      headers: {
        Authorization: 'Bearer ' + apiToken,
        Accept: 'application/json',
      },
      payload: content,
      muteHttpExceptions: true,
      followRedirects: false,
    });

    var code = response.getResponseCode();
    var body = response.getContentText();
    Logger.log('Uploaded ' + item.name + ' -> HTTP ' + code + ' ' + body);
    if (code < 200 || code >= 300) {
      throw new Error('Invoice sync failed for ' + item.name + ' (HTTP ' + code + '): ' + body);
    }
    if (item.isWeekly) {
      props.setProperty('LAST_WEEKLY_FILE', item.name);
    }
  }
}

function syncLatestWeeklyInvoiceJson() {
  syncDriveChargingInvoices();
}

function findFolderByPath(parts) {
  var current = DriveApp.getRootFolder();
  for (var i = 0; i < parts.length; i++) {
    var iter = current.getFoldersByName(parts[i]);
    if (!iter.hasNext()) return null;
    current = iter.next();
  }
  return current;
}
