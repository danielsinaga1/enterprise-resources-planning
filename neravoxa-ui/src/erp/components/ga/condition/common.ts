/** Pemantauan kondisi mesin: tipe respons API /ga/maintenance/condition/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import type { StatusTone } from '@/lib/status';

export { errorMessage } from '../permits/common';

export const CM_BASE = '/ga/maintenance/condition';
export const CM_KEY = 'ga-condition';

export const PARAMETERS = ['Vibration', 'Temperature', 'Pressure', 'Current', 'Thickness', 'OilAnalysis', 'Other'] as const;
export type Parameter = (typeof PARAMETERS)[number];
export const DEFAULT_UNITS: Record<Parameter, string> = {
  Vibration: 'mm/s',
  Temperature: '°C',
  Pressure: 'bar',
  Current: 'A',
  Thickness: 'mm',
  OilAnalysis: 'ppm',
  Other: '',
};
export const WO_PRIORITIES = ['MEDIUM', 'HIGH', 'URGENT'] as const;
export type WoPriority = (typeof WO_PRIORITIES)[number];

export type ReadingStatus = 'Normal' | 'Warning' | 'Alarm';
export const READING_TONE: Record<ReadingStatus, StatusTone> = { Normal: 'success', Warning: 'warning', Alarm: 'danger' };
/** Warna penanda grafik per status (token grafik tervalidasi, bukan token teks). */
export const READING_COLOR: Record<ReadingStatus, string> = {
  Normal: 'var(--chart-series)',
  Warning: 'var(--chart-warning)',
  Alarm: 'var(--chart-alarm)',
};

export type Num = string | number | null | undefined;

export interface TrendPoint {
  value: Num;
  status: ReadingStatus;
  at: string;
}

export interface ConditionPoint {
  id: string;
  assetId: string;
  assetCode: string;
  assetName: string;
  name: string;
  parameter: Parameter;
  unit: string;
  warningLow: Num;
  warningHigh: Num;
  alarmLow: Num;
  alarmHigh: Num;
  intervalDays: number | null;
  autoWorkOrder: boolean;
  woPriority: WoPriority;
  isActive: boolean;
  notes: string | null;
  lastValue: Num;
  lastStatus: ReadingStatus | null;
  lastAt: string | null;
  nextDue: string | null;
  overdue: boolean;
  readingCount: number;
  openWorkOrder: { id: string; code: string; status: string } | null;
  trend?: TrendPoint[];
}

export interface Reading {
  id: string;
  value: Num;
  status: ReadingStatus;
  notes: string | null;
  readingAt: string;
  workOrderId: string | null;
  workOrderCode: string | null;
  workOrderStatus: string | null;
  createdByName: string | null;
}

export interface PointDetail extends ConditionPoint {
  readings: Reading[];
}

export interface PointListResponse {
  data: ConditionPoint[];
  total: number;
  page: number;
  limit: number;
  summary: { alarm: number; warning: number; normal: number; noReading: number; overdue: number };
}

export interface ReadingResult {
  reading: { id: string; value: Num; status: ReadingStatus; readingAt: string };
  workOrder: { id: string; code: string } | null;
  existingWorkOrder: { id: string; code: string } | null;
  point: PointDetail;
}

export const pointKey = (id: string | null | undefined) => [CM_KEY, 'point', id] as const;

export function usePoint(id: string | null | undefined) {
  return useQuery({
    queryKey: pointKey(id),
    queryFn: async () => (await api.get<PointDetail>(`${CM_BASE}/points/${id}`)).data,
    enabled: Boolean(id),
  });
}

export function toNum(v: Num): number | null {
  if (v === null || v === undefined || v === '') return null;
  const n = typeof v === 'number' ? v : Number(v);
  return Number.isFinite(n) ? n : null;
}
