/**
 * Rencana kirim (padanan IFS "Customer Order Lines to Deliver"): jadwal yang belum terkirim penuh dari Sales Order terbuka,
 * urut tanggal rencana, dengan status per hari ini dan kecukupan stok saat ini. Klik baris membuka Sales Order untuk
 * membuat Surat Jalan sesuai jadwal.
 */
import { useMemo } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { ComboboxFilter, DataTable, DocumentLink, FilterBar, listTableProps } from '@/components/shared';
import SlotStatusBadge from './SlotStatusBadge';
import { DS_BASE, DS_KEY, num, qty, type PlanResponse, type PlanRow } from './common';

const FILTERS = ['status', 'from', 'to', 'partyId'] as const;
const CARDS = [
  { key: 'overdue', status: 'Overdue', tone: 'text-danger-text' },
  { key: 'dueToday', status: 'DueToday', tone: 'text-warning-text' },
  { key: 'soon', status: 'Soon', tone: 'text-info-text' },
  { key: 'upcoming', status: 'Upcoming', tone: '' },
  { key: 'unscheduled', status: 'Unscheduled', tone: '' },
] as const;

export default function PlanTab({ onOpenOrder }: { onOpenOrder: (soId: string) => void }) {
  const { t } = useTranslation('schedule');
  const list = useListState({ filters: FILTERS });
  const partyPicker = usePartyPicker({ type: 'Customer', selectedId: list.filters.partyId || null });
  const query = useQuery({
    queryKey: [DS_KEY, 'plan', list.params],
    queryFn: async () => (await api.get<PlanResponse>(DS_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const summary = query.data?.summary;
  const columns = useMemo<ColumnDef<PlanRow>[]>(
    () => [
      {
        id: 'date', header: t('cols.plannedDate'),
        cell: ({ row }) => (
          <div className="flex flex-col items-start gap-1">
            <span className="text-sm">{row.original.plannedDate ? formatDate(row.original.plannedDate) : t('dialog.noDate')}</span>
            <SlotStatusBadge slot={row.original} />
          </div>
        ),
      },
      {
        id: 'order', header: t('cols.order'), meta: { hideBelow: 'sm' },
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start">
            <DocumentLink onClick={() => onOpenOrder(row.original.salesOrderId)}>{row.original.soNumber}</DocumentLink>
            <span className="text-xs text-muted-foreground">{row.original.partyName}</span>
            {row.original.customerRefNo && <span className="text-xs text-muted-foreground">{t('plan.customerRef', { ref: row.original.customerRefNo })}</span>}
          </div>
        ),
      },
      {
        id: 'item', header: t('cols.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <span className="block text-sm">{row.original.itemName}</span>
            {row.original.itemCode && <span className="block font-mono text-xs text-muted-foreground">{row.original.itemCode}</span>}
            {row.original.notes && <span className="block text-xs text-muted-foreground">{row.original.notes}</span>}
            {/* Ponsel: SO, sisa kirim, dan stok ditumpuk di sini karena kolomnya disembunyikan. */}
            <span className="block text-xs text-muted-foreground sm:hidden">{row.original.soNumber} · {row.original.partyName}</span>
            <span className="block text-xs sm:hidden">
              <span className="num font-medium">{t('plan.mobileRemaining', { quantity: qty(row.original.remaining), unit: row.original.unit })}</span>
              {num(row.original.shortage) > 0 && <span className="text-danger-text"> · {t('plan.short', { quantity: qty(row.original.shortage), unit: row.original.unit })}</span>}
            </span>
          </div>
        ),
      },
      {
        id: 'remaining', header: t('cols.remaining'), meta: { align: 'right', hideBelow: 'sm' },
        cell: ({ row }) => (
          <div className="text-right">
            <span className="num block font-medium">{qty(row.original.remaining)} {row.original.unit}</span>
            {row.original.partial && (
              <span className="block text-xs text-muted-foreground">{t('plan.partialOf', { delivered: qty(row.original.delivered), quantity: qty(row.original.quantity) })}</span>
            )}
          </div>
        ),
      },
      {
        id: 'stock', header: t('cols.stock'), meta: { align: 'right', hideBelow: 'sm' },
        cell: ({ row }) => {
          const r = row.original;
          if (r.onHand === null || r.onHand === undefined) return <span className="text-xs text-muted-foreground">{t('plan.noStockItem')}</span>;
          const short = num(r.shortage) > 0;
          return (
            <div className="text-right">
              <span className={cn('block text-sm font-medium', short ? 'text-danger-text' : 'text-success-text')}>
                {short ? t('plan.short', { quantity: qty(r.shortage), unit: r.unit }) : t('plan.enough')}
              </span>
              <span className="block text-xs text-muted-foreground">{t('plan.onHand', { quantity: qty(r.onHand), unit: r.unit })}</span>
            </div>
          );
        },
      },
    ],
    [t, onOpenOrder],
  );

  const toggle = (status: string) => list.setFilter('status', list.filters.status === status ? '' : status);

  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">{t('plan.hint')}</p>
      <div role="group" aria-label={t('plan.summaryLabel')} className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
        {CARDS.map((c) => (
          <button key={c.key} type="button" aria-pressed={list.filters.status === c.status} onClick={() => toggle(c.status)}
            className={cn('rounded-md border border-border p-3 text-left transition-colors hover:bg-muted/50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring',
              list.filters.status === c.status && 'border-primary bg-primary-subtle/40')}>
            <span className="block text-xs text-muted-foreground">{t(`plan.cards.${c.key}`)}</span>
            <span className={cn('num block text-lg font-semibold', c.tone)}>{summary?.[c.key].rows ?? 0}</span>
            <span className="block text-xs text-muted-foreground">{t('plan.orders', { count: summary?.[c.key].orders ?? 0 })}</span>
          </button>
        ))}
        <button type="button" aria-pressed={list.filters.status === 'Short'} onClick={() => toggle('Short')}
          className={cn('rounded-md border border-border p-3 text-left transition-colors hover:bg-muted/50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring',
            list.filters.status === 'Short' && 'border-primary bg-primary-subtle/40')}>
          <span className="block text-xs text-muted-foreground">{t('plan.cards.short')}</span>
          <span className={cn('num block text-lg font-semibold', (summary?.short.rows ?? 0) > 0 && 'text-danger-text')}>{summary?.short.rows ?? 0}</span>
          <span className="block text-xs text-muted-foreground">{t('plan.cards.shortHint')}</span>
        </button>
      </div>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('plan.searchPlaceholder')}
        status={{ key: 'status', label: t('cols.status'), allLabel: t('plan.allOpen'),
          options: (['Overdue', 'DueToday', 'Soon', 'Upcoming', 'Unscheduled', 'Short'] as const).map((v) => ({ value: v, label: t(`plan.filter.${v}`) })) }}
        dateRange={{ startKey: 'from', endKey: 'to', label: t('cols.plannedDate') }}>
        <ComboboxFilter label={t('cols.customer')} allLabel={t('plan.allCustomers')} searchPlaceholder={t('plan.customerSearch')}
          value={list.filters.partyId} onChange={(v) => list.setFilter('partyId', v)} {...partyPicker.pickerProps} className="w-full sm:w-60" />
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('plan.tableLabel')}
        itemLabel={t('plan.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.key}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onOpenOrder(r.salesOrderId)}
        empty={{ title: t('plan.empty.title'), description: t('plan.empty.description') }}
      />
    </div>
  );
}
