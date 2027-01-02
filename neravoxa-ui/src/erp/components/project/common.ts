/** Akuntansi proyek: tipe respons API /projects/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import type { StatusTone } from '@/lib/status';

export const PRJ_BASE = '/projects';
export const PRJ_KEY = 'projects';
export const PROJECT_MANAGE_CAP = 'project.manage';

export type ProjectStatus = 'Planned' | 'Active' | 'Completed' | 'Closed' | 'Cancelled';
export const CATEGORIES = ['Material', 'Labor', 'Subcontract', 'Equipment', 'Overhead', 'Other'] as const;
export type Category = (typeof CATEGORIES)[number];
export type MilestoneStatus = 'Planned' | 'Invoiced' | 'InvoiceCancelled';
export const PROJECT_FILTERS = ['Open', 'Planned', 'Active', 'Late', 'Completed', 'Closed', 'Cancelled'] as const;

export const STATUS_TONE: Record<ProjectStatus, StatusTone> = {
  Planned: 'neutral',
  Active: 'success',
  Completed: 'info',
  Closed: 'neutral',
  Cancelled: 'neutral',
};

export const MILESTONE_TONE: Record<MilestoneStatus, StatusTone> = {
  Planned: 'neutral',
  Invoiced: 'success',
  InvoiceCancelled: 'warning',
};

export type Num = string | number | null;

export interface ProjectMetrics {
  contractValue: Num;
  budgetCost: Num;
  actualCost: Num;
  committedCost: Num;
  remainingBudget: Num;
  eac: Num;
  costPct: Num;
  progressPct: Num;
  earnedValue: Num;
  cpi: Num;
  billed: Num;
  pocPct: Num;
  earnedRevenue: Num;
  overUnderBilling: Num;
  marginToDate: Num;
  forecastMargin: Num;
  forecastMarginPct: Num;
  overBudget: boolean;
  forecastOverrun: boolean;
}

export interface ProjectRow extends ProjectMetrics {
  id: string;
  projectNumber: string;
  name: string;
  customerId: string | null;
  customerName: string | null;
  managerUserId: string | null;
  managerName: string | null;
  startDate: string;
  endDate: string;
  status: ProjectStatus;
  late: boolean;
  daysLeft: number;
}

export interface ProjectSummary {
  planned: number;
  active: number;
  completed: number;
  late: number;
  overBudget: number;
  contractValue: Num;
  underBilled: Num;
}

export interface ProjectListResponse {
  data: ProjectRow[];
  total: number;
  page: number;
  limit: number;
  summary: ProjectSummary;
}

export type ByCategory = Record<Category, Num>;

export interface ProjectActivity {
  id: string;
  code: string;
  name: string;
  plannedStart: string | null;
  plannedEnd: string | null;
  progressPct: Num;
  progressUpdatedAt: string | null;
  progressUpdatedByName: string | null;
  notes: string | null;
  late: boolean;
  budget: ByCategory;
  budgetTotal: Num;
  actual: ByCategory;
  actualTotal: Num;
  committed: Num;
  remaining: Num;
  costPct: Num;
  overBudget: boolean;
}

export interface ProjectContract {
  id: string;
  contractNumber: string;
  kind: 'Supply' | 'Work';
  title: string;
  status: string;
  partyName: string;
  activityId: string | null;
  activityCode: string | null;
  contractValue: Num;
  certifiedGross: Num;
  committed: Num;
}

export interface Milestone {
  id: string;
  seq: number;
  name: string;
  plannedDate: string;
  amount: Num;
  notes: string | null;
  activityId: string | null;
  activityCode: string | null;
  activityName: string | null;
  status: MilestoneStatus;
  overdue: boolean;
  salesInvoiceId: string | null;
  invoiceNumber: string | null;
  invoiceStatus: string | null;
  invoiceTotal: Num;
  invoiceOutstanding: Num;
  invoicedAt: string | null;
  invoicedByName: string | null;
}

export interface ProjectDetail extends ProjectRow {
  revenueAccountId: string | null;
  revenueAccountNumber: string | null;
  revenueAccountName: string | null;
  taxPct: Num;
  pphPct: Num;
  paymentTermDays: number | null;
  description: string | null;
  activatedAt: string | null;
  activatedByName: string | null;
  completedAt: string | null;
  completedByName: string | null;
  closedAt: string | null;
  closedByName: string | null;
  cancelledAt: string | null;
  cancelledByName: string | null;
  cancelReason: string | null;
  createdByName: string | null;
  createdAt: string;
  activities: ProjectActivity[];
  unassignedActual: ByCategory;
  unassignedActualTotal: Num;
  unassignedCommitted: Num;
  categories: Array<{ category: Category; budget: Num; actual: Num }>;
  monthly: Array<{ period: string; cost: Num; revenue: Num }>;
  taggedLines: number;
  contracts: ProjectContract[];
  milestones: Milestone[];
  canManage: boolean;
  canInvoice: boolean;
}

export interface LedgerLine {
  id: string;
  entryNumber: string;
  date: string;
  narration: string | null;
  description: string | null;
  accountId: string;
  accountNumber: string;
  accountName: string;
  rootType: 'REVENUE' | 'EXPENSE' | 'ASSET';
  debit: Num;
  credit: Num;
  amount: Num;
  projectId: string | null;
  projectNumber: string | null;
  projectName: string | null;
  projectStatus: ProjectStatus | null;
  activityId: string | null;
  activityCode: string | null;
  activityName: string | null;
  category: Category | null;
  source: 'Manual' | 'Bulk' | 'Document' | null;
}

export interface LedgerResponse {
  data: LedgerLine[];
  total: number;
  page: number;
  limit: number;
  totalCost: Num;
  totalRevenue: Num;
}

export interface ProjectOption {
  id: string;
  projectNumber: string;
  name: string;
  status: ProjectStatus;
  customerName: string | null;
  activities: Array<{ id: string; code: string; name: string }>;
}

export interface CategoryRule {
  accountId: string;
  accountNumber: string;
  accountName: string;
  category: Category;
}

export const n = (v: Num | undefined): number => (v == null || v === '' ? 0 : Number(v));

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export const projectKey = (id: string) => [PRJ_KEY, 'detail', id] as const;

export function useProject(id: string | undefined) {
  return useQuery({
    queryKey: projectKey(id ?? ''),
    queryFn: async () => (await api.get<ProjectDetail>(`${PRJ_BASE}/${id}`)).data,
    enabled: !!id,
  });
}

/** Proyek yang bisa dipilih (Rencana/Aktif/Selesai) beserta aktivitasnya; kosong bila tidak punya akses. */
export function useProjectOptions(enabled = true) {
  return useQuery({
    queryKey: [PRJ_KEY, 'options'],
    queryFn: async () => {
      try {
        return (await api.get<ProjectOption[]>(`${PRJ_BASE}/options`)).data;
      } catch {
        return [] as ProjectOption[];
      }
    },
    staleTime: 30_000,
    enabled,
  });
}

export function todayIso(): string {
  const d = new Date();
  const pad = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

export function addDays(iso: string, days: number): string {
  const d = new Date(`${iso}T00:00:00`);
  d.setDate(d.getDate() + days);
  const pad = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}
