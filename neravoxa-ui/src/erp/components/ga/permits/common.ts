/** Izin kerja (PTW) pemeliharaan: tipe respons API /ga/maintenance/permits/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import type { StatusTone } from '@/lib/status';

export const PTW_BASE = '/ga/maintenance/permits';
export const PERMIT_ISSUE_CAP = 'maintenance.permit_issue';
export const PTW_KEY = 'ga-permits';

export type PermitStatus = 'Draft' | 'Issued' | 'Suspended' | 'HandedBack' | 'Closed' | 'Cancelled';
export const WORK_TYPES = ['HOT_WORK', 'CONFINED_SPACE', 'ELECTRICAL', 'HEIGHT', 'EXCAVATION', 'GENERAL'] as const;
export type WorkType = (typeof WORK_TYPES)[number];
export const ENERGY_TYPES = ['Electrical', 'Mechanical', 'Hydraulic', 'Pneumatic', 'Thermal', 'Chemical', 'Gravity', 'Other'] as const;
export type EnergyType = (typeof ENERGY_TYPES)[number];
export type IsolationState = 'Planned' | 'Isolated' | 'Verified' | 'Removed';

export const STATUS_TONE: Record<PermitStatus, StatusTone> = {
  Draft: 'neutral',
  Issued: 'success',
  Suspended: 'warning',
  HandedBack: 'info',
  Closed: 'neutral',
  Cancelled: 'neutral',
};

export const ISOLATION_TONE: Record<IsolationState, StatusTone> = {
  Planned: 'neutral',
  Isolated: 'warning',
  Verified: 'success',
  Removed: 'neutral',
};

export type Num = string | number | null | undefined;

export interface PermitRow {
  id: string;
  permitNumber: string;
  status: PermitStatus;
  expired: boolean;
  title: string;
  location: string | null;
  workTypes: WorkType[];
  workOrderId: string | null;
  workOrderCode: string | null;
  workOrderStatus: string | null;
  assetId: string | null;
  assetCode: string | null;
  assetName: string | null;
  validFrom: string;
  validTo: string;
  receiverName: string;
  contractor: string | null;
  isolationCount: number;
  isolationsInPlace: number;
  createdAt: string;
}

export interface PermitCheck {
  id: string;
  label: string;
  workType: string | null;
  required: boolean;
  confirmed: boolean;
  confirmedAt: string | null;
  confirmedByName: string | null;
}

export interface PermitIsolation {
  id: string;
  point: string;
  energyType: EnergyType;
  method: string | null;
  lockNumber: string | null;
  state: IsolationState;
  isolatedAt: string | null;
  isolatedByName: string | null;
  verifiedAt: string | null;
  verifiedByName: string | null;
  removedAt: string | null;
  removedByName: string | null;
}

export interface GasTest {
  id: string;
  testedAt: string;
  o2Pct: Num;
  lelPct: Num;
  h2sPpm: Num;
  coPpm: Num;
  passed: boolean;
  notes: string | null;
  testedByName: string | null;
}

export interface PermitEvent {
  id: string;
  event: string;
  notes: string | null;
  actorName: string | null;
  createdAt: string;
}

export interface PermitDetail extends PermitRow {
  workOrderTitle: string | null;
  hazards: string | null;
  notes: string | null;
  crewCount: number | null;
  receiverUserId: string | null;
  receiverUserName: string | null;
  issuedByName: string | null;
  issuedAt: string | null;
  suspendedAt: string | null;
  suspendReason: string | null;
  handedBackAt: string | null;
  handedBackByName: string | null;
  handbackNotes: string | null;
  closedAt: string | null;
  closedByName: string | null;
  cancelledAt: string | null;
  cancelledByName: string | null;
  cancelReason: string | null;
  createdByName: string | null;
  gasRequired: boolean;
  gasValidHours: number;
  maxValidDays: number;
  checks: PermitCheck[];
  isolations: PermitIsolation[];
  gasTests: GasTest[];
  events: PermitEvent[];
  issueBlockers: string[];
  closeBlockers: string[];
}

export interface PermitListResponse {
  data: PermitRow[];
  total: number;
  page: number;
  limit: number;
  summary: { draft: number; active: number; expired: number; suspended: number; handedBack: number; isolationsInPlace: number };
}

export interface WorkOrderPermits {
  workOrderId: string;
  required: boolean;
  permits: PermitRow[];
  startAllowed: boolean;
  startBlocker: string | null;
}

export const permitKey = (id: string | null | undefined) => [PTW_KEY, 'detail', id] as const;
export const workOrderPermitsKey = (woId: string | null | undefined) => [PTW_KEY, 'work-order', woId] as const;

export function usePermit(id: string | null | undefined) {
  return useQuery({
    queryKey: permitKey(id),
    queryFn: async () => (await api.get<PermitDetail>(`${PTW_BASE}/${id}`)).data,
    enabled: Boolean(id),
  });
}

export function useWorkOrderPermits(woId: string | null | undefined) {
  return useQuery({
    queryKey: workOrderPermitsKey(woId),
    queryFn: async () => (await api.get<WorkOrderPermits>(`${PTW_BASE}/work-orders/${woId}`)).data,
    enabled: Boolean(woId),
  });
}

const pad = (n: number) => String(n).padStart(2, '0');

/** ISO instant → { date: 'YYYY-MM-DD', time: 'HH:mm' } waktu lokal. */
export function toLocalParts(iso: string | null | undefined): { date: string; time: string } {
  if (!iso) return { date: '', time: '' };
  const d = new Date(iso);
  return { date: `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`, time: `${pad(d.getHours())}:${pad(d.getMinutes())}` };
}

/** Tanggal + jam lokal → ISO instant (null bila tanggal kosong). */
export function fromLocalParts(date: string, time: string): string | null {
  if (!date) return null;
  const d = new Date(`${date}T${time || '00:00'}:00`);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

/**
 * Waktu lokal sekarang (+ jam). {@code roundMinutes} > 0 membulatkan ke BAWAH (mis. 15 menit) agar awal masa berlaku
 * tidak jatuh di masa depan; tanpa pembulatan = menit saat ini (pembacaan, uji gas).
 */
export function localPartsFromNow(hours: number, roundMinutes = 0): { date: string; time: string } {
  const d = new Date(Date.now() + hours * 3_600_000);
  if (roundMinutes > 0) d.setMinutes(Math.floor(d.getMinutes() / roundMinutes) * roundMinutes, 0, 0);
  return toLocalParts(d.toISOString());
}

export function errorMessage(err: unknown, fallback: string): string {
  const e = err as { response?: { data?: { error?: unknown } } };
  return typeof e?.response?.data?.error === 'string' ? e.response.data.error : fallback;
}
