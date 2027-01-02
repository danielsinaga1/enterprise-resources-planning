/** Peningkatan mutu (NCR & MRB, FMEA, FAI): tipe respons API /quality-improvement/** dan helper bersama. */
import type { StatusTone } from '@/lib/status';

export { errorMessage, useDebounced } from '../lotbin/common';

export type Num = string | number | null | undefined;
export const QI_BASE = '/quality-improvement';

export const DISPOSITIONS = ['UseAsIs', 'Rework', 'ReturnToSupplier', 'Scrap'] as const;
export type Disposition = (typeof DISPOSITIONS)[number];
export const SEVERITIES = ['Minor', 'Major', 'Critical'] as const;
export const NCR_STATUSES = ['Open', 'Review', 'Dispositioned', 'Closed', 'Cancelled'] as const;
export type NcrStatus = (typeof NCR_STATUSES)[number];
export const FAI_REASONS = ['NewPart', 'NewSupplier', 'DesignChange', 'ProcessChange', 'Requalification'] as const;

export const NCR_TONE: Record<NcrStatus, StatusTone> = { Open: 'warning', Review: 'info', Dispositioned: 'info', Closed: 'success', Cancelled: 'neutral' };
export const SEVERITY_TONE: Record<string, StatusTone> = { Minor: 'neutral', Major: 'warning', Critical: 'danger' };
export const DOC_TONE: Record<string, StatusTone> = { Draft: 'neutral', Active: 'success', Archived: 'neutral', Approved: 'success', Rejected: 'danger' };

export interface Ncr {
  id: string;
  ncrNumber: string;
  date: string;
  source: 'Inspection' | 'Customer' | 'Internal';
  inspectionId: string | null;
  inspectionNumber: string | null;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseName: string | null;
  partyId: string | null;
  partyName: string | null;
  quantity: Num;
  defect: string;
  description: string | null;
  severity: (typeof SEVERITIES)[number];
  status: NcrStatus;
  disposition: Disposition | null;
  dispositionNote: string | null;
  decidedByName: string | null;
  decidedAt: string | null;
  rootCause: string | null;
  correctiveAction: string | null;
  preventiveAction: string | null;
  actionOwner: string | null;
  actionDue: string | null;
  closedByName: string | null;
  closedAt: string | null;
  cancelReason: string | null;
  createdByName: string | null;
  reviewCount: number;
  isOverdue: boolean;
}

export interface NcrDetail extends Ncr {
  reviews: Array<{ id: string; reviewerId: string; reviewerName: string | null; recommendation: Disposition; comment: string | null; createdAt: string }>;
  tally: Record<Disposition, number>;
}

export interface NcrCandidate {
  id: string;
  inspectionNumber: string;
  stage: string;
  result: string;
  inspectedAt: string;
  itemName: string;
  unit: string;
  warehouseName: string | null;
  rejectedQty: Num;
  notes: string | null;
}

export interface FmeaRow {
  id?: string;
  lineNo?: number;
  step: string;
  failureMode: string;
  effect: string | null;
  cause: string | null;
  controls: string | null;
  severity: number;
  occurrence: number;
  detection: number;
  rpn?: number;
  action: string | null;
  actionOwner: string | null;
  actionDue: string | null;
  actionTaken: string | null;
  newSeverity: number | null;
  newOccurrence: number | null;
  newDetection: number | null;
  newRpn?: number | null;
  isHigh?: boolean;
  needsAction?: boolean;
}

export interface Fmea {
  id: string;
  fmeaNumber: string;
  title: string;
  fmeaType: 'Process' | 'Design';
  itemId: string | null;
  itemName: string | null;
  processName: string | null;
  team: string | null;
  status: 'Draft' | 'Active' | 'Archived';
  actionThreshold: number;
  updatedAt: string;
  rowCount: number;
  maxRpn: number | null;
  highCount: number;
  openActions: number;
  rows?: FmeaRow[];
}

export interface FaiChar {
  id?: string;
  characteristic: string;
  specification: string | null;
  minValue: Num;
  maxValue: Num;
  unit: string | null;
  measuredValue: Num;
  measuredText: string | null;
  result: 'Pass' | 'Fail' | null;
  notes: string | null;
}

export interface Fai {
  id: string;
  faiNumber: string;
  date: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  partyId: string | null;
  partyName: string | null;
  reason: (typeof FAI_REASONS)[number];
  reference: string | null;
  status: 'Draft' | 'Approved' | 'Rejected';
  decidedByName: string | null;
  decidedAt: string | null;
  decisionNote: string | null;
  notes: string | null;
  charCount: number;
  passCount: number;
  failCount: number;
  characteristics?: FaiChar[];
}

/** Penilaian karakteristik seperti di server: ukur dengan batas → otomatis; selain itu hasil manual. */
export function evaluate(c: FaiChar): 'Pass' | 'Fail' | null {
  const v = c.measuredValue === '' || c.measuredValue == null ? null : Number(c.measuredValue);
  const min = c.minValue === '' || c.minValue == null ? null : Number(c.minValue);
  const max = c.maxValue === '' || c.maxValue == null ? null : Number(c.maxValue);
  if (v != null && !Number.isNaN(v) && (min != null || max != null)) {
    return (min == null || v >= min) && (max == null || v <= max) ? 'Pass' : 'Fail';
  }
  return c.result ?? null;
}

export function rpnTone(rpn: number, severity: number, threshold: number): string {
  if (rpn >= threshold || severity >= 9) return 'bg-danger-subtle text-danger-text font-medium';
  if (rpn >= threshold / 2) return 'bg-warning-subtle text-warning-text';
  return 'text-muted-foreground';
}
