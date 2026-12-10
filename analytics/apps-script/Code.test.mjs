import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('./Code.gs', import.meta.url), 'utf8');
const validEvent = {
  installationId: '7439ca8c-d92b-4464-96ab-d71b6761657f',
  day: '2026-12-10', appVersion: '1.2.17', schemaVersion: 1
};

function environment() {
  const properties = new Map([['SPREADSHEET_ID', 'test-sheet'], ['DEPLOYMENT_MODE', 'test']]);
  const data = { 'События': [['Ключ']], 'Проверки': [['Ключ']], 'Обзор': Array.from({length: 12}, () => []) };
  const state = { busy: false, failWrite: false, released: 0 };
  const sheet = (name) => ({
    getLastRow: () => data[name].length,
    getMaxRows: () => 1000,
    getRange(row, column, rows = 1, columns = 1) {
      return {
        createTextFinder(key) {
          return { matchEntireCell: () => ({ findNext: () => data[name].slice(1).some(v => v[0] === key) }) };
        },
        setNumberFormat() { return this; },
        setNumberFormats() { return this; },
        getValues() { return Array.from({length: rows}, (_, r) => Array.from({length: columns}, (_, c) => data[name][row - 1 + r]?.[column - 1 + c] ?? '')); },
        setValue(value) { return this.setValues([[value]]); },
        setFormula(value) { return this.setValue(value); },
        setValues(values) {
          if (state.failWrite) throw new Error('Искусственная ошибка записи');
          values.forEach((valuesRow, r) => {
            const target = data[name][row - 1 + r] ?? [];
            valuesRow.forEach((value, c) => { target[column - 1 + c] = value; });
            data[name][row - 1 + r] = target;
          });
          return this;
        }
      };
    }
  });
  const context = vm.createContext({
    console: { error() {} },
    PropertiesService: { getScriptProperties: () => ({ getProperty: key => properties.get(key) }) },
    LockService: { getScriptLock: () => ({ tryLock: () => !state.busy, releaseLock: () => state.released++ }) },
    ContentService: {
      MimeType: { JSON: 'application/json' },
      createTextOutput: value => ({ setMimeType: () => JSON.parse(value) })
    },
    Utilities: { formatDate: () => '2026-12-10' },
    SpreadsheetApp: { openById: () => ({ getSheetByName: sheet }), flush() {} }
  });
  vm.runInContext(source, context);
  const post = value => context.doPost({ postData: { contents: typeof value === 'string' ? value : JSON.stringify(value) } });
  return { context, post, data, properties, state };
}

test('сто повторов после потери подтверждения дают одну запись', () => {
  const { post, data, state } = environment();
  for (let i = 0; i < 100; i++) {
    const reply = post(validEvent);
    assert.equal(reply.ok, true);
    assert.equal(reply.duplicate, i !== 0);
  }
  assert.equal(data['Проверки'].length, 2);
  assert.equal(data['События'].length, 1);
  assert.equal(state.released, 100);
});

test('повреждённые запросы и формулы не добавляют строки', () => {
  const { post, data } = environment();
  const invalid = [
    '{', 'x'.repeat(513), [], null, {},
    { ...validEvent, schemaVersion: 2 },
    { ...validEvent, installationId: '=IMPORTXML("https://example.com")' },
    { ...validEvent, appVersion: '=1+1' },
    { ...validEvent, day: '2026-02-30' },
    { ...validEvent, clipboardText: 'Не допускается в событии' }
  ];
  invalid.forEach(event => assert.equal(post(event).ok, false));
  assert.equal(data['Проверки'].length, 1);
});

test('занятая блокировка и ошибка хранилища допускают повтор без ложного успеха', () => {
  const { post, state, data } = environment();
  state.busy = true;
  assert.equal(post(validEvent).error, 'busy');
  state.busy = false;
  state.failWrite = true;
  assert.equal(post(validEvent).error, 'storage_unavailable');
  assert.equal(state.released, 1);
  state.failWrite = false;
  assert.equal(post(validEvent).ok, true);
  assert.equal(data['Проверки'].length, 2);
});

test('промышленный учёт отделён от проверок и использует сутки сервера', () => {
  const { post, properties, data, context } = environment();
  assert.equal(post(validEvent).ok, true);
  properties.set('DEPLOYMENT_MODE', 'production');
  assert.equal(post({ ...validEvent, day: '2020-01-01' }).ok, true);
  assert.equal(data['События'][1][1].toISOString(), '2026-12-10T00:00:00.000Z');
  assert.equal(data['События'].length, 2);
  assert.equal(data['Проверки'].length, 2);
  const health = context.doGet();
  assert.equal(health.mode, 'production');
  assert.equal(Object.hasOwn(health, 'installationId'), false);
  assert.equal(data['Обзор'][12][0], '1.2.17');
  assert.equal(data['Обзор'][12][1], "=COUNTIFS('События'!D2:D,A13,'События'!B2:B,TODAY())");
});
