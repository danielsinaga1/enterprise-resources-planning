/**
 * Harga jual, diskon & batas kredit: tipe respons API /sales-pricing/** dan helper bersama
 * (harga & diskon usulan untuk form penjualan, status kredit pelanggan, grup, sales, pengaturan insentif).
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
  customerGroupId: string | null;
  customerGroupCode: string | null;
  customerGroupName: string | null;
  salespersonId: string | null;
  salespersonCode: string | null;
  salespersonName: string | null;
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

export type DiscountMode = 'Cascade' | 'Additive';

export interface SuggestedPrice {
  /** Null bila hanya aturan diskon yang cocok (harga tetap dari form). */
  rate: number | null;
  /** Gabungan diskon daftar harga + aturan diskon. */
  discount: number;
  minQty: number | null;
  priceListId: string | null;
  priceListCode: string | null;
  priceListName: string | null;
  source: 'Customer' | 'Default' | null;
  listDiscount: number;
  ruleDiscount: number | null;
  ruleCode: string | null;
  ruleName: string | null;
  discountMode: DiscountMode;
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
    const text = (v: unknown) => (v == null ? null : String(v));
    return {
      rate: d.rate == null ? null : toNumber(d.rate as Num) ?? 0,
      discount: toNumber(d.discount as Num) ?? 0,
      minQty: d.minQty == null ? null : toNumber(d.minQty as Num) ?? 0,
      priceListId: text(d.priceListId),
      priceListCode: text(d.priceListCode),
      priceListName: text(d.priceListName),
      source: d.source === 'Customer' ? 'Customer' : d.source === 'Default' ? 'Default' : null,
      listDiscount: toNumber(d.listDiscount as Num) ?? 0,
      ruleDiscount: d.ruleDiscount == null ? null : toNumber(d.ruleDiscount as Num) ?? 0,
      ruleCode: text(d.ruleCode),
      ruleName: text(d.ruleName),
      discountMode: d.discountMode === 'Additive' ? 'Additive' : 'Cascade',
    };
  } catch {
    return null;
  }
}

type TFn = (key: string, opts?: Record<string, unknown>) => string;

/** Keterangan asal harga & diskon usulan untuk baris form ("Harga dari daftar STD · diskon DIST 3%"). */
export function suggestionLabel(p: SuggestedPrice, t: TFn): string {
  const fmt = (v: number) => v.toLocaleString('id-ID', { maximumFractionDigits: 2 });
  if (p.priceListCode && p.ruleCode) {
    return t('suggest.fromListAndRule', { code: p.priceListCode, rule: p.ruleCode, pct: fmt(p.ruleDiscount ?? 0), total: fmt(p.discount) });
  }
  if (p.ruleCode) return t('suggest.fromRule', { rule: p.ruleCode, pct: fmt(p.ruleDiscount ?? 0) });
  return t('suggest.fromList', { code: p.priceListCode ?? '' });
}

// ───────────────────────────── grup, sales, aturan diskon, pengaturan insentif ─────────────────────────────

export interface CustomerGroup {
  id: string;
  code: string;
  name: string;
  notes: string | null;
  isActive: boolean;
  memberCount: number;
  discountRuleCount: number;
  rebateCount: number;
  updatedAt: string;
  members?: Array<{ partyId: string; partyName: string; isActive: boolean }>;
}

export interface ItemGroup {
  id: string;
  code: string;
  name: string;
  notes: string | null;
  isActive: boolean;
  memberCount: number;
  discountRuleCount: number;
  rebateCount: number;
  updatedAt: string;
  members?: Array<{ inventoryItemId: string | null; serviceItemId: string | null; code: string; name: string; unit: string }>;
}

export interface Membership {
  partyId?: string;
  inventoryItemId?: string | null;
  serviceItemId?: string | null;
  groupId: string;
  groupCode: string;
  groupName: string;
}

