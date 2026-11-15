/**
 * Permintaan Pembelian (SPP), RFQ, dan matriks otorisasi: tipe respons API dan helper bersama.
 */
import { formatNumber, formatRupiah, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;

export const PR_BASE = '/purchase-requisitions';
export const APPROVAL_BASE = '/pr-approvals';
export const MATRIX_BASE = '/approval-matrix';
export const RFQ_BASE = '/rfqs';
export const PR_STATUSES = ['Draft', 'PendingApproval', 'Approved', 'Rejected', 'Cancelled', 'Closed'] as const;

export const STATUS_TONE: Record<string, StatusTone> = {
  Draft: 'neutral',
  PendingApproval: 'warning',
  Approved: 'success',
  Rejected: 'danger',
  Cancelled: 'danger',
  Closed: 'neutral',
  Open: 'info',
  Awarded: 'success',
  Invited: 'neutral',
  Quoted: 'info',
  Declined: 'danger',
  Pending: 'warning',
  Waiting: 'neutral',
  Revision: 'warning',
  Skipped: 'neutral',
};

export interface RequisitionRow {
  id: string;
  prNumber: string;
  date: string;
  requesterId: string;
  requesterName: string;
  department: string | null;
  neededBy: string | null;
  warehouseId: string | null;
  warehouseName: string | null;
  purpose: string | null;
  notes: string | null;
  status: string;
  totalEstimated: Num;
  approvalRound: number;
  currentLevel: number | null;
  pendingPosition: string | null;
  requestedQty: Num;
  orderedQty: Num;
  fulfillment: 'None' | 'Partial' | 'Full';
  lineCount: number;
  closeReason: string | null;
  stepLevel?: number;
  stepPosition?: string;
}

export interface RequisitionItem {
  id: string;
  lineNo: number;
  inventoryItemId: string | null;
  itemCode: string | null;
  itemName: string;
  quantity: Num;
  unit: string;
  estimatedRate: Num;
  estimatedAmount: Num;
  suggestedPartyId: string | null;
  suggestedPartyName: string | null;
  notes: string | null;
  orderedQty: Num;
  remainingQty: Num;
}

export interface ApprovalStep {
  id: string;
  round: number;
  levelNo: number;
  positionName: string;
  minAmount: Num;
  status: string;
  decidedById: string | null;
  decidedByName: string | null;
  onBehalfOfName: string | null;
  decidedAt: string | null;
  note: string | null;
}

export interface RequisitionDetail extends RequisitionRow {
  items: RequisitionItem[];
  steps: ApprovalStep[];
  purchaseOrders: Array<{ id: string; poNumber: string; status: string; date: string; partyName: string | null; grandTotal: Num; quantity: Num; rfqNumber: string | null }>;
  rfqs: Array<{ id: string; rfqNumber: string; date: string; status: string; supplierCount: number }>;
  canDecide: boolean;
}

export interface Position {
  id: string;
  code: string;
  name: string;
  isActive: boolean;
  levelCount: number;
  members: Array<{ userId: string; fullName: string; email: string; isActive: boolean }>;
}

export interface Level {
  id: string;
  levelNo: number;
  positionId: string;
  positionCode: string;
  positionName: string;
  minAmount: Num;
  isActive: boolean;
  memberCount: number;
}

export interface Delegation {
  id: string;
  fromUserId: string;
  fromUserName: string;
  toUserId: string;
  toUserName: string;
  startDate: string;
  endDate: string;
  reason: string | null;
  isActive: boolean;
}

export interface ErpUser {
  id: string;
  fullName: string;
  email: string;
}

export interface RfqRow {
  id: string;
  rfqNumber: string;
  date: string;
  dueDate: string | null;
  requisitionId: string | null;
  prNumber: string | null;
  status: string;
  notes: string | null;
  supplierCount: number;
  quotedCount: number;
  itemCount: number;
}

export interface RfqQuote {
  rfqSupplierId: string;
  unitPrice: Num;
  taxPct: Num;
  amount: Num;
  notes: string | null;
}

export interface RfqDetail extends RfqRow {
  suppliers: Array<{ id: string; partyId: string; partyName: string; status: string; quoteRef: string | null; quoteDate: string | null;
    validUntil: string | null; leadDays: number | null; paymentTermDays: number | null; notes: string | null; quotedTotal: Num }>;
  items: Array<{ id: string; lineNo: number; requisitionItemId: string | null; itemName: string; quantity: Num; unit: string;
    awardedSupplierId: string | null; purchaseOrderId: string | null; poNumber: string | null; poStatus: string | null;
    quotes: RfqQuote[]; lowestSupplierId: string | null }>;
  createdPurchaseOrders?: Array<{ purchaseOrderId: string; poNumber: string; partyName: string; status: string }>;
}

export const num = (v: Num) => toNumber(v) ?? 0;
export const qty = (v: Num) => formatNumber(num(v), { maxDecimals: 3 });
export const money = (v: Num) => formatRupiah(num(v));

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function plusDaysIso(days: number): string {
  const d = new Date();
  d.setDate(d.getDate() + days);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}
