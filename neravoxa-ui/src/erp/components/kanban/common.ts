/** Kanban: tipe respons API /kanban/** dan helper bersama. */
import type { StatusTone } from '@/lib/status';

export { errorMessage } from '../lotbin/common';

export type Num = string | number | null | undefined;
export type Supply = 'Production' | 'Purchase' | 'Transfer';
export type CardStatus = 'Full' | 'Empty' | 'InProcess';
export type Alert = 'Ok' | 'Replenish' | 'Critical';

export const KB_BASE = '/kanban';
export const SUPPLIES: Supply[] = ['Production', 'Purchase', 'Transfer'];

export const CARD_CLASS: Record<CardStatus, string> = {
  Full: 'border-border bg-success-subtle text-success-text',
  Empty: 'border-border bg-danger-subtle text-danger-text',
  InProcess: 'border-border bg-warning-subtle text-warning-text',
};
export const ALERT_TONE: Record<Alert, StatusTone> = { Ok: 'success', Replenish: 'warning', Critical: 'danger' };
export const REP_TONE: Record<string, StatusTone> = { Open: 'warning', Received: 'success', Cancelled: 'neutral' };

export interface Card {
  id: string;
  code: string;
  cardNo: number;
  status: CardStatus;
  emptiedAt: string | null;
  filledAt: string | null;
  replenishmentId: string | null;
  replenishmentNumber: string | null;
  documentNumber: string | null;
}

export interface Circuit {
  id: string;
  code: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string;
  supplyType: Supply;
  sourceWarehouseId: string | null;
  sourceWarehouseName: string | null;
  supplierId: string | null;
  supplierName: string | null;
  bomId: string | null;
  bomNumber: string | null;
  bomVersion: string | null;
  containerQty: Num;
  leadTimeDays: number;
  isActive: boolean;
  notes: string | null;
  stock: Num;
  openReplenishments: number;
  avgCycleDays: Num;
  cards: Card[];
  cardCount: number;
  full: number;
  empty: number;
  inProcess: number;
  coverage: Num;
  alert: Alert;
}

export interface Replenishment {
  id: string;
  number: string;
  circuitId: string;
  circuitCode: string;
  itemName: string;
  unit: string;
  warehouseName: string;
  date: string;
  supplyType: Supply;
  cardCount: number;
  quantity: Num;
  documentType: 'ProductionOrder' | 'PurchaseRequisition' | 'StockTransfer';
  documentId: string;
  documentNumber: string;
  documentStatus: string | null;
  status: 'Open' | 'Received' | 'Cancelled';
  receivedAt: string | null;
  createdByName: string | null;
}

export interface CircuitDetail extends Circuit {
  replenishments: Replenishment[];
  events: Array<{ id: string; event: 'Emptied' | 'Ordered' | 'Filled' | 'Reset'; cardNo: number; at: string; cycleMinutes: number | null;
    replenishmentNumber: string | null; byName: string | null }>;
  suggestion: Suggestion;
}

export interface Suggestion {
  basisDays: number;
  usage: Num;
  dailyUsage: Num;
  suggestedCards: number | null;
}

/** Tautan ke dokumen pengisian. */
export function documentHref(r: Pick<Replenishment, 'documentType' | 'documentId'>): string {
  if (r.documentType === 'ProductionOrder') return `/production-orders?spk=${r.documentId}`;
  if (r.documentType === 'PurchaseRequisition') return `/purchase-requisitions?pr=${r.documentId}`;
  return `/stock-transfers?transfer=${r.documentId}`;
}

/** Sumber pengisian singkat, mis. "Transfer dari Gudang Komponen". */
export function supplyText(c: Circuit, t: (k: string, o?: Record<string, unknown>) => string): string {
  if (c.supplyType === 'Transfer') return t('supplyFrom.Transfer', { source: c.sourceWarehouseName ?? '—' });
  if (c.supplyType === 'Purchase') return c.supplierName ? t('supplyFrom.PurchaseFrom', { supplier: c.supplierName }) : t('supplyFrom.Purchase');
  return c.bomNumber ? t('supplyFrom.ProductionBom', { bom: `${c.bomNumber} v${c.bomVersion}` }) : t('supplyFrom.Production');
}
