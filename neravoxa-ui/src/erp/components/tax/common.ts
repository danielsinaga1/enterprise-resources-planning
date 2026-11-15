/**
 * Pajak: tipe respons API /taxation/** dan helper bersama (format, unduh berkas XML/CSV, masa pajak, tone status).
 */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, formatRupiah, toNumber } from '@/lib/format';
import type { StatusTone } from '@/lib/status';

export type Num = string | number | null | undefined;

export const TAX_BASE = '/taxation';
export const TRX_CODES = ['01', '02', '03', '04', '05', '06', '07', '08', '09', '10'] as const;
export const ID_TYPES = ['TIN', 'National ID', 'Passport', 'Other ID'] as const;
export const ARTICLES = ['PPh21', 'PPh22', 'PPh23', 'PPh26', 'PPh4(2)', 'PPh15'] as const;
export const DOCUMENT_TYPES = ['Invoice', 'TaxInvoice', 'Contract', 'PaymentProof', 'StatementLetter', 'Others'] as const;
export const OUT_STATUSES = ['Draft', 'Exported', 'Approved', 'Cancelled'] as const;
export const CREDIT_STATUSES = ['Pending', 'Credited', 'NotCredited'] as const;
export const WHT_OUT_STATUSES = ['Draft', 'Exported', 'Issued', 'Cancelled'] as const;
export const WHT_IN_STATUSES = ['Pending', 'Received', 'Cancelled'] as const;

export const STATUS_TONE: Record<string, StatusTone> = {
  Draft: 'neutral',
  Exported: 'info',
  Approved: 'success',
  Issued: 'success',
  Received: 'success',
  Credited: 'success',
  Pending: 'warning',
  NotCredited: 'neutral',
  Cancelled: 'danger',
  Posted: 'success',
};

export interface CompanyProfile {
  isPkp: boolean;
  npwp: string | null;
  nitku: string | null;
  npwp16: string | null;
  nitku22: string | null;
  taxName: string | null;
  taxAddress: string | null;
  vatRate: Num;
  separatePurchaseTax: boolean;
  issues: string[];
}

export interface WhtCode {
  id: string;
  code: string;
  name: string;
  article: string;
  rate: Num;
  payableAccountId: string | null;
  payableAccountNumber: string | null;
  payableAccountName: string | null;
  isActive: boolean;
}

export interface PartyTaxRow {
  partyId: string;
  name: string;
  partyType: string;
  npwp: string | null;
  npwp16: string | null;
  idType: string;
  idNumber: string | null;
  nitku: string | null;
  nitku22: string | null;
  taxName: string | null;
  taxAddress: string | null;
  address: string | null;
  country: string;
  email: string | null;
  trxCode: string | null;
  pphCodeId: string | null;
  pphCode: string | null;
  pphName: string | null;
  isWapu: boolean;
  issues: string[];
}

export interface FakturOutItem {
  lineNo: number;
  opt: string;
  code: string;
  name: string;
  unitCode: string;
  price: Num;
  qty: Num;
  totalDiscount: Num;
  taxBase: Num;
  otherTaxBase: Num;
  vatRate: Num;
  vat: Num;
}

export interface FakturOutRow {
  id: string;
  salesInvoiceId: string;
  invoiceNumber: string;
  invoiceDate: string;
  invoiceStatus: string;
  partyId: string;
  partyName: string;
  fakturDate: string;
  trxCode: string;
  addInfo: string | null;
  facilityStamp: string | null;
  buyerTin: string | null;
  buyerDocType: string;
  buyerDocNumber: string | null;
  buyerCountry: string;
  buyerName: string;
  buyerAddress: string | null;
  buyerEmail: string | null;
  buyerIdtku: string | null;
  dpp: Num;
  otherTaxBase: Num;
  vat: Num;
  status: string;
  fakturNumber: string | null;
  cancelReason: string | null;
  notes: string | null;
  issues: string[];
  items?: FakturOutItem[];
  invoiceVat?: Num;
}

export interface FakturInRow {
  id: string;
  purchaseInvoiceId: string | null;
  invoiceNumber: string | null;
  partyId: string;
  partyName: string;
  sellerTin: string | null;
  sellerName: string;
  fakturNumber: string;
  fakturDate: string;
  dpp: Num;
  vat: Num;
  creditStatus: string;
  creditPeriod: string | null;
  isCancelled: boolean;
  notes: string | null;
  locked: boolean;
  attachmentCount: number;
}

export interface WithholdingRow {
  id: string;
  direction: 'Out' | 'In';
  sourceType: string;
  sourceId: string | null;
  partyId: string;
  partyName: string;
  codeId: string | null;
  taxObjectCode: string | null;
  codeName: string | null;
  article: string;
  docDate: string;
  withholdingDate: string;
  period: string;
  taxBase: Num;
  rate: Num;
  amount: Num;
  documentType: string;
  documentNumber: string | null;
  slipNumber: string | null;
  status: string;
  notes: string | null;
  attachmentCount: number;
  issues: string[];
}

export interface Candidate {
  id: string;
  invoiceNumber: string;
  date: string;
  partyId: string;
  partyName: string;
  grandTotal: Num;
  dpp?: Num;
  vat?: Num;
  taxBase?: Num;
  amount?: Num;
  partyNpwp?: string | null;
  issues?: string[];
}

export interface ExportResult {
  fileName: string;
  xml: string;
  count: number;
  batchId: string;
}

export const num = (v: Num) => toNumber(v) ?? 0;
export const money = (v: Num) => formatRupiah(num(v));
export const pct = (v: Num) => `${formatNumber(num(v), { maxDecimals: 2 })}%`;

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

/** Masa pajak berjalan (YYYY-MM) menurut jam lokal pengguna. */
export function currentPeriod(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
}

export function previousPeriod(period: string): string {
  const [y, m] = period.split('-').map(Number);
  const d = new Date(y, m - 2, 1);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** Simpan teks sebagai berkas di perangkat pengguna (XML impor Coretax, CSV rekap). */
export function downloadText(fileName: string, content: string, mime: string): void {
  const blob = new Blob([content], { type: `${mime};charset=utf-8` });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

/** CSV titik-koma dengan BOM agar terbuka rapi di Excel berbahasa Indonesia. */
export function toCsv(rows: Array<Array<string | number | null | undefined>>): string {
  const cell = (v: string | number | null | undefined) => {
    const s = v === null || v === undefined ? '' : String(v);
    return /[";\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
  };
  return `﻿${rows.map((r) => r.map(cell).join(';')).join('\r\n')}`;
}

/** NPWP/NITKU dikelompokkan empat digit agar mudah dicek mata. */
export function groupDigits(v: string | null | undefined): string {
  return v ? v.replace(/(\d{4})(?=\d)/g, '$1 ') : '—';
}

export function useCompanyProfile() {
  return useQuery({
    queryKey: ['tax', 'company'],
    queryFn: async () => (await api.get<CompanyProfile>(`${TAX_BASE}/company`)).data,
    staleTime: 30_000,
  });
}

export function useWhtCodes(activeOnly = true) {
  return useQuery({
    queryKey: ['tax', 'codes', activeOnly],
    queryFn: async () => (await api.get<WhtCode[]>(`${TAX_BASE}/withholding-codes`, { params: { active: activeOnly } })).data,
    staleTime: 30_000,
  });
}
