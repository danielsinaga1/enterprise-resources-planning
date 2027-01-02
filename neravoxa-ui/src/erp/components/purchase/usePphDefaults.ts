/**
 * PPh otomatis baris faktur pembelian: aturan pemasok × barang → jenis PPh barang (baris barang persediaan), default pemasok
 * (baris jasa tanpa barang). Lihat GET /purchase/invoices/pph-defaults.
 */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import type { InvoiceItem } from './invoice-item';

export type PphSource = 'party-item' | 'party-item-exempt' | 'item' | 'party';

export interface PphDefault {
  codeId: string | null;
  code: string | null;
  name: string | null;
  article: string | null;
  rate: number | string;
  source: PphSource;
}

export interface PphDefaults {
  partyId: string | null;
  party: PphDefault | null;
  items: Record<string, PphDefault | null>;
}

export function usePphDefaults(partyId: string, itemIds: string[]) {
  const key = [...new Set(itemIds.filter(Boolean))].sort().join(',');
  return useQuery({
    queryKey: ['purchase', 'pph-defaults', partyId, key],
    queryFn: async () => (await api.get<PphDefaults>('/purchase/invoices/pph-defaults', { params: { partyId, itemIds: key || undefined } })).data,
    enabled: !!partyId,
    staleTime: 60_000,
  });
}

/** PPh default satu baris; null bila tidak ada aturan yang berlaku. */
export function lineDefault(d: PphDefaults | undefined, item: InvoiceItem): PphDefault | null {
  if (!d) return null;
  if (item.inventoryItemId) return d.items[item.inventoryItemId] ?? null;
  return item.itemType === 'service' ? d.party : null;
}

export function defaultRate(def: PphDefault | null): number {
  return def ? Number(def.rate) || 0 : 0;
}
