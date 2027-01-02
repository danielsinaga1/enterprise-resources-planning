/**
 * Reservasi stok & pick list: tipe respons API /stock-reservations/** dan /pick-lists/** serta helper bersama.
 */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;
export type SourceType = 'SalesOrder' | 'ProductionOrder';
export type ReservationStatus = 'Open' | 'Fulfilled' | 'Released';
export type PickStatus = 'Open' | 'Picked' | 'Delivered' | 'Cancelled';

export const RS_BASE = '/stock-reservations';
export const PL_BASE = '/pick-lists';
export const PICK_STATUSES: PickStatus[] = ['Open', 'Picked', 'Delivered', 'Cancelled'];
export const PICK_TONE: Record<PickStatus, StatusTone> = { Open: 'info', Picked: 'warning', Delivered: 'success', Cancelled: 'neutral' };
export const RES_TONE: Record<ReservationStatus, StatusTone> = { Open: 'info', Fulfilled: 'success', Released: 'neutral' };

export interface ReservationSettings {
  isEnabled: boolean;
  activeReservations: number;
  openPickLists: number;
}

export interface Availability {
  stock: Num;
  qcHeld: Num;
  reserved: Num;
  available: Num;
}

export interface AvailabilityRow extends Availability {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string;
}

export interface ReservationRow {
  id: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string;
  sourceType: SourceType;
  sourceId: string;
  sourceLineId: string;
  sourceNumber: string | null;
  sourceParty: string | null;
  quantity: Num;
  openQty: Num;
  notes: string | null;
  isReleased: boolean;
  releaseReason: string | null;
  releasedAt: string | null;
  createdAt: string;
  createdByName: string | null;
  status: ReservationStatus;
}

export interface SourceLine {
  lineId: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  quantity: Num;
  remaining: Num;
  reservedOpen: Num;
  reservations: Array<{ id: string; warehouseId: string; warehouseName: string; quantity: Num; openQty: Num }>;
  availability?: Availability;
}

export interface SourceDetail {
  sourceType: SourceType;
  sourceId: string;
  number: string;
  status: string;
  party: string | null;
  reservable: boolean;
  isEnabled: boolean;
  warehouseId: string | null;
  reservedTotal: Num;
  lines: SourceLine[];
  changed?: number;
  shortfalls?: Array<{ itemName: string; unit: string; needed: Num; reserved: Num }>;
}

export interface PickListRow {
  id: string;
  pickNumber: string;
  date: string;
  status: PickStatus;
  warehouseId: string;
  warehouseName: string;
  salesOrderId: string;
  soNumber: string;
  customerName: string;
  notes: string | null;
  deliveryOrderId: string | null;
  doNumber: string | null;
  doStatus: string | null;
  pickedAt: string | null;
  pickedByName: string | null;
  cancelReason: string | null;
  createdAt: string;
  createdByName: string | null;
  lineCount: number;
}

export interface PickListLine {
  id: string;
  lineNo: number;
  salesOrderItemId: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  quantity: Num;
  pickedQty: Num;
  locationHint: string | null;
  soRemaining: Num;
  reservedQty: Num;
}

export interface PickListDetail extends PickListRow {
  lines: PickListLine[];
  deliveryOrder?: { id: string; doNumber: string };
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

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function useReservationSettings() {
  return useQuery({
    queryKey: ['stock-reservations', 'settings'],
    queryFn: async () => (await api.get<ReservationSettings>(`${RS_BASE}/settings`)).data,
    staleTime: 30_000,
  });
}

export function useWarehouseOptions() {
  return useQuery({
    queryKey: ['warehouses', 'reservation-options'],
    queryFn: async () => {
      const res = await api.get('/warehouses');
      const all = (Array.isArray(res.data) ? res.data : res.data.data ?? []) as Array<{ id: string; name: string; isActive?: boolean; isDefault?: boolean }>;
      return all.filter((w) => w.isActive !== false);
    },
    staleTime: 60_000,
  });
}
