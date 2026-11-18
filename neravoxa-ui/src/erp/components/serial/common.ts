/** Nomor seri: tipe respons API /serial-numbers/** dan helper bersama. */
import type { StatusTone } from '@/lib/status';

export { errorMessage, useDebounced } from '../lotbin/common';

export type Num = string | number | null | undefined;
export type Direction = 'In' | 'Out';
export type SerialStatus = 'InStock' | 'Delivered' | 'InTransit' | 'Out' | 'Registered';

export const SN_BASE = '/serial-numbers';
export const SERIAL_STATUSES: SerialStatus[] = ['InStock', 'Delivered', 'InTransit', 'Out', 'Registered'];
export const STATUS_TONE: Record<SerialStatus, StatusTone> = {
  InStock: 'success', Delivered: 'info', InTransit: 'warning', Out: 'neutral', Registered: 'neutral',
};

export interface PendingMovement {
  id: string;
  movementNumber: string;
  date: string;
  movementType: string;
  direction: Direction;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string | null;
  warehouseName: string | null;
  quantity: Num;
  needed: number;
  assigned: number;
  remaining: number;
  referenceType: string | null;
  referenceId: string | null;
  referenceNumber: string | null;
  partyName: string | null;
}

export interface SerialRef {
  serialId: string;
  serialNo: string;
}

export interface MovementDetail extends PendingMovement {
  isCancelled: boolean;
  trackSerial: boolean;
  trackedSince: string | null;
  serialPrefix: string | null;
  beforeStart: boolean;
  serials: Array<SerialRef & { eventId: string }>;
  available: Array<SerialRef & { receivedAt: string | null }>;
  suggestions: SerialRef[];
  sequence: { prefix: string; next: number; width: number } | null;
}

export interface SerialRow {
  id: string;
  serialNo: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  notes: string | null;
  warehouseId: string | null;
  warehouseName: string | null;
  status: SerialStatus;
  partyName: string | null;
  outMovementNumber: string | null;
  outMovementType: string | null;
  outReferenceType: string | null;
  outReferenceNumber: string | null;
  outDate: string | null;
  receivedAt: string | null;
  lastActivity: string | null;
  deliveredOn: string | null;
  warrantyMonths: number | null;
  warrantyUntil: string | null;
  warrantyActive: boolean | null;
}

export interface SerialEvent {
  id: string;
  sourceType: 'Movement' | 'Opening';
  direction: Direction;
  date: string;
  warehouseId: string;
  warehouseName: string | null;
  movementId: string | null;
  movementNumber: string | null;
  movementType: string | null;
  referenceType: string | null;
  referenceNumber: string | null;
  partyName: string | null;
  createdByName: string | null;
}

export interface SerialDetail extends SerialRow {
  events: SerialEvent[];
}

export interface TrackedItem {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  trackSerial: boolean;
  trackedSince: string | null;
  warrantyMonths: number | null;
  serialPrefix: string | null;
  stock: Num;
  inStock: number;
  serialCount: number;
  pendingIn: number;
  pendingOut: number;
}

export interface OpeningInfo {
  stockAtStart: Num;
  opened: number;
  available: number;
  trackedSince: string;
  itemName: string;
  unit: string;
  rows: Array<SerialRef & { eventId: string; inStock: boolean }>;
}

/** Teks tempel/pindai → daftar nomor seri (pemisah: baris baru, koma, titik koma, tab). */
export function parseSerials(text: string): string[] {
  return text.split(/[\n,;\t]+/).map((s) => s.trim()).filter(Boolean);
}

/** Nomor yang muncul lebih dari sekali (abaikan huruf besar/kecil). */
export function duplicateSerials(list: string[]): string[] {
  const seen = new Set<string>();
  const dup = new Set<string>();
  for (const s of list) {
    const k = s.toUpperCase();
    if (seen.has(k)) dup.add(s);
    seen.add(k);
  }
  return [...dup];
}

/** Urutan nomor dari awalan barang, mis. PMP-0003, PMP-0004, … */
export function sequenceSerials(seq: { prefix: string; next: number; width: number }, count: number): string[] {
  return Array.from({ length: Math.max(0, count) }, (_, i) => `${seq.prefix}${String(seq.next + i).padStart(seq.width, '0')}`);
}
