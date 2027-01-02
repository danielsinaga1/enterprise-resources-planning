/** Kontrak & subkontrak pembelian: tipe respons API /purchase-contracts/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import type { StatusTone } from '@/lib/status';

export const KTR_BASE = '/purchase-contracts';
export const KTR_KEY = 'purchase-contracts';
export const CONTRACT_MANAGE_CAP = 'purchase.contract_manage';

export type ContractKind = 'Supply' | 'Work';
export type ContractStatus = 'Draft' | 'Active' | 'Closed' | 'Terminated';
export type CertificateStatus = 'Draft' | 'Certified' | 'Cancelled';
export const CONTRACT_FILTERS = ['Open', 'Draft', 'Active', 'Expiring', 'Expired', 'Closed', 'Terminated'] as const;

export const STATUS_TONE: Record<ContractStatus, StatusTone> = {
  Draft: 'neutral',
  Active: 'success',
  Closed: 'neutral',
  Terminated: 'danger',
};

export const CERT_TONE: Record<CertificateStatus, StatusTone> = {
  Draft: 'neutral',
  Certified: 'success',
  Cancelled: 'neutral',
};

export type Num = string | number | null;

export interface ContractRow {
  id: string;
  contractNumber: string;
  kind: ContractKind;
  partyId: string;
  partyName: string;
  title: string;
  referenceNo: string | null;
  startDate: string;
  endDate: string;
  status: ContractStatus;
  expired: boolean;
  daysLeft: number;
  expiringSoon: boolean;
  contractValue: Num;
  usedValue: Num;
  usagePct: Num;
  retentionBalance: Num;
  projectId: string | null;
  projectNumber: string | null;
}

export interface ContractSummary {
  draft: number;
  active: number;
  expiring: number;
  expired: number;
  activeValue: Num;
  retentionBalance: Num;
}

export interface ContractListResponse {
  data: ContractRow[];
  total: number;
  page: number;
  limit: number;
  summary: ContractSummary;
}

export interface ContractLine {
  id: string;
  lineNo: number;
  inventoryItemId: string | null;
  serviceItemId: string | null;
  itemCode: string | null;
  description: string;
  unit: string;
  quantity: Num;
  rate: Num;
  amount: Num;
  accountId: string | null;
  accountNumber: string | null;
  accountName: string | null;
  notes: string | null;
  // Pasokan
  orderedQty?: Num;
  orderedValue?: Num;
  remainingQty?: Num;
  // Subkontrak
  certifiedQty?: Num;
  certifiedAmount?: Num;
  progressPct?: Num;
}

export interface ContractPo {
  id: string;
  poNumber: string;
  date: string;
  status: string;
  approvalStatus: string | null;
  closedAt: string | null;
  amount: Num;
}

export interface AmendmentChange {
  type: 'Added' | 'Changed' | 'Removed' | 'EndDate' | 'ValueCap';
  before?: unknown;
  after?: unknown;
}

export interface Amendment {
  id: string;
  seq: number;
  reason: string;
  valueBefore: Num;
  valueAfter: Num;
  changes: AmendmentChange[];
  createdByName: string | null;
  createdAt: string;
}

export interface CertificateSummary {
  id: string;
  certNumber: string;
  seq: number;
  certDate: string;
  status: CertificateStatus;
  grossToDate: Num;
  grossAmount: Num;
  retentionAmount: Num;
  invoiceId: string | null;
  invoiceNumber: string | null;
  invoiceStatus: string | null;
  invoiceTotal: Num;
  invoiceOutstanding: Num;
}

export interface CertificateLine {
  contractLineId: string;
  lineNo: number;
  description: string;
  unit: string;
  quantity: Num;
  rate: Num;
  qtyToDate: Num;
  progressPct: Num;
  amountToDate: Num;
  previousAmount: Num;
  amount: Num;
}

export interface CertificateDetail extends CertificateSummary {
  previousGross: Num;
  notes: string | null;
  certifiedAt: string | null;
  certifiedByName: string | null;
  cancelledAt: string | null;
  cancelledByName: string | null;
  cancelReason: string | null;
  createdByName: string | null;
  lines: CertificateLine[];
}

export interface RetentionRelease {
  id: string;
  releaseDate: string;
  amount: Num;
  notes: string | null;
  status: 'Released' | 'Cancelled';
  invoiceId: string | null;
  invoiceNumber: string | null;
  invoiceStatus: string | null;
  createdByName: string | null;
}

export interface ContractDetail extends ContractRow {
  valueCap: Num;
  paymentTermDays: number | null;
  retentionPct: Num;
  taxPct: Num;
  pphPct: Num;
  notes: string | null;
  expenseAccountId: string | null;
  expenseAccountNumber: string | null;
  expenseAccountName: string | null;
  retentionAccountId: string | null;
  retentionAccountNumber: string | null;
  retentionAccountName: string | null;
  projectName: string | null;
  projectActivityId: string | null;
  projectActivityCode: string | null;
  projectActivityName: string | null;
  activatedAt: string | null;
  activatedByName: string | null;
  closedAt: string | null;
  closedByName: string | null;
  terminatedAt: string | null;
  terminatedByName: string | null;
  terminationReason: string | null;
  createdByName: string | null;
  createdAt: string;
  lines: ContractLine[];
  totals: {
    contractValue: Num;
    orderedValue: Num;
    capRemaining: Num;
    certifiedGross: Num;
    retentionHeld: Num;
    retentionReleased: Num;
    retentionBalance: Num;
  };
  purchaseOrders: ContractPo[];
  amendments: Amendment[];
  certificates: CertificateSummary[];
  retentionReleases: RetentionRelease[];
}

export interface ContractSettings {
  retentionAccountId: string | null;
  retentionAccountNumber: string | null;
  retentionAccountName: string | null;
  canManage: boolean;
}

export interface AccountOption {
  id: string;
  accountNumber: string;
  name: string;
  rootType: string;
  isGroup: boolean;
  isActive?: boolean;
}

export const n = (v: Num | undefined): number => (v == null || v === '' ? 0 : Number(v));

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export const contractKey = (id: string) => [KTR_KEY, 'detail', id] as const;

export function useContract(id: string | null) {
  return useQuery({
    queryKey: contractKey(id ?? ''),
    queryFn: async () => (await api.get<ContractDetail>(`${KTR_BASE}/${id}`)).data,
    enabled: !!id,
  });
}

export function useContractSettings() {
  return useQuery({
    queryKey: [KTR_KEY, 'settings'],
    queryFn: async () => (await api.get<ContractSettings>(`${KTR_BASE}/settings`)).data,
    staleTime: 30_000,
  });
}

/** Akun detail aktif dari bagan akun (filter jenis di pemanggil). */
export function useLeafAccounts(enabled = true) {
  return useQuery({
    queryKey: ['coa', 'flat', 'posting'],
    queryFn: async () => {
      const res = await api.get('/coa/flat');
      const all = (res.data?.data ?? res.data) as AccountOption[];
      return all.filter((a) => !a.isGroup && a.isActive !== false);
    },
    staleTime: 60_000,
    enabled,
  });
}

export const accountOptions = (accounts: AccountOption[] | undefined, rootTypes: string[]) =>
  (accounts ?? []).filter((a) => rootTypes.includes(a.rootType)).map((a) => ({ value: a.id, label: `${a.accountNumber} · ${a.name}` }));

/** Tanggal hari ini (zona perangkat) sebagai YYYY-MM-DD. */
export function todayIso(): string {
  const d = new Date();
  const pad = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}
