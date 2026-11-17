/** Pemasok Disetujui (ASL): tipe respons API /approved-suppliers/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import type { StatusTone } from '@/lib/status';

export type AslMode = 'Off' | 'Warn' | 'Block';
export type AslStatus = 'Approved' | 'Conditional' | 'Blocked';
export type AslEffective = AslStatus | 'Expired' | 'Scheduled';
export type AslState = 'Uncontrolled' | 'Approved' | 'Conditional' | 'NotApproved' | 'Expired' | 'Blocked';

export const ASL_BASE = '/approved-suppliers';
export const ASL_MODES: AslMode[] = ['Off', 'Warn', 'Block'];
export const ASL_STATUSES: AslStatus[] = ['Approved', 'Conditional', 'Blocked'];
export const EFFECTIVE_TONE: Record<AslEffective, StatusTone> = {
  Approved: 'success', Conditional: 'warning', Blocked: 'danger', Expired: 'neutral', Scheduled: 'info',
};

export interface AslSettings {
  mode: AslMode;
  controlledItems: number;
  entries: number;
}

export interface AslRow {
  id: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  partyId: string;
  partyName: string;
  status: AslStatus;
  validFrom: string | null;
  validTo: string | null;
  supplierItemCode: string | null;
  leadTimeDays: number | null;
  notes: string | null;
  approvedByName: string | null;
  updatedAt: string;
  effectiveStatus: AslEffective;
}

export interface AslCheck {
  mode: AslMode;
  items: Array<{ itemId: string; itemName: string; state: AslState; message: string | null }>;
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function useAslSettings() {
  return useQuery({
    queryKey: ['approved-suppliers', 'settings'],
    queryFn: async () => (await api.get<AslSettings>(`${ASL_BASE}/settings`)).data,
    staleTime: 30_000,
  });
}
