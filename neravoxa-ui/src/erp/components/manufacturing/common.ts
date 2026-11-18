/**
 * BOM & Perintah Produksi: tipe respons API /boms/** & /production-orders/** dan helper bersama.
 */
import type { Operation, RoutingSummary } from '../routing/common';
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, formatRupiah, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;

export const BOM_BASE = '/boms';
export const SPK_BASE = '/production-orders';

export const ORDER_STATUSES = ['Draft', 'Released', 'InProgress', 'Completed', 'Cancelled'] as const;
export type OrderStatus = (typeof ORDER_STATUSES)[number];

export const STATUS_TONE: Record<OrderStatus, StatusTone> = {
  Draft: 'neutral',
  Released: 'info',
  InProgress: 'primary',
  Completed: 'success',
  Cancelled: 'neutral',
};

export interface BomRow {
  id: string;
  bomNumber: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  version: string;
  name: string | null;
  outputQty: Num;
  isActive: boolean;
  isDefault: boolean;
  notes: string | null;
  updatedAt: string;
  inputCount: number;
  byProductCount: number;
  orderCount: number;
  unitCost: Num;
}

export interface BomLine {
  id: string;
  lineNo: number;
  lineType: 'Input' | 'ByProduct';
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  quantity: Num;
  grossQty?: Num;
  scrapPct: Num;
  unitValue: Num;
  notes: string | null;
  averageCost: Num;
  itemActive: boolean;
  lineValue: Num;
}

export interface BomDetail extends BomRow {
  lines: BomLine[];
  processes: Array<{ id: string; name: string }>;
  cost: { materialCost: Num; byProductValue: Num; netCost: Num; unitCost: Num };
}

export interface OrderRow {
  id: string;
  orderNumber: string;
  date: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  bomId: string;
  bomNumber: string;
  bomVersion: string;
  plannedQty: Num;
  producedQty: Num;
  progressPct: Num;
  warehouseId: string;
  warehouseName: string | null;
  plannedStart: string | null;
  plannedEnd: string | null;
  salesOrderId: string | null;
  salesOrderNumber: string | null;
  customerName: string | null;
  status: OrderStatus;
  notes: string | null;
  completionNote: string | null;
  cancelReason: string | null;
  releasedAt: string | null;
  completedAt: string | null;
  cancelledAt: string | null;
  createdAt: string;
  createdByName: string | null;
  isLate: boolean;
}

export interface OrderLine {
  id: string;
  lineNo: number;
  lineType: 'Input' | 'ByProduct';
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  requiredQty: Num;
  scrapPct: Num;
  unitValue: Num;
  notes: string | null;
  averageCost: Num;
  actualQty: Num;
  standardQty: Num;
  varianceQty: Num;
  variancePct: Num;
  remainingQty?: Num;
  available: Num;
  otherDemand: Num;
  shortage?: Num;
  shortageAll?: Num;
  standardCost?: Num;
  /** Bahan setengah jadi: punya BOM default aktif (kekurangannya dibuat SPK komponen, bukan SPP). */
  manufactured: boolean;
}

export interface OrderDetail extends OrderRow {
  lines: OrderLine[];
  runs: Array<{ id: string; runNumber: string; date: string; isCancelled: boolean; materialCost: Num; unitHpp: Num; yieldPct: Num; quantity: Num }>;
  drafts: Array<{ id: string; draftNumber: string; status: string; date: string; quantity: Num }>;
  requisitions: Array<{ id: string; prNumber: string; status: string; date: string }>;
  operations?: Operation[];
  routing?: RoutingSummary;
  summary: {
    plannedQty: Num;
    producedQty: Num;
    inDraftQty: Num;
    remainingQty: Num;
    suggestedRunQty: Num;
    actualMaterialCost: Num;
    standardMaterialCost: Num;
    averageUnitHpp: Num;
    shortageLines: number;
    bomUnitCost: Num;
  };
}

export interface OrderListResult {
  data: OrderRow[];
  total: number;
  counts: { Draft: number; Released: number; InProgress: number; late: number };
}

export const num = (v: Num) => toNumber(v) ?? 0;
export const qty = (v: Num) => formatNumber(num(v), { maxDecimals: 3 });
export const money = (v: Num) => formatRupiah(num(v));

/** Label "… ({{unit}})" sebelum item dipilih (satuan masih kosong): buang kurung kosongnya. */
export const unitLabel = (label: string) => label.replace(/\s*\(\s*\)\s*$/, '');

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** BOM aktif sebuah produk (default dulu). */
export function useBomOptions(itemId: string | null | undefined) {
  return useQuery({
    queryKey: ['manufacturing', 'bom-options', itemId],
    queryFn: async () => (await api.get<BomRow[]>(`${BOM_BASE}/options`, { params: { itemId } })).data,
    enabled: !!itemId,
  });
}

/** Master proses produksi aktif (untuk urutan proses BOM). */
export function useProcessOptions(enabled = true) {
  return useQuery({
    queryKey: ['production-processes', 'options'],
    queryFn: async () => {
      const res = await api.get('/inventory/production-processes', { params: { active: true } });
      const rows = (res.data.data ?? res.data) as Array<{ id: string; name: string; isActive?: boolean; sortOrder?: number }>;
      return rows.filter((p) => p.isActive !== false);
    },
    enabled,
    staleTime: 60_000,
  });
}
