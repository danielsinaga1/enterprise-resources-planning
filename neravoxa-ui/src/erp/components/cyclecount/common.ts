/** Hitung siklus: tipe respons API /cycle-counts/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;
export type AbcClass = 'A' | 'B' | 'C';
export type CountStatus = 'Open' | 'Submitted' | 'Cancelled';

export const CC_BASE = '/cycle-counts';
export const CLASS_TONE: Record<AbcClass, StatusTone> = { A: 'danger', B: 'warning', C: 'neutral' };
export const COUNT_TONE: Record<CountStatus, StatusTone> = { Open: 'info', Submitted: 'success', Cancelled: 'neutral' };

export interface CcSettings {
  classAPct: Num;
  classBPct: Num;
  basisDays: number;
  freqADays: number;
  freqBDays: number;
  freqCDays: number;
  tolerancePct: Num;
}

export interface DueRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  abcClass: AbcClass;
  stock: Num;
  lastCounted: string | null;
  nextDue: string;
  daysOverdue: number | null;
  isDue: boolean;
  openCount: string | null;
}

export interface ClassRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  value: Num;
  sharePct: Num;
  cumulativePct: Num;
  autoClass: AbcClass;
  manualClass: AbcClass | null;
  abcClass: AbcClass;
  frequencyDays: number;
}

export interface CountRow {
  id: string;
  countNumber: string;
  date: string;
  warehouseId: string;
  warehouseName: string;
  status: CountStatus;
  notes: string | null;
  countedBy: string | null;
  stockOpnameId: string | null;
  opnameNumber: string | null;
  createdByName: string | null;
  submittedAt: string | null;
  cancelReason: string | null;
  lineCount: number;
  countedCount: number;
}

export interface CountLine {
  id: string;
  lineNo: number;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  abcClass: AbcClass;
  snapshotStock: Num;
  countedQty: Num;
  systemStock: Num;
  difference: Num;
  unitCost: Num;
  notes: string | null;
  varianceValue: Num;
  isAccurate: boolean | null;
}

export interface PreviousCount {
  countedQty: number | null;
  notes: string | null;
}

export const previousCount = (line: CountLine): PreviousCount => ({
  countedQty: line.countedQty == null ? null : num(line.countedQty),
  notes: line.notes ?? null,
});

export interface CountDetail extends CountRow {
  lines: CountLine[];
}

export interface Accuracy {
  days: number;
  tolerancePct: Num;
  byClass: Array<{ abcClass: AbcClass; lines: number; accurate: number; accuracyPct: Num }>;
  lines: number;
  accurate: number;
  accuracyPct: Num;
  absVarianceValue: Num;
  netVarianceValue: Num;
}

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

export function qty(v: Num): string {
  return formatNumber(v, { maxDecimals: 3 });
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function useWarehouses() {
  return useQuery({
    queryKey: ['warehouses', 'cycle-count'],
    queryFn: async () => {
      const res = await api.get('/warehouses');
      const all = (Array.isArray(res.data) ? res.data : res.data.data ?? []) as Array<{ id: string; name: string; isActive?: boolean; isDefault?: boolean }>;
      return all.filter((w) => w.isActive !== false);
    },
    staleTime: 60_000,
  });
}
