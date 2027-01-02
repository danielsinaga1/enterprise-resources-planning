/** Routing & kapasitas: tipe respons API /routing/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, toNumber } from '@/lib/format';

export { errorMessage } from '../lotbin/common';

export type Num = string | number | null | undefined;
export const RT_BASE = '/routing';
export type OpStatus = 'Pending' | 'InProgress' | 'Done';

export interface WorkCenter {
  id: string;
  code: string;
  name: string;
  hoursPerDay: Num;
  units: number;
  efficiencyPct: Num;
  workingDays: string;
  hourlyCost: Num;
  costCenterId: string | null;
  costCenterCode: string | null;
  costCenterName: string | null;
  isActive: boolean;
  notes: string | null;
  routingCount: number;
  openHours: Num;
  dailyCapacity: Num;
}

export interface OpReport {
  id: string;
  date: string;
  hours: Num;
  goodQty: Num;
  scrapQty: Num;
  operator: string | null;
  notes: string | null;
  createdByName: string | null;
}

export interface Operation {
  id: string;
  productionOrderId: string;
  opNo: number;
  name: string;
  workCenterId: string;
  workCenterCode: string;
  workCenterName: string;
  hourlyCost: Num;
  setupMinutes: Num;
  runMinutes: Num;
  plannedQty: Num;
  plannedHours: Num;
  plannedStart: string | null;
  plannedEnd: string | null;
  status: OpStatus;
  actualHours: Num;
  goodQty: Num;
  scrapQty: Num;
  startedAt: string | null;
  finishedAt: string | null;
  standardCost: Num;
  actualCost: Num;
  isLate: boolean;
  reports?: OpReport[];
  orderNumber?: string;
  orderStatus?: string;
  orderPlannedEnd?: string | null;
  itemName?: string;
  unit?: string;
  remainingHours?: Num;
  loadStart?: string;
  loadEnd?: string;
  lateVsOrder?: boolean;
}

export interface RoutingSummary {
  operations: number;
  done: number;
  plannedHours: Num;
  actualHours: Num;
  standardCost: Num;
  actualCost: Num;
  scheduledEnd: string | null;
  lateVsPlan: boolean;
}

export interface BomRouting {
  id: string;
  bomNumber: string;
  version: string;
  outputQty: Num;
  itemName: string;
  unit: string;
  batchHours: Num;
  batchCost: Num;
  unitCost: Num;
  draftOrders: number;
  operations: Array<{ id: string; opNo: number; name: string; workCenterId: string; workCenterCode: string; workCenterName: string; hourlyCost: Num;
    setupMinutes: Num; runMinutes: Num; notes: string | null; batchHours: Num; batchCost: Num }>;
}

export interface CapacityResult {
  from: string;
  to: string;
  days: string[];
  includeDraft: boolean;
  workCenters: Array<{ id: string; code: string; name: string; dailyCapacity: Num; available: Num; load: Num; utilizationPct: Num; overloadDays: number;
    loadAfterRange: Num; days: Array<{ date: string; available: Num; load: Num }> }>;
  operations: Operation[];
}

export interface Downtime {
  id: string;
  workCenterId: string | null;
  workCenterCode: string | null;
  workCenterName: string | null;
  date: string;
  hours: Num;
  reason: string | null;
}

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

export function hours(v: Num): string {
  return formatNumber(v, { maxDecimals: 2 });
}

/** Sen..Min, urutan sama dengan working_days. */
export const WEEKDAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'] as const;

export function useWorkCenters(activeOnly = false) {
  return useQuery({
    queryKey: ['routing', 'work-centers', activeOnly],
    queryFn: async () => (await api.get<WorkCenter[]>(`${RT_BASE}/work-centers`, { params: { active: activeOnly || undefined } })).data,
    staleTime: 30_000,
  });
}

/** Warna sel beban: hijau < 85%, kuning 85–100%, merah > 100%, abu bila tidak ada kapasitas. */
export function loadTone(load: Num, available: Num): 'none' | 'ok' | 'busy' | 'over' | 'closed' {
  const l = num(load);
  const a = num(available);
  if (a <= 0) return l > 0 ? 'over' : 'closed';
  if (l <= 0) return 'none';
  const pct = (l / a) * 100;
  return pct > 100.05 ? 'over' : pct >= 85 ? 'busy' : 'ok';
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function addDays(iso: string, n: number): string {
  const [y, m, d] = iso.split('-').map(Number);
  const dt = new Date(y, m - 1, d + n);
  return `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, '0')}-${String(dt.getDate()).padStart(2, '0')}`;
}
