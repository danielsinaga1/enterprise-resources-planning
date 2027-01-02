/** Jadwal kirim Sales Order: tipe respons API /delivery-schedule & /sales-orders/:id/schedule dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';
import type { Paginated } from '@/components/shared';

export { errorMessage } from '../pricing/common';

export type Num = string | number | null | undefined;

export const DS_BASE = '/delivery-schedule';
/** Awalan query key halaman Jadwal Kirim (rencana & ketepatan kirim). */
export const DS_KEY = 'delivery-schedule';

export type SlotStatus = 'Delivered' | 'Overdue' | 'DueToday' | 'Soon' | 'Upcoming' | 'Unscheduled';

export const SLOT_TONE: Record<SlotStatus, StatusTone> = {
  Delivered: 'success',
  Overdue: 'danger',
  DueToday: 'warning',
  Soon: 'info',
  Upcoming: 'neutral',
  Unscheduled: 'neutral',
};

export interface ScheduleSlot {
  /** null = jadwal bawaan (tanggal kirim SO). */
  id: string | null;
  date: string | null;
  quantity: Num;
  notes: string | null;
  delivered: Num;
  remaining: Num;
  status: SlotStatus;
  partial: boolean;
  completedOn: string | null;
  completedBy: string | null;
  daysLate: number;
  onTime: boolean | null;
}

export interface ScheduleLine {
  salesOrderItemId: string;
  itemName: string;
  itemCode: string | null;
  unit: string;
  quantity: Num;
  delivered: Num;
  explicit: boolean;
  slots: ScheduleSlot[];
}

export interface ScheduleEntry {
  date: string | null;
  quantity: Num;
  notes?: string | null;
}

export interface ScheduleChange {
  salesOrderItemId: string;
  itemName: string;
  unit: string;
  /** null = jadwal bawaan. */
  before: ScheduleEntry[] | null;
  after: ScheduleEntry[] | null;
}

export interface ScheduleLog {
  id: string;
  createdAt: string;
  changedBy: string | null;
  reason: string | null;
  changes: ScheduleChange[];
}

export interface OrderSchedule {
  salesOrderId: string;
  soNumber: string;
  status: string;
  soDate: string;
  expectedDelivery: string | null;
  asOf: string;
  editable: boolean;
  reasonRequired: boolean;
  lines: ScheduleLine[];
  logs: ScheduleLog[];
}

export interface PlanRow {
  key: string;
  slotId: string | null;
  explicit: boolean;
  salesOrderId: string;
  soNumber: string;
  soDate: string | null;
  customerRefNo: string | null;
  partyId: string;
  partyName: string;
  salesOrderItemId: string;
  inventoryItemId: string | null;
  itemCode: string | null;
  itemName: string;
  unit: string;
  plannedDate: string | null;
  quantity: Num;
  delivered: Num;
  remaining: Num;
  status: Exclude<SlotStatus, 'Delivered'>;
  partial: boolean;
  daysLate: number;
  onHand: Num;
  shortage: Num;
  notes: string | null;
}

export interface PlanBucket {
  rows: number;
  orders: number;
}

export interface PlanResponse extends Paginated<PlanRow> {
  asOf: string;
  summary: {
    overdue: PlanBucket;
    dueToday: PlanBucket;
    soon: PlanBucket;
    upcoming: PlanBucket;
    unscheduled: PlanBucket;
    short: { rows: number };
  };
}

export interface PerfTally {
  rows: number;
  onTime: number;
  late: number;
  openLate: number;
  notDue: number;
  onTimePct: Num;
  avgDaysLate: Num;
}

export interface PerfCustomer extends PerfTally {
  partyId: string;
  partyName: string;
}

export interface PerfMonth extends PerfTally {
  month: string;
}

