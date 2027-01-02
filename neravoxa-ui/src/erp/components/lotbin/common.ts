/**
 * Lot & Rak: tipe respons API /lot-bin/** dan helper bersama.
 */
import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import type { TFunction } from 'i18next';
import api from '@/lib/api';
import { formatNumber, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;
export type Direction = 'In' | 'Out';

export const LB_BASE = '/lot-bin';

export interface LbSettings {
  isEnabled: boolean;
  startDate: string | null;
  expiryWarningDays: number;
  trackedItems: number;
  binWarehouses: number;
}

export interface Bin {
  id: string;
  warehouseId: string;
  warehouseName: string;
  code: string;
  name: string | null;
  zone: string | null;
  isActive: boolean;
  sortOrder: number;
  quantity: Num;
}

export interface ItemSetting {
  id: string;
  code: string;
  name: string;
  unit: string;
  currentStock: Num;
  trackLots: boolean;
  trackExpiry: boolean;
  shelfLifeDays: number | null;
  lotCount: number;
}

export interface Lot {
  id: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  lotNumber: string;
  mfgDate: string | null;
  expiryDate: string | null;
  notes: string | null;
  daysLeft: number | null;
  quantity: Num;
}

export interface PendingMovement {
  id: string;
  movementNumber: string;
  date: string;
  movementType: string;
  direction: Direction;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string | null;
  quantity: Num;
  allocated: Num;
  remaining: Num;
  referenceType: string | null;
  referenceId: string | null;
  referenceNumber: string | null;
  partyName: string | null;
  trackLots: boolean;
  trackExpiry: boolean;
  hasBins: boolean;
}

export interface PendingResult {
  data: PendingMovement[];
  counts?: { in: number; out: number };
  enabled: boolean;
}

export interface AllocationRow {
  id: string;
  binId: string | null;
  binCode: string | null;
  lotId: string | null;
  lotNumber: string | null;
  expiryDate: string | null;
  quantity: Num;
}

export interface AvailableRow {
  binId: string | null;
  binCode: string | null;
  lotId: string | null;
  lotNumber: string | null;
  expiryDate: string | null;
  quantity: Num;
}

export interface MovementDetail extends PendingMovement {
  isCancelled: boolean;
  allocations: AllocationRow[];
  bins: Bin[];
  available: AvailableRow[];
  lots: Array<{ id: string; lotNumber: string; expiryDate: string | null }>;
  suggestedLots?: Array<{ lotId: string; lotNumber: string; expiryDate: string | null; quantity: Num }>;
  beforeStart: boolean;
}

export interface StockRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string;
  binId: string | null;
  binCode: string | null;
  zone: string | null;
  lotId: string | null;
  lotNumber: string | null;
  mfgDate: string | null;
  expiryDate: string | null;
  daysLeft: number | null;
  quantity: Num;
}

export interface UnallocatedRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string;
  stock: Num;
  allocated: Num;
  unallocated: Num;
}

export interface StockResult {
  data: StockRow[];
  unallocated: UnallocatedRow[];
  warningDays: number;
  enabled: boolean;
}

export interface ExpiryRow {
  lotId: string;
  lotNumber: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  expiryDate: string;
  daysLeft: number;
  quantity: Num;
  locations: string | null;
}

export interface OpeningInfo {
  stockAtStart: Num;
  allocated: Num;
  available: Num;
  startDate: string;
  itemName: string;
  unit: string;
  trackLots: boolean;
  trackExpiry: boolean;
  shelfLifeDays: number | null;
  hasBins: boolean;
  rows: Array<{ id: string; binCode: string | null; lotNumber: string | null; expiryDate: string | null; quantity: Num }>;
}

export interface BinTransfer {
  id: string;
  transferNumber: string;
  date: string;
  itemName: string;
  unit: string;
  warehouseName: string;
  fromBin: string;
  toBin: string;
  lotNumber: string | null;
  quantity: Num;
  notes: string | null;
  isCancelled: boolean;
}

/** Baris alokasi di form (penyimpanan, pengambilan, saldo awal). */
export interface LineForm {
  key: string;
  binId: string;
  /** Id lot yang ada; kosong = lot baru dari lotNumber (barang masuk). */
  lotId: string;
  lotNumber: string;
  mfgDate: string;
  expiryDate: string;
  quantity: string;
}

export const newLine = (patch: Partial<LineForm> = {}): LineForm => ({
  key: Math.random().toString(36).slice(2),
  binId: '',
  lotId: '',
  lotNumber: '',
  mfgDate: '',
  expiryDate: '',
  quantity: '',
  ...patch,
});

/** Body baris untuk API: lot yang ada dikirim sebagai lotId, lot baru sebagai nomor + tanggal. */
export function lineBody(l: LineForm, trackLots: boolean) {
  return {
    binId: l.binId || null,
    lotId: trackLots && l.lotId ? l.lotId : null,
    lotNumber: trackLots && !l.lotId && l.lotNumber.trim() ? l.lotNumber.trim() : null,
    mfgDate: trackLots && !l.lotId && l.mfgDate ? l.mfgDate : null,
    expiryDate: trackLots && !l.lotId && l.expiryDate ? l.expiryDate : null,
    quantity: Number(l.quantity),
  };
}

export const num = (v: Num) => toNumber(v) ?? 0;
export const qty = (v: Num) => formatNumber(num(v), { maxDecimals: 3 });

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** "12 hari lagi" / "hari ini" / "lewat 3 hari". */
export function daysLabel(t: TFunction<'lotbin'>, daysLeft: number): string {
  if (daysLeft < 0) return t('expiry.expiredAgo', { count: -daysLeft });
  if (daysLeft === 0) return t('expiry.today');
  return t('expiry.daysLeft', { count: daysLeft });
}

/** Warna sisa umur lot: lewat = merah, dalam batas peringatan = kuning. */
export function expiryTone(daysLeft: number | null | undefined, warningDays: number): StatusTone {
  if (daysLeft == null) return 'neutral';
  if (daysLeft < 0) return 'danger';
  if (daysLeft <= warningDays) return 'warning';
  return 'success';
}

/** Nilai yang baru diteruskan setelah tidak berubah selama {@code ms} (kotak cari, input angka). */
export function useDebounced<T>(value: T, ms = 300): T {
  const [v, setV] = useState(value);
  useEffect(() => {
    const timer = window.setTimeout(() => setV(value), ms);
    return () => window.clearTimeout(timer);
  }, [value, ms]);
  return v;
}

export function useLbSettings() {
  return useQuery({
    queryKey: ['lotbin', 'settings'],
    queryFn: async () => (await api.get<LbSettings>(`${LB_BASE}/settings`)).data,
    staleTime: 30_000,
  });
}

/** Rak gudang (aktif saja bila activeOnly). */
export function useBins(warehouseId: string | null | undefined, activeOnly = true) {
  return useQuery({
    queryKey: ['lotbin', 'bins', warehouseId ?? 'all', activeOnly],
    queryFn: async () => (await api.get<Bin[]>(`${LB_BASE}/bins`, { params: { warehouseId: warehouseId || undefined, active: activeOnly } })).data,
    enabled: warehouseId !== null,
  });
}

/** Lot milik satu item (untuk memilih lot yang ada). */
export function useItemLots(itemId: string | null | undefined) {
  return useQuery({
    queryKey: ['lotbin', 'lots', 'item', itemId],
    queryFn: async () => (await api.get<{ data: Lot[] }>(`${LB_BASE}/lots`, { params: { itemId, limit: 200 } })).data.data,
    enabled: !!itemId,
  });
}

