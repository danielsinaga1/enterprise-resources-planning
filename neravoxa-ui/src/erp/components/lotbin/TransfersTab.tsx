/** Riwayat pindah rak (PRK-…) dan pembatalannya. Pembatalan ditolak bila isi rak tujuan sudah terpakai. */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { ArrowRightLeft, Ban } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { ConfirmDialog, DataTable, RowActions, StatusBadge } from '@/components/shared';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import BinTransferDialog from './BinTransferDialog';
import { LB_BASE, errorMessage, qty, type BinTransfer } from './common';

export default function TransfersTab({ canEdit, canCancel }: { canEdit: boolean; canCancel: boolean }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState('');
  const [creating, setCreating] = useState(false);
  const [cancelling, setCancelling] = useState<BinTransfer | null>(null);
  const query = useQuery({
    queryKey: ['lotbin', 'bin-transfers', warehouseId],
    queryFn: async () => (await api.get<BinTransfer[]>(`${LB_BASE}/bin-transfers`, { params: { warehouseId: warehouseId || undefined } })).data,
  });
  const cancel = useMutation({
    mutationFn: async (id: string) => (await api.post<BinTransfer>(`${LB_BASE}/bin-transfers/${id}/cancel`)).data,
    onSuccess: (d) => {
      toast.success(t('transfers.cancelled', { number: d.transferNumber }));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      setCancelling(null);
    },
    onError: (err) => {
      toast.error(errorMessage(err, t('common.failed')));
      setCancelling(null);
    },
  });

  const columns = useMemo<ColumnDef<BinTransfer>[]>(
    () => [
      {
        id: 'number',
        header: t('transfers.cols.number'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="font-medium">{row.original.transferNumber}</p>
            <p className="num text-xs text-muted-foreground">{formatDate(row.original.date)}</p>
          </div>
        ),
      },
      {
        id: 'item',
        header: t('transfers.cols.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate">{row.original.itemName}</p>
            <p className="text-xs text-muted-foreground">{row.original.warehouseName}{row.original.lotNumber ? ` · ${row.original.lotNumber}` : ''}</p>
          </div>
        ),
      },
      { id: 'route', header: t('transfers.cols.route'), cell: ({ row }) => <span className="whitespace-nowrap">{row.original.fromBin} → {row.original.toBin}</span> },
      { id: 'qty', header: t('transfers.cols.quantity'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{qty(row.original.quantity)} {row.original.unit}</span> },
      {
        id: 'status',
        header: t('common.status'),
        meta: { hideBelow: 'sm' },
        cell: ({ row }) => row.original.isCancelled
          ? <StatusBadge status="Cancelled" label={t('transfers.status.cancelled')} tone="neutral" />
          : <StatusBadge status="Active" label={t('transfers.status.active')} tone="success" />,
      },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => (
          <RowActions label={row.original.transferNumber} actions={[
            { label: t('transfers.cancel'), icon: Ban, hidden: !canCancel || row.original.isCancelled, onSelect: () => setCancelling(row.original) },
          ]} />
        ),
      },
    ],
    [t, canCancel],
  );

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-3">
        <div className="w-56">
          <Select value={warehouseId || NONE_VALUE} onValueChange={(v) => setWarehouseId(v === NONE_VALUE ? '' : v)}>
            <SelectTrigger aria-label={t('stock.warehouse')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE_VALUE}>{t('stock.allWarehouses')}</SelectItem>
              {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
            </SelectContent>
          </Select>
        </div>
        <p className="flex-1 text-sm text-muted-foreground">{t('transfers.hint')}</p>
        {canEdit && <Button onClick={() => setCreating(true)}><ArrowRightLeft aria-hidden />{t('transfers.create')}</Button>}
      </div>
      <DataTable
        label={t('transfers.tableLabel')}
        columns={columns}
        data={query.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        rowClassName={(r) => (r.isCancelled ? 'text-muted-foreground line-through decoration-muted-foreground/40' : undefined)}
        pageSize={50}
        empty={{ title: t('transfers.empty') }}
      />
      {creating && <BinTransferDialog onClose={() => setCreating(false)} />}
      <ConfirmDialog open={!!cancelling} onOpenChange={(o) => !o && setCancelling(null)} tone="danger"
        title={t('transfers.cancelConfirm.title', { number: cancelling?.transferNumber ?? '' })}
        description={t('transfers.cancelConfirm.description')}
        confirmLabel={t('transfers.cancel')} loading={cancel.isPending} onConfirm={() => { if (cancelling) cancel.mutate(cancelling.id); }} />
    </div>
  );
}