export interface PerfLateRow {
  key: string;
  salesOrderId: string;
  soNumber: string;
  partyName: string;
  itemName: string;
  unit: string;
  plannedDate: string;
  quantity: Num;
  delivered: Num;
  completedOn: string | null;
  completedBy: string | null;
  daysLate: number;
  outcome: 'Late' | 'OpenLate';
}

export interface Performance {
  from: string;
  to: string;
  toleranceDays: number;
  asOf: string;
  totals: PerfTally;
  byCustomer: PerfCustomer[];
  byMonth: PerfMonth[];
  lateRows: PerfLateRow[];
  lateRowCount: number;
}

/** Ringkasan jadwal di baris daftar SO (null bila SO tidak terbuka). */
export interface OrderScheduleFlags {
  nextDelivery: string | null;
  overdue: number;
  unscheduled: number;
}

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

/** Kuantitas tanpa nol di belakang koma: "1.250,5". */
export function qty(v: Num): string {
  return formatNumber(v ?? 0, { maxDecimals: 3 });
}

export function scheduleKey(soId: string | null | undefined) {
  return ['sales-order-schedule', soId] as const;
}

export function useOrderSchedule(soId: string | null | undefined, enabled = true) {
  return useQuery({
    queryKey: scheduleKey(soId),
    queryFn: async () => (await api.get<OrderSchedule>(`/sales-orders/${soId}/schedule`)).data,
    enabled: Boolean(soId) && enabled,
  });
}

/**
 * Sisa kirim yang jatuh tempo s.d. {@code date} (YYYY-MM-DD) untuk satu baris: jadwal bertanggal ≤ tanggal itu plus jadwal
 * tanpa tanggal.
 */
export function dueBy(line: ScheduleLine | undefined, date: string): number {
  if (!line) return 0;
  return line.slots.reduce((sum, s) => (s.status !== 'Delivered' && (!s.date || s.date <= date) ? sum + num(s.remaining) : sum), 0);
}

/** Tambah {@code days} hari ke tanggal YYYY-MM-DD (kalender lokal). */
export function addDays(date: string, days: number): string {
  const [y, m, d] = date.split('-').map(Number);
  const v = new Date(y, m - 1, d + days);
  return `${v.getFullYear()}-${String(v.getMonth() + 1).padStart(2, '0')}-${String(v.getDate()).padStart(2, '0')}`;
}

/** Tambah {@code months} bulan (tanggal dipotong ke akhir bulan bila perlu). */
export function addMonths(date: string, months: number): string {
  const [y, m, d] = date.split('-').map(Number);
  const first = new Date(y, m - 1 + months, 1);
  const last = new Date(first.getFullYear(), first.getMonth() + 1, 0).getDate();
  const v = new Date(first.getFullYear(), first.getMonth(), Math.min(d, last));
  return `${v.getFullYear()}-${String(v.getMonth() + 1).padStart(2, '0')}-${String(v.getDate()).padStart(2, '0')}`;
}

/**
 * Bagi {@code total} menjadi {@code count} kiriman sama besar (3 desimal); selisih pembulatan masuk ke kiriman terakhir.
 * Interval antarkiriman: mingguan, dua mingguan, atau bulanan.
 */
export function splitEvenly(total: number, count: number, start: string, every: 'Weekly' | 'Biweekly' | 'Monthly'): Array<{ date: string; quantity: number }> {
  const n = Math.max(1, Math.min(52, Math.floor(count)));
  const part = Math.floor((total / n) * 1000) / 1000;
  const rows: Array<{ date: string; quantity: number }> = [];
  for (let i = 0; i < n; i++) {
    const date = every === 'Monthly' ? addMonths(start, i) : addDays(start, i * (every === 'Weekly' ? 7 : 14));
    rows.push({ date, quantity: part });
  }
  const rest = Math.round((total - part * (n - 1)) * 1000) / 1000;
  rows[n - 1] = { ...rows[n - 1], quantity: rest };
  return rows.filter((r) => r.quantity > 0);
}
