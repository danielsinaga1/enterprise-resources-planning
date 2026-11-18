/** Usulan pembayaran massal: tipe respons API /payment-runs/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;
export type RunStatus = 'Draft' | 'Approved' | 'Paid' | 'Cancelled';

export const PR_BASE = '/payment-runs';
export const RUN_STATUSES: RunStatus[] = ['Draft', 'Approved', 'Paid', 'Cancelled'];
export const RUN_TONE: Record<RunStatus, StatusTone> = { Draft: 'neutral', Approved: 'info', Paid: 'success', Cancelled: 'warning' };

export interface PartyBank {
  id: string;
  partyId: string;
  bankName: string;
  bankCode: string | null;
  accountNumber: string;
  accountName: string;
  isDefault: boolean;
}

export interface Candidate {
  partyId: string;
  partyName: string;
  dueAmount: Num;
  totalOutstanding: Num;
  bank: PartyBank | null;
  invoices: Array<{ id: string; invoiceNumber: string; date: string; dueDate: string; outstanding: Num }>;
}

export interface RunRow {
  id: string;
  runNumber: string;
  paymentDate: string;
  dueUntil: string;
  accountId: string;
  accountNumber: string;
  accountName: string;
  status: RunStatus;
  notes: string | null;
  createdByName: string | null;
  createdById: string;
  approvedByName: string | null;
  approvedAt: string | null;
  paidAt: string | null;
  cancelReason: string | null;
  lineCount: number;
  totalAmount: Num;
}

export interface RunLine {
  id: string;
  partyId: string;
  partyName: string;
  amount: Num;
  bankName: string | null;
  bankCode: string | null;
  bankAccountNumber: string | null;
  bankAccountName: string | null;
  notes: string | null;
  paymentId: string | null;
  paymentNumber: string | null;
  paymentStatus: string | null;
  openOutstanding: Num;
}

export interface RunDetail extends RunRow {
  lines: RunLine[];
}

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function useCashAccounts() {
  return useQuery({
    queryKey: ['cash-accounts'],
    queryFn: async () => {
      const res = await api.get('/coa/flat');
      const all = (res.data.data ?? res.data) as Array<{ id: string; accountNumber: string; name: string; isGroup: boolean; accountType: string }>;
      return all.filter((a) => !a.isGroup && a.accountType === 'ASSET' && a.accountNumber.startsWith('1.1'));
    },
    staleTime: 60_000,
  });
}
