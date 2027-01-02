/** Tab Ketersediaan (stok − ditahan QC − direservasi per item × gudang), Reservasi (daftar + lepas), dan Pengaturan. */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Switch } from '@/components/ui/switch';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { RES_TONE, RS_BASE, errorMessage, num, qty, useReservationSettings, type AvailabilityRow, type ReservationRow } from './common';

const AV_FILTERS = ['onlyReserved'] as const;

export function AvailabilityTab() {
  const { t } = useTranslation('reservation');
  const list = useListState({ filters: AV_FILTERS });
  const query = useQuery({
    queryKey: ['stock-reservations', 'availability', list.params],
    queryFn: async () => (await api.get<Paginated<AvailabilityRow>>(`${RS_BASE}/availability`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<AvailabilityRow>[]>(() => [
    {
      id: 'item', header: t('availability.cols.item'),
      cell: ({ row }) => <div className="min-w-0"><span className="font-medium">{row.original.itemName}</span>
        <span className="block text-xs text-muted-foreground">{row.original.itemCode} · {row.original.warehouseName}</span></div>,
    },
    { id: 'stock', header: t('availability.cols.stock'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{qty(row.original.stock)} {row.original.unit}</span> },
    { id: 'held', header: t('availability.cols.qcHeld'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{num(row.original.qcHeld) ? qty(row.original.qcHeld) : '—'}</span> },
    { id: 'reserved', header: t('availability.cols.reserved'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{num(row.original.reserved) ? qty(row.original.reserved) : '—'}</span> },
    {
      id: 'available', header: t('availability.cols.available'), meta: { align: 'right' },
      cell: ({ row }) => <span className={cn('num font-medium', num(row.original.available) < 0 && 'text-danger-text')}>{qty(row.original.available)}</span>,
    },
  ], [t]);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('availability.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('availability.searchPlaceholder')}
        status={{ key: 'onlyReserved', label: t('availability.filter'), allLabel: t('availability.all'), options: [{ value: 'true', label: t('availability.onlyReserved') }] }} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('availability.tableLabel')} itemLabel={t('availability.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => `${r.itemId}-${r.warehouseId}`} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        empty={{ title: t('availability.empty.title'), description: t('availability.empty.description') }} />
    </div>
  );
}

const RES_FILTERS = ['status', 'sourceType'] as const;

export function ReservationsTab({ canEdit, onOpenSource }: { canEdit: boolean; onOpenSource: (r: ReservationRow) => void }) {
  const { t } = useTranslation('reservation');
  const list = useListState({ filters: RES_FILTERS });
  const [releasing, setReleasing] = useState<ReservationRow | null>(null);
  const query = useQuery({
    queryKey: ['stock-reservations', 'list', list.params],
    queryFn: async () => (await api.get<Paginated<ReservationRow>>(RS_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<ReservationRow>[]>(() => [
    {
      id: 'item', header: t('reservations.cols.item'),
      cell: ({ row }) => <div className="min-w-0"><span className="font-medium">{row.original.itemName}</span>
        <span className="block text-xs text-muted-foreground">{row.original.itemCode} · {row.original.warehouseName}</span></div>,
    },
    {
      id: 'source', header: t('reservations.cols.source'),
      cell: ({ row }) => (
        <div className="flex min-w-0 flex-col items-start">
          <button type="button" className="font-mono text-xs text-primary underline-offset-2 hover:underline" onClick={() => onOpenSource(row.original)}>
            {row.original.sourceNumber ?? '—'}
          </button>
          <span className="text-xs text-muted-foreground">{t(`sourceTypes.${row.original.sourceType}`)} · {row.original.sourceParty}</span>
        </div>
      ),
    },
    { id: 'qty', header: t('reservations.cols.quantity'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{qty(row.original.quantity)} {row.original.unit}</span> },
    { id: 'open', header: t('reservations.cols.open'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-medium">{qty(row.original.openQty)}</span> },
    {
      id: 'status', header: t('common.status'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start gap-0.5">
          <StatusBadge status={row.original.status} label={t(`reservations.status.${row.original.status}`)} tone={RES_TONE[row.original.status]} />
          {row.original.releaseReason && <span className="text-xs text-muted-foreground">{row.original.releaseReason}</span>}
        </div>
      ),
    },
    { id: 'created', header: t('reservations.cols.created'), cell: ({ row }) => <span className="text-xs">{formatDate(row.original.createdAt)}<span className="block text-muted-foreground">{row.original.createdByName}</span></span> },
    {
      id: 'actions', header: () => <span className="sr-only">{t('reservations.cols.actions')}</span>, meta: { align: 'right' },
      cell: ({ row }) => canEdit && row.original.status === 'Open'
        ? <Button size="sm" variant="ghost" onClick={() => setReleasing(row.original)}>{t('reservations.release')}</Button> : null,
    },
  ], [t, canEdit, onOpenSource]);
  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('reservations.searchPlaceholder')}
        status={{ key: 'status', label: t('reservations.filter'), allLabel: t('reservations.openOnly'), options: [{ value: 'all', label: t('reservations.all') }] }} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('reservations.tableLabel')} itemLabel={t('reservations.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        empty={{ title: t('reservations.empty.title'), description: t('reservations.empty.description') }} />
      {releasing && <ReleaseDialog row={releasing} onClose={() => setReleasing(null)} />}
    </div>
  );
}

function ReleaseDialog({ row, onClose }: { row: ReservationRow; onClose: () => void }) {
  const { t } = useTranslation('reservation');
  const queryClient = useQueryClient();
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const release = useMutation({
    mutationFn: () => api.post(`${RS_BASE}/${row.id}/release`, { reason: reason.trim() || null }),
    onSuccess: () => { toast.success(t('reserve.released')); queryClient.invalidateQueries({ queryKey: ['stock-reservations'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !release.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('reservations.releaseTitle')}</DialogTitle>
          <DialogDescription>{t('reservations.releaseDescription', { item: row.itemName, qty: qty(row.openQty), unit: row.unit, source: row.sourceNumber })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody>
          <Field label={t('reservations.reason')}><Input value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={release.isPending}>{t('common.cancel')}</Button>
          <Button variant="destructive" onClick={() => release.mutate()} disabled={release.isPending}>{t('reservations.release')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

export function SettingsCard({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('reservation');
  const queryClient = useQueryClient();
  const { data } = useReservationSettings();
  const [enabled, setEnabled] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => { if (data) setEnabled(data.isEnabled); }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${RS_BASE}/settings`, { isEnabled: enabled }),
    onSuccess: () => { toast.success(t('settings.saved')); queryClient.invalidateQueries({ queryKey: ['stock-reservations'] }); setError(''); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('settings.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-3">
        <label className="flex items-center gap-3">
          <Switch checked={enabled} onCheckedChange={(v: boolean) => setEnabled(v)} disabled={!canEdit} />
          <span className="text-sm">{t('settings.enabled')}</span>
        </label>
        <ul className="list-disc space-y-1 pl-5 text-sm text-muted-foreground">
          <li>{t('settings.point1')}</li>
          <li>{t('settings.point2')}</li>
          <li>{t('settings.point3')}</li>
        </ul>
        {data && <p className="text-sm text-muted-foreground">{t('settings.summary', { reservations: data.activeReservations, pickLists: data.openPickLists })}</p>}
        <FormError message={error} />
        {canEdit && <div className="flex justify-end"><Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button></div>}
      </CardContent>
    </Card>
  );
}
