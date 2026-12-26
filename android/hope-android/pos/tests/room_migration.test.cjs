const { strict: assert } = require('node:assert');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { DatabaseSync } = require('node:sqlite');
const { test } = require('node:test');

const schemaRoot = join(__dirname, '..', 'schemas', 'id.my.hopenoodles.hopepos.PosDatabase');
const schema = version => JSON.parse(readFileSync(join(schemaRoot, version + '.json'), 'utf8')).database;
const migrationSource = readFileSync(join(__dirname, '..', 'src', 'main', 'kotlin', 'id', 'my',
  'hopenoodles', 'hopepos', 'PosStorage.kt'), 'utf8');
const migration = Array.from(migrationSource.matchAll(/db\.execSQL\(("(?:\\.|[^"\\])*")\)/g),
  match => JSON.parse(match[1]));

function createTables(db, version) {
  for (const entity of schema(version).entities) db.exec(entity.createSql.replace('${TABLE_NAME}', entity.tableName));
}

test('the actual Room migration preserves sales, historical lines, outbox and print queue', () => {
  const db = new DatabaseSync(':memory:');
  const expected = new DatabaseSync(':memory:');
  try {
    createTables(db, 1);
    createTables(expected, 2);
    db.exec(`
      INSERT INTO CheckoutScope VALUES (0, 0, 'Uji', 0, 'Uji', 1000, 1);
      INSERT INTO CatalogProduct VALUES (11, 'Seed', '11', 'Menu', '', 100, 1);
      INSERT INTO DraftLine VALUES (11, 'Seed', '', 100, 1);
      INSERT INTO PendingDraft VALUES (0, 'demo-draft');
      INSERT INTO LocalSale VALUES ('demo', 'UJI-OLD', 0, 0, 'Uji', 1700000000000, '2023-11-15', 100, 100, 1);
      INSERT INTO LocalSale VALUES ('paid', 'POS-OLD', 1, 2, 'Kasir', 1700000000100, '2023-11-15', 250025, 250025, 0);
      INSERT INTO LocalSaleLine VALUES ('paid', 11, 'Nama Historis', 250025, 1);
      INSERT INTO SalePrint VALUES ('paid', 'QUEUED');
      INSERT INTO SaleOutbox VALUES ('paid', '{"sale_id":"paid","total_minor":250025}', 'PENDING', NULL);
    `);
    db.exec('BEGIN');
    for (const sql of migration) db.exec(sql);
    db.exec('COMMIT');

    for (const { tableName } of schema(2).entities) {
      const columns = database => database.prepare("SELECT name,type,\"notnull\",dflt_value,pk FROM pragma_table_info(?) ORDER BY name").all(tableName);
      assert.deepEqual(columns(db), columns(expected), tableName);
    }
    assert.equal(db.prepare('SELECT COUNT(*) AS n FROM CatalogProduct').get().n, 0);
    assert.equal(db.prepare('SELECT COUNT(*) AS n FROM DraftLine').get().n, 0);
    assert.equal(db.prepare('SELECT COUNT(*) AS n FROM CheckoutScope').get().n, 0);
    assert.equal(db.prepare('SELECT COUNT(*) AS n FROM LocalSale').get().n, 2);
    assert.equal(db.prepare("SELECT name FROM LocalSaleLine WHERE saleId='paid'").get().name, 'Nama Historis');
    assert.equal(db.prepare("SELECT state FROM SalePrint WHERE saleId='paid'").get().state, 'QUEUED');
    assert.equal(db.prepare("SELECT body FROM SaleOutbox WHERE saleId='paid'").get().body, '{"sale_id":"paid","total_minor":250025}');
    assert.equal(db.prepare('PRAGMA foreign_key_check').all().length, 0);
  } finally {
    db.close();
    expected.close();
  }
});
