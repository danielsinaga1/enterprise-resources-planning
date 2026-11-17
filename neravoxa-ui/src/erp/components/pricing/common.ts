/**
 * Harga jual & batas kredit: tipe respons API /sales-pricing/** dan helper bersama
 * (harga usulan untuk form penjualan, status kredit pelanggan).
 */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { toNumber } from '@/lib/format';

export type Num = string | number | null | undefined;
export type CreditMode = 'Off' | 'Warn' | 'Block';

export const SP_BASE = '/sales-pricing';
export const CREDIT_MODES: CreditMode[] = ['Off', 'Warn', 'Block'];
export const CREDIT_MANAGE_CAP = 'sales.credit_manage';

export interface CreditSettings {
  mode: CreditMode;
  includeOpenOrders: boolean;
  customersWithLimit: number;
  customersOnHold: number;
  canManageCredit: boolean;
}

export interface CreditStatus {
  partyId: string;
  partyName: string;
  isActive: boolean;
  creditLimit: Num;
  arOutstanding: Num;
  openOrders: Num;
  exposure: Num;
  available: Num;
  usagePct: Num;
  isOverLimit: boolean;
  isOnHold: boolean;
  holdReason: string | null;
  priceListId: string | null;
  priceListCode: string | null;
  priceListName: string | null;
  updatedAt: string | null;
  mode: CreditMode;
}

export type PriceListStatus = 'Active' | 'Scheduled' | 'Expired' | 'Inactive';

export interface PriceListRow {
  id: string;
  code: string;
  name: string;
  validFrom: string | null;
  validTo: string | null;
  isActive: boolean;
  isDefault: boolean;
  notes: string | null;
  status: PriceListStatus;
  itemCount: number;
  customerCount: number;
  updatedAt: string;
}

export interface PriceListItem {
  id: string;
  inventoryItemId: string | null;
  serviceItemId: string | null;
  code: string;
  name: string;
  unit: string;
  minQty: Num;
  price: Num;
  discountPct: Num;
}

export interface PriceListDetail extends PriceListRow {
  items: PriceListItem[];
}

export interface SuggestedPrice {
  rate: number;
  discount: number;
  minQty: number;
  priceListId: string;
  priceListCode: string;
  priceListName: string;
  source: 'Customer' | 'Default';
}

export const STATUS_TONE: Record<PriceListStatus, 'success' | 'info' | 'neutral' | 'warning'> = {
  Active: 'success',
  Scheduled: 'info',
  Expired: 'warning',
  Inactive: 'neutral',
};

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

/** Kode error respons API (mis. CREDIT_LIMIT / CREDIT_HOLD). */
export function errorCode(err: unknown): string | null {
  const data = (err as { response?: { data?: { code?: unknown } } })?.response?.data;
  return typeof data?.code === 'string' ? data.code : null;
}

export function useCreditSettings() {
  return useQuery({
    queryKey: ['sales-pricing', 'settings'],
    queryFn: async () => (await api.get<CreditSettings>(`${SP_BASE}/settings`)).data,
    staleTime: 30_000,
  });
}

/** Status kredit satu pelanggan (null = belum dipilih). */
export function useCreditStatus(partyId: string | null | undefined) {
  return useQuery({
    queryKey: ['sales-pricing', 'customer', partyId],
    queryFn: async () => (await api.get<CreditStatus>(`${SP_BASE}/customers/${partyId}`)).data,
    enabled: !!partyId,
    staleTime: 15_000,
  });
}

/**
 * Harga usulan dari daftar harga (daftar pelanggan, lalu daftar bawaan). Null bila tidak ada, atau bila permintaan
 * gagal — form tetap bisa diisi manual.
 */
export async function suggestPrice(params: {
  partyId?: string | null;
  inventoryItemId?: string | null;
  serviceItemId?: string | null;
  quantity?: number;
  date?: string | null;
}): Promise<SuggestedPrice | null> {
  if (!params.inventoryItemId && !params.serviceItemId) return null;
  try {
    const res = await api.get<{ found: boolean } & Partial<Record<keyof SuggestedPrice, unknown>>>(`${SP_BASE}/price`, {
      params: {
        partyId: params.partyId || undefined,
        inventoryItemId: params.inventoryItemId || undefined,
        serviceItemId: params.inventoryItemId ? undefined : params.serviceItemId || undefined,
        quantity: params.quantity && params.quantity > 0 ? params.quantity : undefined,
        date: params.date || undefined,
      },
    });
    const d = res.data;
    if (!d.found) return null;
    return {
      rate: toNumber(d.rate as Num) ?? 0,
      discount: toNumber(d.discount as Num) ?? 0,
      minQty: toNumber(d.minQty as Num) ?? 0,
      priceListId: String(d.priceListId),
      priceListCode: String(d.priceListCode),
      priceListName: String(d.priceListName),
      source: d.source === 'Customer' ? 'Customer' : 'Default',
    };
  } catch {
    return null;
  }
}
