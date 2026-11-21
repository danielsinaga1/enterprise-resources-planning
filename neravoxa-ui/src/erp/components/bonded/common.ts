/**
 * Kawasan Berikat: tipe respons API /bonded/** dan helper bersama.
 */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, formatRupiah, toNumber } from '@/lib/format';

export type Num = string | number | null | undefined;
export type Direction = 'In' | 'Out';

export const KB_BASE = '/bonded';
export const CATEGORIES = ['BahanBaku', 'BahanPenolong', 'BarangJadi', 'BarangSisa', 'Mesin', 'Peralatan'] as const;
export type Category = (typeof CATEGORIES)[number];
export const GROUPS = ['material', 'finished', 'scrap', 'equipment'] as const;
export type Group = (typeof GROUPS)[number];
export type SourceType = 'GoodsReceipt' | 'DeliveryOrder' | 'StockMovement' | 'KbScrap';

export interface KbWarehouse {
  id: string;
  code: string;
  name: string;
  isActive: boolean;
  isBonded: boolean;
}

export interface KbSettings {
  isEnabled: boolean;
  operatorName: string | null;
  licenseNumber: string | null;
  licenseDate: string | null;
  customsOffice: string | null;
  startDate: string | null;
  allWarehousesBonded: boolean;
  warehouses: KbWarehouse[];
  unclassifiedItems: number;
}

export interface DocType {
  id: string;
  code: string;
  direction: Direction;
  name: string;
  isActive: boolean;
  sortOrder: number;
  usedCount: number;
}

export interface KbLine {
  sourceType: SourceType;
  sourceId: string;
  sourceNumber: string;
  movementId: string;
  date: string;
  movementType: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  kbCategory: Category | null;
  hsCode: string | null;
  warehouseName: string | null;
  quantity: Num;
  inventoryValue: Num;
  currency: string;
  value: Num;
  valueIdr: Num;
}

export interface KbDocumentRow {
  id: string;
  direction: Direction;
  docTypeId: string;
  docTypeCode: string;
  docTypeName: string;
  ajuNumber: string | null;
  registrationNumber: string;
  registrationDate: string;
  partyId: string | null;
  partyName: string | null;
  partyNameText: string | null;
  countryCode: string | null;
  currency: string;
  exchangeRate: Num;
  customsValue: Num;
  status: 'Active' | 'Cancelled';
  notes: string | null;
  cancelReason: string | null;
  sourceNumbers?: string | null;
  lineCount?: number;
  valueIdr?: Num;
}

export interface KbDocumentDetail extends KbDocumentRow {
  sources: Array<{ sourceType: SourceType; sourceId: string; sourceNumber: string; sourceStatus: string | null }>;
  lines: KbLine[];
}

export interface Candidate {
  sourceType: SourceType;
  sourceId: string;
  number: string;
  date: string;
  partyId: string | null;
  partyName: string | null;
  lineCount: number;
  kbLineCount: number;
  totalQty: Num;
  items: string | null;
}

export const num = (v: Num) => toNumber(v) ?? 0;
export const qty = (v: Num) => formatNumber(num(v), { maxDecimals: 3 });
export const money = (v: Num) => formatRupiah(num(v));
export const amount = (v: Num, currency: string) =>
  currency === 'IDR' ? formatRupiah(num(v)) : `${currency} ${formatNumber(num(v), { maxDecimals: 2 })}`;

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function monthStartIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-01`;
}

export function useKbSettings() {
  return useQuery({
    queryKey: ['bonded', 'settings'],
    queryFn: async () => (await api.get<KbSettings>(`${KB_BASE}/settings`)).data,
    staleTime: 30_000,
  });
}

export function useDocTypes(activeOnly = false) {
  return useQuery({
    queryKey: ['bonded', 'doc-types', activeOnly],
    queryFn: async () => (await api.get<DocType[]>(`${KB_BASE}/document-types`, { params: { active: activeOnly } })).data,
    staleTime: 30_000,
  });
}
