/** Rebate & komisi penjualan: tipe respons API /sales-incentives/** dan helper bersama. */
import { formatRupiah, toNumber } from '@/lib/format';
import type { ScopeRow, ValidityStatus } from '../pricing/common';

export { errorMessage, num } from '../pricing/common';

export type Num = string | number | null | undefined;

export const SI_BASE = '/sales-incentives';
export const INCENTIVE_POST_CAP = 'sales.incentive_post';

export type RebateBasis = 'Value' | 'Quantity';
export type RebateMethod = 'Retro' | 'Progressive';
export type PostStatus = 'Posted' | 'Cancelled';

export interface RebateTier {
  threshold: Num;
  ratePct: Num;
}

export interface RebateAgreement extends ScopeRow {
  id: string;
  code: string;
  name: string;
  basis: RebateBasis;
  method: RebateMethod;
  validFrom: string;
  validTo: string;
  accountId: string | null;
  accountNumber: string | null;
  accountName: string | null;
  isActive: boolean;
  notes: string | null;
  status: ValidityStatus;
  tierCount: number;
  maxRate: Num;
  settledTotal: Num;
  lastSettledTo: string | null;
  memberCount: number | null;
  updatedAt: string;
}

export interface SettlementLine {
  partyId: string;
  partyName: string;
  basisValue: Num;
  basisQty: Num;
  ratePct: Num;
  earned: Num;
  previouslySettled: Num;
  amount: Num;
  depositPaymentId: string | null;
  depositNumber: string | null;
  depositStatus: string | null;
  refunded: Num;
  applied: Num;
}

export interface RebateSettlement {
  id: string;
  settlementNumber: string;
  agreementId: string;
  agreementCode: string;
  agreementName: string;
  date: string;
  periodFrom: string;
  periodTo: string;
  totalAmount: Num;
  status: PostStatus;
  notes: string | null;
  cancelReason: string | null;
  journalNumber: string | null;
  journalEntryId: string | null;
  createdByName: string | null;
  createdAt: string;
  cancelledByName: string | null;
  cancelledAt: string | null;
  partyCount: number;
  lines?: SettlementLine[];
}

export interface RebateDetail extends RebateAgreement {
  tiers: RebateTier[];
  settlements: RebateSettlement[];
}

export interface StatementLine {
  partyId: string;
  partyName: string;
  basisValue: Num;
  basisQty: Num;
  reachedThreshold: Num;
  ratePct: Num;
  nextThreshold: Num;
  nextRate: Num;
  toNextTier: Num;
  earned: Num;
  previouslySettled: Num;
  due: Num;
  overSettled: Num;
}

export interface RebateStatement {
  asOf: string;
  periodFrom: string;
  periodTo: string;
  started: boolean;
  tiers: RebateTier[];
  lines: StatementLine[];
  totals: { basisValue: Num; earned: Num; previouslySettled: Num; due: Num; overSettled: Num };
  agreement: RebateAgreement;
}

export interface CommissionRule extends ScopeRow {
  id: string;
  salespersonId: string | null;
  salespersonCode: string | null;
  salespersonName: string | null;
  ratePct: Num;
  validFrom: string | null;
  validTo: string | null;
  isActive: boolean;
  notes: string | null;
  status: ValidityStatus;
  updatedAt: string;
}

export interface CommissionLine {
  lineId?: string;
  invoiceId: string;
  invoiceNumber: string;
  invoiceDate: string;
  partyName: string;
  itemName: string | null;
  salespersonId: string;
  salespersonCode: string | null;
  salespersonName: string | null;
  kind: 'New' | 'Adjustment';
  ratePct: Num;
  baseAmount: Num;
  commission: Num;
  previous: Num;
  amount: Num;
}

export interface CommissionPerson {
  salespersonId: string;
  salespersonCode: string | null;
  salespersonName: string | null;
  partyName?: string | null;
  invoiceCount?: number;
  base?: Num;
  newAmount?: Num;
  adjustment?: Num;
  amount: Num;
  lineCount?: number;
}

export interface CommissionPreview {
  date: string;
  basis: 'Invoiced' | 'Paid';
  salespersonId: string | null;
  lines: CommissionLine[];
  salespeople: CommissionPerson[];
  totals: { lineCount: number; invoiceCount: number; amount: Num; skippedNoRule: number };
}

export interface CommissionRun {
  id: string;
  runNumber: string;
  date: string;
  basis: 'Invoiced' | 'Paid';
  salespersonId: string | null;
  salespersonCode: string | null;
  salespersonName: string | null;
  totalAmount: Num;
  status: PostStatus;
  notes: string | null;
  cancelReason: string | null;
  journalEntryId: string | null;
  journalNumber: string | null;
  createdByName: string | null;
  createdAt: string;
  cancelledByName: string | null;
  cancelledAt: string | null;
  lineCount: number;
  invoiceCount: number;
  salespersonCount: number;
  salespeople?: CommissionPerson[];
  lines?: CommissionLine[];
}

export interface InvoiceSalesperson {
  invoiceId: string;
  salespersonId: string | null;
  salespersonCode: string | null;
  salespersonName: string | null;
  source: 'Invoice' | 'SalesOrder' | 'Customer' | null;
  explicitSalespersonId: string | null;
  commissionRuns: Array<{ id: string; runNumber: string; date: string; amount: Num }>;
  commission: Num;
  locked: boolean;
}

export const POST_TONE: Record<PostStatus, 'success' | 'neutral'> = { Posted: 'success', Cancelled: 'neutral' };

export function rupiah(v: Num): string {
  return formatRupiah(toNumber(v) ?? 0);
}

/** Persen dengan maksimal empat desimal (tarif efektif progresif). */
export function percent(v: Num): string {
  return `${(toNumber(v) ?? 0).toLocaleString('id-ID', { maximumFractionDigits: 4 })}%`;
}

export function quantity(v: Num): string {
  return (toNumber(v) ?? 0).toLocaleString('id-ID', { maximumFractionDigits: 3 });
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}
