/** Valas & kurs: tipe respons API /fx/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, toNumber } from '@/lib/format';

export type Num = string | number | null | undefined;
export type DocType = 'SalesInvoice' | 'PurchaseInvoice';

export const FX_BASE = '/fx';

export interface Currency {
  code: string;
  name: string;
  symbol: string | null;
  decimals: number;
  isActive: boolean;
  latestRate: Num;
  latestDate: string | null;
}

export interface RateRow {
  id: string;
  currencyCode: string;
  rateDate: string;
  rate: Num;
  source: 'Manual' | 'BI' | 'KMK';
  notes: string | null;
  createdByName: string | null;
}

export interface FxDoc {
  id: string;
  docType: DocType;
  docId: string;
  docNumber: string;
  docDate: string;
  docStatus: string;
  partyId: string;
  partyName: string;
  currencyCode: string;
  rate: Num;
  foreignTotal: Num;
  idrTotal: Num;
  idrOutstanding: Num;
  foreignOutstanding: Num;
  realizedGain: Num;
  notes: string | null;
}

export interface FxDocDetail extends FxDoc {
  settlements: Array<{ id: string; date: string; foreignAmount: Num; rate: Num; idrAtDocumentRate: Num; idrAtPaymentRate: Num; fxGain: Num;
    paymentNumber: string | null; journalNumber: string | null }>;
}

export interface RevalPreview {
  period: string;
  rateDate: string;
  lines: Array<{ fxDocumentId: string; docType: DocType; docNumber: string; partyName: string; currencyCode: string; foreignOutstanding: Num;
    bookIdr: Num; closingRate: Num; revaluedIdr: Num; gain: Num }>;
  totalGain: Num;
  totalLoss: Num;
  net: Num;
  missingRates: string[];
  closingRates: Record<string, Num>;
  alreadyPosted: boolean;
}

export interface RevalRow {
  id: string;
  period: string;
  rateDate: string;
  totalGain: Num;
  totalLoss: Num;
  journalNumber: string | null;
  reversalNumber: string | null;
  createdByName: string | null;
  lineCount: number;
}

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

/** Nilai valas dengan kode mata uang, mis. "USD 1.000,00". */
export function fc(code: string, v: Num): string {
  return `${code} ${formatNumber(v, { decimals: 2 })}`;
}

export function rateText(v: Num): string {
  return formatNumber(v, { maxDecimals: 6 });
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function previousMonth(): string {
  const d = new Date();
  d.setDate(1);
  d.setMonth(d.getMonth() - 1);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
}

export function useCurrencies() {
  return useQuery({
    queryKey: ['fx', 'currencies'],
    queryFn: async () => (await api.get<Currency[]>(`${FX_BASE}/currencies`)).data,
    staleTime: 30_000,
  });
}

/** Kurs terakhir ≤ tanggal (null bila belum ada). */
export function useRateOn(currency: string, date: string) {
  return useQuery({
    queryKey: ['fx', 'rate', currency, date],
    queryFn: async () => (await api.get<{ found: boolean; rate?: Num; rateDate?: string }>(`${FX_BASE}/rate`, { params: { currency, date } })).data,
    enabled: !!currency && !!date && currency !== 'IDR',
  });
}

export { useCashAccounts } from '../paymentrun/common';
