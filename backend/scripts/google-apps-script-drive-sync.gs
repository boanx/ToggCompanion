/**
 * Togg Companion — Weekly Google Drive Invoice Summary -> Cloudflare Worker Sync
 *
 * Setup (one-time, ~2 minutes):
 * 1. Open https://script.google.com and create a new project.
 * 2. Paste this file into Code.gs.
 * 3. Go to Project Settings -> Script Properties and add:
 *      - WORKER_URL      : https://togg-companion-trip-efficiency.<your-subdomain>.workers.dev
 *      - TRIP_API_TOKEN  : <your TRIP_API_TOKEN secret>
 *      - INVOICE_FOLDER_ID (optional): 1iPiz81ze_ZQQGRHqTBBdzv2PBuTxcll7
 * 4. Run syncLatestWeeklyInvoiceJson() once to authorize Drive + UrlFetchApp and verify.
 * 5. Triggers -> Add Trigger:
 *      - Function: syncLatestWeeklyInvoiceJson
 *      - Event source: Time-driven
 *      - Type: Week timer -> Every Monday -> 6am to 7am (Europe/Istanbul)
 *
 * Safe to re-run: POST /api/v1/invoices is fully idempotent by invoice number.
 */

function syncLatestWeeklyInvoiceJson() {
  var props = PropertiesService.getScriptProperties();
  var workerUrl = (props.getProperty('WORKER_URL') || '').trim().replace(/\/+$/, '');
  var apiToken = (props.getProperty('TRIP_API_TOKEN') || '').trim();
  var folderId = (props.getProperty('INVOICE_FOLDER_ID') || '').trim();

  if (!workerUrl || !apiToken) {
    throw new Error('Set WORKER_URL and TRIP_API_TOKEN in Script Properties first.');
  }

  var folder = folderId
    ? DriveApp.getFolderById(folderId)
    : findFolderByPath(['Şahsi', 'Finans', 'Faturalar', 'Araç şarj faturaları']);

  if (!folder) {
    throw new Error('Invoice folder not found in Google Drive.');
  }

  var files = folder.getFiles();
  var latestFile = null;
  var latestName = '';
  while (files.hasNext()) {
    var file = files.next();
    var name = file.getName();
    if (/^sarj_kumulatif_haftalik_.*\.json$/i.test(name)) {
      if (!latestFile || name > latestName) {
        latestFile = file;
        latestName = name;
      }
    }
  }

  if (!latestFile) {
    Logger.log('No weekly summary JSON file found.');
    return;
  }

  var content = latestFile.getBlob().getDataAsString('UTF-8');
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
  Logger.log('Uploaded ' + latestName + ' -> HTTP ' + code + ' ' + body);
  if (code < 200 || code >= 300) {
    throw new Error('Invoice sync failed (HTTP ' + code + '): ' + body);
  }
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
