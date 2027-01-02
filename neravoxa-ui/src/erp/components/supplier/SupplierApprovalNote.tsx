/**
 * Peringatan Pemasok Disetujui di form PO: barang yang pemasoknya belum disetujui, kedaluwarsa, diblokir, atau bersyarat.
 * Tidak tampil bila pemeriksaan nonaktif atau semua barang aman.
 */
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Ban } from 'lucide-react';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { ASL_BASE, type AslCheck } from './common';

const BLOCKING = new Set(['NotApproved', 'Expired', 'Blocked']);

export default function SupplierApprovalNote({ partyId, itemIds, date }: { partyId: string | null; itemIds: string[]; date?: string }) {
  const { t } = useTranslation('supplier');
  const ids = [...new Set(itemIds.filter(Boolean))].sort();
  const { data } = useQuery({
    queryKey: ['approved-suppliers', 'check', partyId, ids.join(','), date],
    queryFn: async () => (await api.get<AslCheck>(`${ASL_BASE}/check`, { params: { partyId, itemIds: ids.join(','), date } })).data,
    enabled: !!partyId && ids.length > 0,
    staleTime: 15_000,
  });
  if (!data || data.mode === 'Off') return null;
  const issues = data.items.filter((i) => i.message);
  if (issues.length === 0) return null;
  const blocking = data.mode === 'Block' && issues.some((i) => BLOCKING.has(i.state));
  const Icon = blocking ? Ban : AlertTriangle;
  return (
    <div role="status" className={cn('flex items-start gap-2 rounded-md px-3 py-2 text-sm',
      blocking ? 'bg-danger-subtle text-danger-text' : 'bg-warning-subtle text-warning-text')}>
      <Icon className="mt-0.5 size-4 shrink-0" aria-hidden />
      <div className="min-w-0 space-y-0.5">
        <p className="font-medium">{t(blocking ? 'note.blocking' : 'note.warning')}</p>
        <ul className="list-disc pl-4">{issues.map((i) => <li key={i.itemId}>{i.message}</li>)}</ul>
      </div>
    </div>
  );
}
