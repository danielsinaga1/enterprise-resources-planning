/**
 * Mutu (QC): tipe respons API /quality/** dan helper bersama.
 */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;
export type Stage = 'Receipt' | 'Production';
export type Kind = 'Numeric' | 'PassFail' | 'Text';
export type Result = 'Passed' | 'Failed' | 'Conditional';
export type Disposition = 'ReturnToSupplier' | 'Rework' | 'Scrap' | 'UseAsIs';

export const QC_BASE = '/quality';
export const STAGES: Stage[] = ['Receipt', 'Production'];
export const RESULTS: Result[] = ['Passed', 'Failed', 'Conditional'];
export const DISPOSITIONS: Disposition[] = ['ReturnToSupplier', 'Rework', 'Scrap', 'UseAsIs'];

export const RESULT_TONE: Record<Result, StatusTone> = { Passed: 'success', Failed: 'danger', Conditional: 'warning' };

export interface QcSettings {
  isEnabled: boolean;
  startDate: string | null;
  holdEnabled: boolean;
  activePlans: number;
}

export interface PlanParam {
  id: string;
  sortOrder: number;
  name: string;
  kind: Kind;
  minValue: Num;
  maxValue: Num;
  unit: string | null;
  isRequired: boolean;
}

export interface PlanRow {
  id: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  stage: Stage;
  name: string | null;
  sampleNote: string | null;
  isActive: boolean;
  paramCount: number;
  updatedAt: string;
}

export interface PlanDetail extends PlanRow {
  params: PlanParam[];
}

export interface PendingMovement {
  id: string;
  movementNumber: string;
  date: string;
  stage: Stage;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  quantity: Num;
  warehouseId: string | null;
  warehouseName: string | null;
  referenceType: string;
  referenceId: string;
  referenceNumber: string | null;
  partyName: string | null;
  isCancelled: boolean;
  planId: string | null;
}

export interface InspectionForm extends PendingMovement {
  plan: PlanDetail | null;
  lots: Array<{ id: string; lotNumber: string; expiryDate: string | null }>;
  inspectionNumber: string | null;
}

export interface InspectionResultRow {
  name: string;
  kind: Kind;
  minValue: Num;
  maxValue: Num;
  unit: string | null;
  isRequired: boolean;
  valueNumeric: Num;
  valuePass: boolean | null;
  valueText: string | null;
  passed: boolean | null;
}

export interface InspectionRow {
  id: string;
  inspectionNumber: string;
  stage: Stage;
  stockMovementId: string;
  movementNumber: string;
  referenceType: string;
  referenceId: string;
  referenceNumber: string | null;
  partyName: string | null;
  sourceCancelled: boolean;
  movementDate: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseName: string | null;
  lotId: string | null;
  lotNumber: string | null;
  quantity: Num;
  sampleQty: Num;
  result: Result;
  acceptedQty: Num;
  rejectedQty: Num;
  disposition: Disposition | null;
  dispositionNote: string | null;
  notes: string | null;
  inspectedAt: string;
  inspectedByName: string | null;
  isCancelled: boolean;
  cancelReason: string | null;
}

export interface InspectionDetail extends InspectionRow {
  results: InspectionResultRow[];
}

export const num = (v: Num) => toNumber(v) ?? 0;
export const qty = (v: Num) => formatNumber(num(v), { maxDecimals: 3 });
export const val = (v: Num) => (v == null || v === '' ? '' : formatNumber(num(v), { maxDecimals: 4 }));

/** "≤ 14 %", "0–3 %", "≥ 2" — batas spesifikasi parameter angka. */
export function specLabel(p: { minValue: Num; maxValue: Num; unit: string | null }): string {
  const unit = p.unit ? ` ${p.unit}` : '';
  const hasMin = p.minValue != null && p.minValue !== '';
  const hasMax = p.maxValue != null && p.maxValue !== '';
  if (hasMin && hasMax) return `${val(p.minValue)}–${val(p.maxValue)}${unit}`;
  if (hasMax) return `≤ ${val(p.maxValue)}${unit}`;
  if (hasMin) return `≥ ${val(p.minValue)}${unit}`;
  return unit.trim();
}

/** Lolos/tidak nilai angka terhadap batas (null bila kosong). */
export function withinSpec(value: string, p: { minValue: Num; maxValue: Num }): boolean | null {
  if (value.trim() === '' || Number.isNaN(Number(value))) return null;
  const v = Number(value);
  if (p.minValue != null && p.minValue !== '' && v < num(p.minValue)) return false;
  if (p.maxValue != null && p.maxValue !== '' && v > num(p.maxValue)) return false;
  return true;
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function useQcSettings() {
  return useQuery({
    queryKey: ['quality', 'settings'],
    queryFn: async () => (await api.get<QcSettings>(`${QC_BASE}/settings`)).data,
    staleTime: 30_000,
  });
}