/** Kolom cakupan pelanggan × barang pada aturan diskon, rebate, dan komisi. */
export interface ScopeRow {
  partyId: string | null;
  partyName: string | null;
  customerGroupId: string | null;
  customerGroupCode: string | null;
  customerGroupName: string | null;
  itemGroupId: string | null;
  itemGroupCode: string | null;
  itemGroupName: string | null;
  inventoryItemId: string | null;
  serviceItemId: string | null;
  itemCode: string | null;
  itemName: string | null;
  itemUnit: string | null;
}

export type ValidityStatus = PriceListStatus;

export interface DiscountRule extends ScopeRow {
  id: string;
  code: string;
  name: string;
  minQty: Num;
  discountPct: Num;
  validFrom: string | null;
  validTo: string | null;
  isActive: boolean;
  notes: string | null;
  status: ValidityStatus;
  updatedAt: string;
}

export interface Salesperson {
  id: string;
  code: string;
  name: string;
  userId: string | null;
  userName: string | null;
  partyId: string | null;
  partyName: string | null;
  phone: string | null;
  email: string | null;
  isActive: boolean;
  notes: string | null;
  customerCount: number;
  ruleCount: number;
  updatedAt: string;
}

export interface IncentiveSettings {
  discountMode: DiscountMode;
  commissionBasis: 'Invoiced' | 'Paid';
  rebateAccountId: string | null;
  rebateAccountNumber: string | null;
  rebateAccountName: string | null;
  commissionExpenseAccountId: string | null;
  commissionExpenseAccountNumber: string | null;
  commissionExpenseAccountName: string | null;
  commissionPayableAccountId: string | null;
  commissionPayableAccountNumber: string | null;
  commissionPayableAccountName: string | null;
  updatedAt: string | null;
  canPost: boolean;
}

export const INCENTIVE_POST_CAP = 'sales.incentive_post';

export function useCustomerGroups(activeOnly = false) {
  return useQuery({
    queryKey: ['sales-pricing', 'customer-groups', 'options', activeOnly],
    queryFn: async () => (await api.get<{ data: CustomerGroup[] }>(`${SP_BASE}/customer-groups`, { params: { limit: 500, activeOnly: activeOnly || undefined } })).data.data,
    staleTime: 30_000,
  });
}

export function useItemGroups(activeOnly = false) {
  return useQuery({
    queryKey: ['sales-pricing', 'item-groups', 'options', activeOnly],
    queryFn: async () => (await api.get<{ data: ItemGroup[] }>(`${SP_BASE}/item-groups`, { params: { limit: 500, activeOnly: activeOnly || undefined } })).data.data,
    staleTime: 30_000,
  });
}

export function useSalespeople(activeOnly = false, enabled = true) {
  return useQuery({
    queryKey: ['sales-pricing', 'salespeople', 'options', activeOnly],
    queryFn: async () => (await api.get<{ data: Salesperson[] }>(`${SP_BASE}/salespeople`, { params: { limit: 500, activeOnly: activeOnly || undefined } })).data.data,
    staleTime: 30_000,
    enabled,
  });
}

export function useIncentiveSettings() {
  return useQuery({
    queryKey: ['sales-pricing', 'incentive-settings'],
    queryFn: async () => (await api.get<IncentiveSettings>(`${SP_BASE}/incentive-settings`)).data,
    staleTime: 30_000,
  });
}

export function useServiceItemOptions(enabled = true) {
  return useQuery({
    queryKey: ['service-items', 'pricing-options'],
    queryFn: async () => {
      const res = await api.get('/service-items', { params: { limit: 500 } });
      const all = (res.data.data ?? res.data) as Array<{ id: string; code: string; name: string; unit?: string; isActive?: boolean }>;
      return all.filter((s) => s.isActive !== false).map((s) => ({ value: s.id, label: `${s.code} · ${s.name}`, name: s.name, unit: s.unit ?? '' }));
    },
    staleTime: 60_000,
    enabled,
  });
}

export interface AccountOption {
  id: string;
  accountNumber: string;
  name: string;
  rootType: string;
  isGroup: boolean;
  isActive?: boolean;
}

/** Akun detail aktif (untuk akun rebate & komisi). */
export function usePostingAccounts(enabled = true) {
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
