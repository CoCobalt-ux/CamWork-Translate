'use strict';

const USAGE_HEADERS = ['Ключ', 'Дата UTC', 'ID установки', 'Версия', 'Получено UTC'];
const USAGE_SHEETS = { production: 'События', test: 'Проверки' };

/** Открытый GET сообщает только состояние приёмника, без содержимого таблицы. */
function doGet() {
  return usageJson({ ok: true, service: 'camwork-usage', schemaVersion: 1, mode: usageMode() });
}

/** Повтор ID + сутки подтверждается без добавления второй строки. */
function doPost(event) {
  const payload = parseUsageEvent(event);
  if (!payload) return usageJson({ ok: false, error: 'invalid_payload' });
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(1500)) return usageJson({ ok: false, error: 'busy' });
  try {
    const id = PropertiesService.getScriptProperties().getProperty('SPREADSHEET_ID');
    if (!id) return usageJson({ ok: false, error: 'not_configured' });
    const mode = usageMode();
    const spreadsheet = SpreadsheetApp.openById(id);
    const sheet = spreadsheet.getSheetByName(USAGE_SHEETS[mode]);
    if (!sheet) return usageJson({ ok: false, error: 'not_initialized' });
    // Дата сервера не позволяет неверным часам клиента искажать суточные показатели.
    const now = new Date();
    const day = Utilities.formatDate(now, 'UTC', 'yyyy-MM-dd');
    const key = day + ':' + payload.installationId.toLowerCase();
    const rows = sheet.getLastRow();
    const duplicate = rows > 1 && sheet.getRange(2, 1, rows - 1, 1)
      .createTextFinder(key).matchEntireCell(true).findNext();
    if (!duplicate) {
      if (rows === sheet.getMaxRows()) sheet.insertRowsAfter(rows, 1000);
      sheet.getRange(rows + 1, 1, 1, USAGE_HEADERS.length).setNumberFormats([[
        '@', 'yyyy-mm-dd', '@', '@', 'yyyy-mm-dd hh:mm:ss" UTC"'
      ]]).setValues([[
        key, new Date(day + 'T00:00:00Z'), payload.installationId.toLowerCase(), payload.appVersion, now
      ]]);
    }
    if (mode === 'production') ensureUsageVersion(spreadsheet, payload.appVersion);
    SpreadsheetApp.flush();
    return usageJson({ ok: true, duplicate: Boolean(duplicate), day: day, mode: mode });
  } catch (error) {
    console.error('Не удалось сохранить событие: ' + error.name);
    return usageJson({ ok: false, error: 'storage_unavailable' });
  } finally {
    lock.releaseLock();
  }
}

function parseUsageEvent(event) {
  if (!event || !event.postData || typeof event.postData.contents !== 'string') return null;
  const body = event.postData.contents;
  if (!body.length || body.length > 512) return null;
  try {
    const payload = JSON.parse(body);
    if (!payload || Array.isArray(payload) || payload.schemaVersion !== 1) return null;
    const fields = ['installationId', 'day', 'appVersion', 'schemaVersion'];
    if (Object.keys(payload).some(function (key) { return fields.indexOf(key) === -1; })) return null;
    if (typeof payload.installationId !== 'string' ||
        !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(payload.installationId)) return null;
    if (typeof payload.appVersion !== 'string' || payload.appVersion.length > 32 ||
        !/^\d+\.\d+\.\d+(?:-[A-Za-z0-9.-]+)?$/.test(payload.appVersion)) return null;
    if (typeof payload.day !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(payload.day)) return null;
    const date = new Date(payload.day + 'T00:00:00Z');
    if (Number.isNaN(date.getTime()) || date.toISOString().slice(0, 10) !== payload.day) return null;
    return payload;
  } catch (_) {
    return null;
  }
}

function usageMode() {
  return PropertiesService.getScriptProperties().getProperty('DEPLOYMENT_MODE') === 'production'
    ? 'production' : 'test';
}

function usageJson(value) {
  return ContentService.createTextOutput(JSON.stringify(value)).setMimeType(ContentService.MimeType.JSON);
}

