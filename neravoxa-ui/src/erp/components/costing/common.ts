/** Pusat biaya & anggaran: tipe respons API /cost-accounting/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { toNumber } from '@/lib/format';

export type Num = string | number | null | undefined;
export type RootType = 'REVENUE' | 'EXPENSE';

export const CA_BASE = '/cost-accounting';

export interface CostCenter {
  id: string;
  code: string;
  name: string;
  branchId: string;
  branchName: string;
  isActive: boolean;
  ruleCount: number;
}

export interface PlAccount {
  id: string;
  accountNumber: string;
  name: string;
  rootType: RootType;
}

export interface CostRule {
  accountId: string;
  accountNumber: string;
  accountName: string;
  costCenterId: string;
  costCenterCode: string;
  costCenterName: string;
}

export interface CostLine {
  id: string;
  journalId: string;
  entryNumber: string;
  date: string;
  narration: string | null;
  description: string | null;
  accountId: string;
  accountNumber: string;
  accountName: string;
  rootType: RootType;
  debit: Num;
  credit: Num;
  amount: Num;
  costCenterId: string | null;
  costCenterCode: string | null;
  costCenterName: string | null;
  source: 'Manual' | 'Rule' | 'Bulk' | null;
}

export interface ProfitLossByCc {
  startDate: string;
  endDate: string;
  costCenters: Array<{ id: string; code: string; name: string }>;
  rows: Array<{ accountId: string; accountNumber: string; accountName: string; rootType: RootType; byCostCenter: Record<string, Num>; total: Num }>;
  netByCostCenter: Record<string, Num>;
  totalRevenue: Num;
  totalExpense: Num;
  netIncome: Num;
  untaggedAbs: Num;
}

export interface BudgetSummary {
  id: string;
  fiscalYearId: string;
  fiscalYearName: string;
  name: string;
  status: 'Draft' | 'Approved';
  notes: string | null;
  approvedByName: string | null;
  approvedAt: string | null;
  expenseTotal: Num;
  revenueTotal: Num;
  updatedAt: string;
}

export interface BudgetRow {
  accountId: string;
  accountNumber: string;
  accountName: string;
  rootType: RootType;
  costCenterId: string | null;
  costCenterCode: string | null;
  costCenterName: string | null;
  amounts: Record<string, Num>;
}

export interface BudgetDetail extends BudgetSummary {
  periods: string[];
  rows: BudgetRow[];
}

export interface VsActualRow extends BudgetRow {
  actuals: Record<string, Num>;
  budgetToDate: Num;
  actualToDate: Num;
  variance: Num;
  usedPct: Num;
  isOver: boolean;
}

export interface VsActual extends BudgetSummary {
  periods: string[];
  rows: VsActualRow[];
  upTo: string;
  expenseBudgetToDate: Num;
  expenseActualToDate: Num;
}

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function monthStartIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-01`;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** "2026-03" → "Mar 26" sesuai bahasa. */
export function periodLabel(p: string, locale: string): string {
  const [y, m] = p.split('-').map(Number);
  return new Date(y!, (m ?? 1) - 1, 1).toLocaleDateString(locale, { month: 'short', year: '2-digit' });
}

export function useCostCenters(activeOnly = false) {
  return useQuery({
    queryKey: ['cost-accounting', 'cost-centers', activeOnly],
    queryFn: async () => (await api.get<CostCenter[]>(`${CA_BASE}/cost-centers`, { params: { activeOnly: activeOnly || undefined } })).data,
    staleTime: 60_000,
  });
}

/** Akun pendapatan/beban (bukan induk) yang aktif. */
export function usePlAccounts() {
  return useQuery({
    queryKey: ['coa', 'flat', 'pl'],
    queryFn: async () => {
      const res = await api.get<Array<PlAccount & { isGroup: boolean }>>('/coa/flat');
      return res.data.filter((a) => !a.isGroup && (a.rootType === 'REVENUE' || a.rootType === 'EXPENSE'));
    },
    staleTime: 60_000,
  });
}
