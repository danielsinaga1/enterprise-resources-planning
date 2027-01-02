/** Gerakan stok barang bernomor seri yang nomor serinya belum lengkap (barang masuk & keluar). */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DataTable, DocumentLink } from '@/components/shared';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import { SN_BASE, useDebounced, type Direction, type PendingMovement } from './common';

interface PendingResult {
  data: PendingMovement[];
  total: number;
  counts: { in: number; out: number };
}

export default function PendingTab({ onOpen }: { onOpen: (movementId: string) => void }) {
  const { t } = useTranslation('serial');
  const { data: warehouses } = useWarehouseOptions();
  const [direction, setDirection] = useState<Direction>('In');
  const [warehouseId, setWarehouseId] = useState('');
  const [searchInput, setSearchInput] = useState('');
  const search = useDebounced(searchInput.trim());
  const params = { direction, warehouseId: warehouseId || undefined, search: search || undefined };
  const query = useQuery({
    queryKey: ['serial', 'pending', params],
    queryFn: async () => (await api.get<PendingResult>(`${SN_BASE}/pending`, { params })).data,
    placeholderData: keepPreviousData,
  });
  const counts = query.data?.counts;
  const columns = useMemo<ColumnDef<PendingMovement>[]>(() => [
    {
      id: 'movement', header: t('pending.cols.movement'),
      cell: ({ row }) => (
        <div className="flex min-w-0 flex-col items-start gap-0.5">
          <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.movementNumber}</DocumentLink>
          <span className="text-xs text-muted-foreground">{t(`movementTypes.${row.original.movementType}`, { defaultValue: row.original.movementType })}</span>
        </div>
      ),
    },
    { id: 'date', header: t('pending.cols.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
      cell: ({ row }) => formatDate(row.original.date) },
    {
      id: 'item', header: t('pending.cols.item'),
      cell: ({ row }) => (
        <div className="min-w-0">
          <p className="truncate font-medium">{row.original.itemName}</p>
          <p className="text-xs text-muted-foreground">{row.original.warehouseName ?? '—'}</p>
        </div>
      ),
    },
    {
      id: 'reference', header: t('pending.cols.reference'), meta: { hideBelow: 'sm' },
      cell: ({ row }) => (
        <div className="min-w-0">
          <p className="truncate">{row.original.referenceNumber ?? '—'}</p>
          {row.original.partyName && <p className="truncate text-xs text-muted-foreground">{row.original.partyName}</p>}
        </div>
      ),
    },
    {
      id: 'remaining', header: t('pending.cols.remaining'), meta: { align: 'right' },
      cell: ({ row }) => (
        <span className={cn('num font-medium', row.original.assigned > 0 && 'text-warning-text')}>
          {t('pending.remainingOf', { remaining: row.original.remaining, needed: row.original.needed })}
        </span>
      ),
    },
  ], [t, onOpen]);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('pending.hint')}</p>
      <div className="flex flex-wrap items-center gap-3">
        <div className="flex gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('pending.directionLabel')}>
          {(['In', 'Out'] as const).map((d) => (
            <button key={d} type="button" aria-pressed={direction === d} onClick={() => setDirection(d)}
              className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors',
                direction === d ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
              {t(`pending.direction.${d}`)}
              {counts && <span className="ml-1.5 text-xs opacity-80">({d === 'In' ? counts.in : counts.out})</span>}
            </button>
          ))}
        </div>
        <div className="w-full sm:w-56">
          <Select value={warehouseId || NONE_VALUE} onValueChange={(v) => setWarehouseId(v === NONE_VALUE ? '' : v)}>
            <SelectTrigger aria-label={t('common.warehouse')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE_VALUE}>{t('common.allWarehouses')}</SelectItem>
              {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
            </SelectContent>
          </Select>
        </div>
        <Input type="search" className="w-full sm:w-72" value={searchInput} onChange={(e) => setSearchInput(e.target.value)}
          placeholder={t('pending.searchPlaceholder')} aria-label={t('common.search')} />
      </div>
      <DataTable label={t('pending.tableLabel')} itemLabel={t('pending.itemLabel')} columns={columns} data={query.data?.data}
        getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()} onRowClick={(r) => onOpen(r.id)}
        empty={{ title: t('pending.empty.title'), description: t('pending.empty.description') }} />
    </div>
  );
}