function ensureUsageVersion(spreadsheet, version) {
  const summary = spreadsheet.getSheetByName('Обзор');
  if (!summary) throw new Error('Не найден лист обзора');
  const last = Math.max(12, summary.getLastRow());
  if (last >= 13 && summary.getRange(13, 1, last - 12, 1).getValues().some(function (row) { return row[0] === version; })) return;
  const next = last + 1;
  summary.getRange(next, 1).setNumberFormat('@').setValue(version);
  summary.getRange(next, 2).setFormula('=COUNTIFS(\'События\'!D2:D,A' + next + ',\'События\'!B2:B,TODAY())').setNumberFormat('0');
}

/** При первом запуске создаёт закрытую таблицу в аккаунте владельца. События при повторе сохраняются. */
function initializeUsageCounter() {
  const properties = PropertiesService.getScriptProperties();
  const id = properties.getProperty('SPREADSHEET_ID');
  const spreadsheet = id ? SpreadsheetApp.openById(id) : SpreadsheetApp.create('CamWork Translate - Активность');
  if (!id) properties.setProperty('SPREADSHEET_ID', spreadsheet.getId());
  spreadsheet.setSpreadsheetTimeZone('Etc/UTC');
  spreadsheet.setSpreadsheetLocale('en_US');
  Object.keys(USAGE_SHEETS).forEach(function (mode) {
    const name = USAGE_SHEETS[mode];
    const sheet = spreadsheet.getSheetByName(name) || spreadsheet.insertSheet(name);
    if (sheet.getLastRow() === 0) sheet.getRange(1, 1, 1, USAGE_HEADERS.length).setValues([USAGE_HEADERS]);
    const headers = sheet.getRange(1, 1, 1, USAGE_HEADERS.length).getValues()[0];
    if (JSON.stringify(headers) !== JSON.stringify(USAGE_HEADERS)) throw new Error('Неизвестная структура листа ' + name);
    sheet.setFrozenRows(1);
    sheet.getRange(1, 1, 1, 5).setBackground('#eeeeee').setFontWeight('bold');
    [430, 120, 300, 100, 210].forEach(function (width, index) { sheet.setColumnWidth(index + 1, width); });
  });
  const summary = spreadsheet.getSheetByName('Обзор') || spreadsheet.insertSheet('Обзор', 0);
  summary.getRange('A2:B2').merge().setValue('Активность CamWork Translate').setFontSize(14);
  summary.getRange('A4:A7').setValues([
    ['Активных установок сегодня'], ['За последние 7 дней'], ['За последние 30 дней'], ['С начала учёта']
  ]);
  summary.getRange('B4:B7').setFormulas([
    ['=COUNTIFS(\'События\'!B2:B,TODAY())'],
    ['=COUNTUNIQUEIFS(\'События\'!C2:C,\'События\'!B2:B,">="&(TODAY()-6),\'События\'!B2:B,"<"&(TODAY()+1))'],
    ['=COUNTUNIQUEIFS(\'События\'!C2:C,\'События\'!B2:B,">="&(TODAY()-29),\'События\'!B2:B,"<"&(TODAY()+1))'],
    ['=COUNTUNIQUEIFS(\'События\'!C2:C,\'События\'!C2:C,"<>")']
  ]).setNumberFormat('0');
  summary.getRange('A9:B10').merge().setValue(
    'Активность учитывается после успешного перевода в обновлённом приложении при включённой статистике. ' +
    'Считаются установки, а не люди. Отчётный день определяется по UTC.'
  ).setWrap(true);
  summary.setColumnWidth(1, 320);
  summary.setColumnWidth(2, 220);
  summary.setRowHeights(9, 2, 30);
  summary.getRange('A12:B12').setValues([['Версия', 'Активные сегодня']]).setBackground('#eeeeee').setFontWeight('bold');
  if (!id) spreadsheet.getSheets().forEach(function (sheet) {
    if (sheet.getName() !== 'Обзор' && Object.values(USAGE_SHEETS).indexOf(sheet.getName()) === -1 && sheet.getLastRow() === 0) {
      spreadsheet.deleteSheet(sheet);
    }
  });
  spreadsheet.setActiveSheet(summary);
  if (!properties.getProperty('DEPLOYMENT_MODE')) properties.setProperty('DEPLOYMENT_MODE', 'test');
  SpreadsheetApp.flush();
  console.log('Таблица статистики: ' + spreadsheet.getUrl());
}

/** Запускается владельцем после проверки дублей и валидных/невалидных запросов на листе «Проверки». */
function activateProduction() {
  initializeUsageCounter();
  PropertiesService.getScriptProperties().setProperty('DEPLOYMENT_MODE', 'production');
}
