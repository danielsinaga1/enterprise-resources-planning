/** Katalog nomor seri (posisi, pelanggan, garansi) dan pelacakan riwayat satu nomor. */
import { useMemo } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { ArrowDownLeft, ArrowUpRight } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, DocumentLink, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { SERIAL_STATUSES, SN_BASE, STATUS_TONE, type SerialDetail, type SerialRow } from './common';

const FILTERS = ['status'] as const;
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

function Warranty({ row }: { row: SerialRow }) {
  const { t } = useTranslation('serial');
  if (!row.warrantyUntil) return <span className="text-muted-foreground">—</span>;
  return (
    <span className={cn('whitespace-nowrap', row.warrantyActive ? 'text-success-text' : 'text-muted-foreground')}>
      {t(row.warrantyActive ? 'list.warrantyActive' : 'list.warrantyExpired', { date: formatDate(row.warrantyUntil) })}
    </span>
  );
}

function Position({ row }: { row: SerialRow }) {
  const { t } = useTranslation('serial');
  if (row.status === 'InStock') return <span>{row.warehouseName}</span>;
  if (row.status === 'Registered') return <span className="text-muted-foreground">—</span>;
  return (
    <div className="min-w-0">
      <p className="truncate">{row.partyName ?? t(`referenceTypes.${row.outReferenceType}`, { defaultValue: row.outMovementType ?? '' })}</p>
      <p className="truncate text-xs text-muted-foreground">{[row.outReferenceNumber, formatDate(row.outDate)].filter(Boolean).join(' · ')}</p>
    </div>
  );
}

export default function SerialsTab({ onOpen }: { onOpen: (serialId: string) => void }) {
  const { t } = useTranslation('serial');
  const list = useListState({ filters: FILTERS });
  const query = useQuery({
    queryKey: ['serial', 'list', list.params],
    queryFn: async () => (await api.get<Paginated<SerialRow>>(SN_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<SerialRow>[]>(() => [
    {
      id: 'serial', header: t('list.cols.serial'),
      cell: ({ row }) => <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.serialNo}</DocumentLink>,
    },
    {
      id: 'item', header: t('list.cols.item'),
      cell: ({ row }) => <div className="min-w-0"><p className="truncate">{row.original.itemName}</p><p className="text-xs text-muted-foreground">{row.original.itemCode}</p></div>,
    },
    { id: 'status', header: t('list.cols.status'), cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} /> },
    { id: 'position', header: t('list.cols.position'), meta: { hideBelow: 'sm' }, cell: ({ row }) => <Position row={row.original} /> },
    { id: 'warranty', header: t('list.cols.warranty'), meta: { hideBelow: 'md' }, cell: ({ row }) => <Warranty row={row.original} /> },
  ], [t, onOpen]);
  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('list.searchPlaceholder')}
        status={{ key: 'status', label: t('list.cols.status'), allLabel: t('list.allStatuses'), options: SERIAL_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) })) }} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('list.tableLabel')} itemLabel={t('list.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)} empty={{ title: t('list.empty.title'), description: t('list.empty.description') }} />
    </div>
  );
}

export function SerialDialog({ id, onClose, onOpenMovement }: { id: string; onClose: () => void; onOpenMovement: (movementId: string) => void }) {
  const { t } = useTranslation('serial');
  const { data: s } = useQuery({ queryKey: ['serial', 'detail', id], queryFn: async () => (await api.get<SerialDetail>(`${SN_BASE}/${id}`)).data });
  const facts: Array<[string, React.ReactNode]> = s ? [
    [t('detail.position'), <Position key="p" row={s} />],
    [t('detail.received'), s.receivedAt ? formatDate(s.receivedAt) : '—'],
    [t('detail.delivered'), s.deliveredOn ? formatDate(s.deliveredOn) : '—'],
    [t('detail.warranty'), s.warrantyMonths != null ? <span key="w">{t('detail.warrantyMonths', { count: s.warrantyMonths })} · {s.warrantyUntil ? <Warranty row={s} /> : <span className="text-muted-foreground">{t('detail.warrantyNotStarted')}</span>}</span> : '—'],
  ] : [];
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">
            {s ? <><span className="font-mono">{s.serialNo}</span><span className="font-normal text-muted-foreground">· {s.itemName}</span>
              <StatusBadge status={s.status} label={t(`status.${s.status}`)} tone={STATUS_TONE[s.status]} /></> : t('common.loading')}
          </DialogTitle>
          <DialogDescription>{t('detail.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <dl className="grid grid-cols-1 gap-x-6 gap-y-2 text-sm sm:grid-cols-2">
            {facts.map(([k, v]) => (
              <div key={k} className="min-w-0">
                <dt className="text-xs text-muted-foreground">{k}</dt>
                <dd className="min-w-0">{v}</dd>
              </div>
            ))}
          </dl>
          <ScrollRegion label={t('detail.history')} className="relative rounded-md border border-border">
            <table className="w-full min-w-[640px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} text-left`}>{t('detail.cols.date')}</th>
                  <th className={`${th} text-left`}>{t('detail.cols.event')}</th>
                  <th className={`${th} text-left`}>{t('detail.cols.document')}</th>
                  <th className={`${th} text-left`}>{t('detail.cols.party')}</th>
                  <th className={`${th} text-left`}>{t('detail.cols.warehouse')}</th>
                </tr>
              </thead>
              <tbody>
                {(s?.events ?? []).map((e) => (
                  <tr key={e.id} className="border-t border-border">
                    <td className="whitespace-nowrap px-2 py-1.5">{formatDate(e.date)}</td>
                    <td className="px-2 py-1.5">
                      <span className="inline-flex items-center gap-1">
                        {e.direction === 'In' ? <ArrowDownLeft className="size-3.5 text-success-text" aria-hidden /> : <ArrowUpRight className="size-3.5 text-muted-foreground" aria-hidden />}
                        {e.sourceType === 'Opening' ? t('detail.opening') : t(`movementTypes.${e.movementType}`, { defaultValue: e.movementType ?? '' })}
                      </span>
                    </td>
                    <td className="px-2 py-1.5">
                      {e.movementId ? (
                        <Button variant="link" className="h-auto p-0 font-mono text-xs" onClick={() => onOpenMovement(e.movementId!)}>{e.movementNumber}</Button>
                      ) : '—'}
                      {e.referenceNumber && <span className="block text-xs text-muted-foreground">{t(`referenceTypes.${e.referenceType}`, { defaultValue: e.referenceType ?? '' })} {e.referenceNumber}</span>}
                    </td>
                    <td className="px-2 py-1.5">{e.partyName ?? '—'}</td>
                    <td className="px-2 py-1.5">{e.warehouseName ?? '—'}</td>
                  </tr>
                ))}
                {s && s.events.length === 0 && <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('detail.noEvents')}</td></tr>}
              </tbody>
            </table>
          </ScrollRegion>
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
