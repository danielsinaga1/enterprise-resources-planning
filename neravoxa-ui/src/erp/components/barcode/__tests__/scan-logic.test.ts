import { describe, expect, it } from 'vitest';
import { applyPick, applyReceiptScan, createRepeatGuard, forgetSerials, matchContents, scanQuantity, type ScanMatch, type StockLocation } from '../common';
import { labelsHtml, LABEL_SIZES } from '../labels';

const pack: ScanMatch = { type: 'item', id: 'i', itemId: 'i', code: 'A', name: 'Beras', itemName: 'Beras', unit: 'kg', packQty: '2.5' };
const blank = () => ({ id: 'new', inventoryItemId: '', warehouseId: '', itemName: '', quantity: 0, unit: 'pcs' });
const line = { ...blank(), id: 'a', inventoryItemId: 'i', warehouseId: 'wh', itemName: 'Beras', quantity: 5, unit: 'KG' };

describe('Pindai Gudang', () => {
  it('mengalikan kemasan dan membulatkan sampai 3 desimal, seri tetap satu', () => {
    expect(scanQuantity(pack, 3)).toBe(7.5);
    expect(scanQuantity({ ...pack, packQty: '0.1' }, 3)).toBe(0.3);
    expect(scanQuantity({ ...pack, type: 'serial' }, 3)).toBe(1);
    expect(forgetSerials({ s1: 'a', s2: 'b', s3: 'a' }, 'a')).toEqual({ s2: 'b' });
  });

  it('memilih baris pick yang muat dan menolak barang asing atau kelebihan', () => {
    const lines = ['a', 'b'].map((id) => ({ id, itemId: 'i', quantity: '5' }));
    const picked = { a: 4, b: 2.5 };
    expect(applyPick(lines, picked, 'i', 2.5)).toEqual({ ok: true, lineId: 'b', value: { a: 4, b: 5 } });
    expect(applyPick(lines, picked, 'i', 3)).toEqual({ ok: false, reason: 'over' });
    expect(applyPick(lines, picked, 'other', 1)).toEqual({ ok: false, reason: 'notOnList' });
    expect(picked.b).toBe(2.5);
  });

  it('mengganti sisa PO per baris pada pindai pertama, lalu menambah sampai penuh', () => {
    let items = [line, { ...line, id: 'b', quantity: 8 }];
    let expected = {};
    for (const quantities of [[2.5, 8], [5, 8], [5, 2.5]]) {
      const result = applyReceiptScan(items, expected, pack, blank);
      if (!result.ok) throw Error(result.unit);
      ({ items, expected } = result);
      expect(items.map((x) => x.quantity)).toEqual(quantities);
    }
    expect(expected).toEqual({ a: 5, b: 8 });
    expect(applyReceiptScan(items, expected, { ...pack, unit: 'pcs' }, blank)).toEqual({ ok: false, unit: 'KG' });
  });

  it('memakai baris kosong dan gudang terakhir untuk barang baru', () => {
    const result = applyReceiptScan([line, blank()], {}, { ...pack, itemId: 'j' }, blank);
    if (!result.ok) throw Error(result.unit);
    expect(result.items).toHaveLength(2);
    expect(result.line).toMatchObject({ id: 'new', warehouseId: 'wh', inventoryItemId: 'j', quantity: 2.5 });
  });

  it('memfilter lot dan hanya menampilkan saldo positif', () => {
    const location: StockLocation = { itemId: 'i', itemName: 'Beras', itemCode: 'A', unit: 'kg', warehouseId: 'wh', warehouseName: 'WH',
      binId: 'b', binCode: 'B', lotId: 'l', lotNumber: '01', expiryDate: null, quantity: '2' };
    const rows = [location, { ...location, lotId: 'm' }, { ...location, quantity: 0 }];
    expect(matchContents(rows, pack)).toHaveLength(2);
    expect(matchContents(rows, { ...pack, type: 'lot', lotId: 'l' })).toEqual([location]);
  });

  it('mengabaikan label yang masih terlihat kamera sampai ada jeda atau kode lain', () => {
    const accept = createRepeatGuard(1500);
    expect([0, 1000, 2000, 3500].map((time) => accept('A', time))).toEqual([true, false, false, true]);
    expect(accept('B', 3600)).toBe(true);
  });

  it('mencetak 25 label dalam 2 lembar A4 dengan teks produk sebagai teks biasa', async () => {
    const row = { id: 'i', title: '<b>Gula & Kopi</b>', subtitle: null, detail: null, expiryDate: null, payload: 'NVX1:I:i' };
    const html = await labelsHtml([{ row, copies: 25 }], LABEL_SIZES.find((s) => s.id === 'a4-24')!, String);
    const doc = new DOMParser().parseFromString(html, 'text/html');
    expect(doc.querySelectorAll('.page')).toHaveLength(2);
    expect(doc.querySelectorAll('.label svg')).toHaveLength(25);
    expect(doc.querySelector('.title')?.textContent).toBe(row.title);
  });
});
