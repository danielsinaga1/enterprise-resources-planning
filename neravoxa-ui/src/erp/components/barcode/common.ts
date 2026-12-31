/**
 * Barcode gudang: tipe respons API /barcodes/** dan logika murni pemindaian (dites di __tests__/scan-logic.test.ts).
 */
import { toNumber, formatNumber } from '@/lib/format';

export type Num = string | number | null | undefined;

export const BC_BASE = '/barcodes';

export type ScanType = 'item' | 'bin' | 'lot' | 'serial' | 'pick' | 'count';

export interface ScanMatch {
  type: ScanType;
  id: string;
  code: string;
  name: string | null;
  isActive?: boolean;
  itemId?: string;
  itemCode?: string;
  itemName?: string;
  unit?: string;
  /** Isi per pindai (barcode kemasan); 1 untuk kode barang biasa. */
  packQty?: Num;
  packLabel?: string | null;
  warehouseId?: string;
  warehouseName?: string;
  zone?: string | null;
  lotId?: string;
  lotNumber?: string;
  expiryDate?: string | null;
  serialId?: string;
  serialNo?: string;
  status?: string;
}

export interface ResolveResult {
  code: string;
  isLabel: boolean;
  matches: ScanMatch[];
}

export interface StockLocation {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string;
  binId: string | null;
  binCode: string | null;
  lotId: string | null;
  lotNumber: string | null;
  expiryDate: string | null;
  quantity: Num;
}

export interface StockInfo {
  warehouses: Array<{ warehouseId: string; warehouseName: string; quantity: Num; unit: string }>;
  locations: StockLocation[];
}

export const LABEL_TYPES = ['item', 'bin', 'lot', 'serial'] as const;
export type LabelType = (typeof LABEL_TYPES)[number];

export interface LabelRow {
  id: string;
  title: string;
  subtitle: string | null;
  detail: string | null;
  expiryDate: string | null;
  payload: string;
}

export interface ItemBarcode {
  id: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  barcode: string;
  label: string | null;
  packQty: Num;
}

export const labelPayload = { pick: (id: string) => `NVX1:P:${id}`, count: (id: string) => `NVX1:C:${id}` };

export const num = (v: Num) => toNumber(v) ?? 0;
export const qty = (v: Num) => formatNumber(num(v), { maxDecimals: 3 });
export const round3 = (v: number) => Math.round(v * 1000) / 1000;

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** Jumlah yang ditambahkan satu pindaian: nomor seri selalu 1 unit, lainnya isi kemasan × pengali. */
export function scanQuantity(m: ScanMatch, multiplier = 1): number {
  if (m.type === 'serial') return 1;
  return round3((num(m.packQty) || 1) * (multiplier > 0 ? multiplier : 1));
}

export type ApplyResult<T> = { ok: true; value: T; lineId: string } | { ok: false; reason: 'notOnList' | 'over' };

/** Tambah kuantitas terambil ke baris barang itu yang belum penuh; menolak bila melebihi sisa daftar. */
export function applyPick(
  lines: Array<{ id: string; itemId: string; quantity: Num }>,
  picked: Record<string, number>,
  itemId: string,
  add: number,
): ApplyResult<Record<string, number>> {
  const own = lines.filter((l) => l.itemId === itemId);
  if (own.length === 0) return { ok: false, reason: 'notOnList' };
  const line = own.find((l) => (picked[l.id] ?? 0) + add <= num(l.quantity) + 0.0005);
  if (!line) return { ok: false, reason: 'over' };
  return { ok: true, lineId: line.id, value: { ...picked, [line.id]: round3((picked[line.id] ?? 0) + add) } };
}

export interface ReceiptLine {
  id: string;
  inventoryItemId: string;
  warehouseId: string;
  itemName: string;
  quantity: number;
  unit: string;
}

/**
 * Pindaian di form STT. Baris isian awal dari PO berisi sisa pesanan, bukan hasil hitung: pindaian pertama pada baris
 * mengganti angkanya, berikutnya menambah. {@code expected} = jumlah awal per baris yang sudah pernah dipindai; bila satu
 * barang ada di beberapa baris PO, baris yang belum penuh diisi lebih dulu.
 */
export function applyReceiptScan<T extends ReceiptLine>(
  items: T[],
  expected: Record<string, number>,
  m: ScanMatch,
  makeLine: () => T,
): { ok: true; items: T[]; expected: Record<string, number>; line: T } | { ok: false; unit: string } {
  const add = scanQuantity(m);
  const own = items.filter((it) => it.inventoryItemId === m.itemId);
  if (own.length > 0) {
    const target = own.find((it) => !(it.id in expected) || it.quantity + add <= expected[it.id] + 0.0005) ?? own[own.length - 1];
    if (m.unit && target.unit.toLowerCase() !== m.unit.toLowerCase()) return { ok: false, unit: target.unit };
    const first = !(target.id in expected);
    const line = { ...target, quantity: first ? add : round3(target.quantity + add) };
    return { ok: true, items: items.map((it) => (it.id === target.id ? line : it)), expected: first ? { ...expected, [target.id]: target.quantity } : expected, line };
  }
  const blank = items.find((it) => !it.inventoryItemId && !it.itemName.trim() && !(it.quantity > 0));
  const base = blank ?? makeLine();
  const line = {
    ...base,
    inventoryItemId: m.itemId ?? '',
    itemName: m.itemName ?? '',
    unit: m.unit ?? base.unit,
    quantity: add,
    // Barang yang dipindai berurutan umumnya diterima di gudang yang sama.
    warehouseId: base.warehouseId || [...items].reverse().find((it) => it.warehouseId)?.warehouseId || '',
  };
  return {
    ok: true,
    line,
    items: blank ? items.map((it) => (it.id === blank.id ? line : it)) : [...items, line],
    expected: { ...expected, [line.id]: 0 },
  };
}

/** Nomor seri (id → baris) yang sudah dihitung; dikosongkan untuk baris yang hitungannya diulang dari nol. */
export function forgetSerials(serials: Record<string, string>, lineId: string): Record<string, string> {
  return Object.fromEntries(Object.entries(serials).filter(([, line]) => line !== lineId));
}

/** Isi rak yang cocok dengan barang/lot/nomor seri yang dipindai. */
export function matchContents(rows: StockLocation[], m: ScanMatch): StockLocation[] {
  const available = rows.filter((r) => num(r.quantity) > 0);
  if (m.type === 'lot') return available.filter((r) => r.lotId === m.lotId);
  return m.itemId ? available.filter((r) => r.itemId === m.itemId) : [];
}

/** Kode yang sama dalam jeda singkat = kamera masih melihat label yang sama, bukan pindaian baru. */
export function createRepeatGuard(windowMs = 1500) {
  let last = '';
  let seenAt = 0;
  return (code: string, now: number): boolean => {
    const repeat = code === last && now - seenAt < windowMs;
    last = code;
    seenAt = now;
    return !repeat;
  };
}
