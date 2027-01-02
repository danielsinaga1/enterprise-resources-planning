/**
 * Gerakan stok yang belum teralokasi penuh ke rak/lot: barang masuk (penyimpanan) dan barang keluar (pengambilan).
 * Barang keluar bisa diambil otomatis FEFO sekaligus.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Wand2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { ConfirmDialog, DataTable, DocumentLink } from '@/components/shared';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import AllocationDialog from './AllocationDialog';
import { LB_BASE, errorMessage, num, qty, useDebounced, type Direction, type PendingMovement, type PendingResult } from './common';

export default function PendingTab({ canEdit, initial }: { canEdit: boolean; initial?: { warehouseId?: string; search?: string; direction?: Direction } }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouseOptions();
  const [direction, setDirection] = useState<Direction>(initial?.direction ?? 'In');
  const [warehouseId, setWarehouseId] = useState(initial?.warehouseId ?? '');
  const [searchInput, setSearchInput] = useState(initial?.search ?? '');
  const search = useDebounced(searchInput.trim());
  const [openId, setOpenId] = useState<string | null>(null);
  const [confirmAuto, setConfirmAuto] = useState(false);

  const params = { direction, warehouseId: warehouseId || undefined, search: search || undefined };
  const query = useQuery({
    queryKey: ['lotbin', 'pending', params],
    queryFn: async () => (await api.get<PendingResult>(`${LB_BASE}/pending`, { params })).data,
    placeholderData: keepPreviousData,
  });
  const autoAll = useMutation({
    mutationFn: async () => (await api.post<{ movements: number; fullyPicked: number; partiallyPicked: number }>(`${LB_BASE}/auto-pick`, null,
      { params: { warehouseId: warehouseId || undefined } })).data,
    onSuccess: (r) => {
      toast.success(t('pending.autoDone', { full: r.fullyPicked, partial: r.partiallyPicked, total: r.movements }));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      setConfirmAuto(false);
    },
    onError: (err) => {
      toast.error(errorMessage(err, t('common.failed')));
      setConfirmAuto(false);
    },
  });
  const counts = query.data?.counts;

  const columns = useMemo<ColumnDef<PendingMovement>[]>(
    () => [
      {
        id: 'movement',
        header: t('pending.cols.movement'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => setOpenId(row.original.id)}>{row.original.movementNumber}</DocumentLink>
            <span className="text-xs text-muted-foreground">{t(`movementTypes.${row.original.movementType}`, { defaultValue: row.original.movementType })}</span>
          </div>
        ),
      },
      { id: 'date', header: t('pending.cols.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.date) },
      {
        id: 'item',
        header: t('pending.cols.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.itemName}</p>
            <p className="text-xs text-muted-foreground">{row.original.warehouseName ?? '—'}</p>
          </div>
        ),
      },
      {
        id: 'reference',
        header: t('pending.cols.reference'),
        meta: { hideBelow: 'sm' },
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate">{row.original.referenceNumber ?? '—'}</p>
            {row.original.partyName && <p className="truncate text-xs text-muted-foreground">{row.original.partyName}</p>}
          </div>
        ),
      },
      { id: 'quantity', header: t('pending.cols.quantity'), meta: { align: 'right', hideBelow: 'md' },
        cell: ({ row }) => <span className="num">{qty(row.original.quantity)} {row.original.unit}</span> },
      { id: 'remaining', header: t('pending.cols.remaining'), meta: { align: 'right' },
        cell: ({ row }) => (
          <span className={cn('num font-medium', num(row.original.allocated) > 0 ? 'text-warning-text' : '')}>
            {qty(row.original.remaining)} {row.original.unit}
          </span>
        ) },
    ],
    [t],
  );

  return (
    <div className="space-y-3">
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
        <div className="w-56">
          <Select value={warehouseId || NONE_VALUE} onValueChange={(v) => setWarehouseId(v === NONE_VALUE ? '' : v)}>
            <SelectTrigger aria-label={t('stock.warehouse')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE_VALUE}>{t('stock.allWarehouses')}</SelectItem>
              {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
            </SelectContent>
          </Select>
        </div>
        <Input className="w-64" value={searchInput} onChange={(e) => setSearchInput(e.target.value)} placeholder={t('pending.searchPlaceholder')} aria-label={t('common.search')} />
        {direction === 'Out' && canEdit && (
          <Button className="ml-auto" variant="outline" disabled={!query.data?.data.length || autoAll.isPending} onClick={() => setConfirmAuto(true)}>
            <Wand2 aria-hidden />{t('pending.autoAll')}
          </Button>
        )}
      </div>
      <p className="text-sm text-muted-foreground">{t(`pending.hint.${direction}`)}</p>
      <DataTable
        label={t('pending.tableLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setOpenId(r.id)}
        pageSize={50}
        empty={{
          title: query.data && !query.data.enabled ? t('pending.disabled') : t('pending.empty.title'),
          description: query.data && !query.data.enabled ? undefined : t('pending.empty.description'),
        }}
      />
      {openId && <AllocationDialog movementId={openId} canEdit={canEdit} onClose={() => setOpenId(null)} />}
      <ConfirmDialog open={confirmAuto} onOpenChange={setConfirmAuto} title={t('pending.autoConfirm.title')}
        description={t('pending.autoConfirm.description', { count: query.data?.data.length ?? 0 })}
        confirmLabel={t('pending.autoAll')} loading={autoAll.isPending} onConfirm={() => autoAll.mutate()} />
    </div>
  );
}
