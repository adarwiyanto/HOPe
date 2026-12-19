const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const source = fs.readFileSync(require('node:path').join(__dirname, '../pos/receipt-bridge.js'), 'utf8');

function run({ report, modern, android }) {
  let calls = 0;
  let browserPrints = 0;
  const button = () => ({ hidden: false, disabled: false, addEventListener(_, fn) { this.click = fn; } });
  const app = button(), browser = button(), settings = button(), notice = {};
  const attrs = { 'data-document-type': report ? 'sales_report' : 'receipt', 'data-is-android-app': android ? '1' : '0' };
  const root = {
    getAttribute: key => attrs[key] || '',
    querySelector: selector => ({ '[data-print-via-app]': app, '[data-print-window]': browser,
      '[data-open-printer-settings]': settings, '[data-receipt-bridge-notice]': notice })[selector],
  };
  const window = { print() { browserPrints++; } };
  if (android) window.AndroidBridge = {
    printReceipt() { calls++; return '{"ok":true,"code":"PRINT_OK"}'; },
    isReady() { return '{"ok":true}'; },
    ...(modern ? { supportsSalesReport: () => true } : {}),
  };
  vm.runInNewContext(source, { window, navigator: { userAgent: '' }, console: { info() {} },
    document: { querySelector: () => root, getElementById: () => ({ textContent: '{"items":[]}' }) } });
  if (!app.disabled) app.click();
  return { calls, browserPrints, app, browser, notice };
}
assert.equal(run({ report: true, modern: true, android: true }).calls, 1);
const legacy = run({ report: true, modern: false, android: true });
assert.equal(legacy.calls, 0);
assert.equal(legacy.app.disabled, true);
assert.match(legacy.notice.textContent, /Perbarui APK/);
assert.equal(run({ report: false, modern: false, android: true }).calls, 1);
assert.equal(run({ report: true, modern: false, android: false }).browserPrints, 1);
console.log('POS report bridge tests passed');
