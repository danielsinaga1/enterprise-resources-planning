/** Daftar SPK dengan progres hasil, status & keterlambatan; filter status/tanggal/terlambat. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { FilePlus2 } from 'lucide-react';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { useTableDensity } from '@/hooks/useTableDensity';
import { Button } from '@/components/ui/button';
import { Switch } from '@/components/ui/switch';
import { DataTable, DocumentLink, FilterBar, StatusBadge, listTableProps } from '@/components/shared';
import OrderModal from './OrderModal';
import OrderDetail from './OrderDetail';
import { ORDER_STATUSES, SPK_BASE, STATUS_TONE, num, qty, type OrderListResult, type OrderRow } from './common';

const FILTER_KEYS = ['status', 'startDate', 'endDate', 'late'] as const;

export default function OrdersTab({ canEdit, canRequisition, openId, onOpen }: {
  canEdit: boolean;
  canRequisition: boolean;
  openId: string | null;
  onOpen: (id: string | null) => void;
}) {
  const { t } = useTranslation('manufacturing');
  const list = useListState({ filters: FILTER_KEYS });
  const [density, setDensity] = useTableDensity();
  const [creating, setCreating] = useState(false);
  const query = useQuery({
    queryKey: ['manufacturing', 'orders', list.params],
    queryFn: async () => (await api.get<OrderListResult>(SPK_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const counts = query.data?.counts;

  const columns = useMemo<ColumnDef<OrderRow>[]>(
    () => [
      {
        id: 'number',
        header: t('order.cols.number'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.orderNumber}</DocumentLink>
            <span className="max-w-64 truncate text-xs text-muted-foreground">{row.original.itemName}</span>
          </div>
        ),
      },
      {
        id: 'schedule',
        header: t('order.cols.schedule'),
        meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => {
          const r = row.original;
          if (!r.plannedStart && !r.plannedEnd) return formatDate(r.date);
          return `${r.plannedStart ? formatDate(r.plannedStart) : '…'} – ${r.plannedEnd ? formatDate(r.plannedEnd) : '…'}`;
        },
      },
      { id: 'warehouse', header: t('order.cols.warehouse'), meta: { hideBelow: 'lg' }, cell: ({ row }) => row.original.warehouseName ?? '—' },
      {
        id: 'progress',
        header: t('order.cols.progress'),
        meta: { headerClassName: 'w-48' },
        cell: ({ row }) => {
          const r = row.original;
          const pct = Math.min(100, num(r.progressPct));
          return (
            <div className="min-w-32">
              <p className="num text-xs">{qty(r.producedQty)} / {qty(r.plannedQty)} {r.unit}</p>
              <div className="mt-1 h-1.5 overflow-hidden rounded-full bg-muted" aria-hidden>
                <div className={cn('h-full rounded-full', pct >= 100 ? 'bg-success' : 'bg-primary')} style={{ width: `${pct}%` }} />
              </div>
            </div>
          );
        },
      },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => (
          <span className="inline-flex flex-wrap items-center gap-1.5">
            <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />
            {row.original.isLate && <StatusBadge status="late" label={t('order.late')} tone="warning" />}
          </span>
        ),
      },
    ],
    [t, onOpen],
  );

  return (
    <div className="space-y-3">
      {counts && (counts.Released + counts.InProgress + counts.late > 0) && (
        <p className="text-sm text-muted-foreground">
          {t('order.countsSummary', { released: counts.Released, running: counts.InProgress, draft: counts.Draft })}
          {counts.late > 0 && <span className="text-warning-text"> · {t('order.lateCount', { count: counts.late })}</span>}
        </p>
      )}
      <FilterBar
        list={list}
        searchLabel={t('common.search')}
        searchPlaceholder={t('order.searchPlaceholder')}
        status={{ options: ORDER_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) })) }}
        dateRange={{ label: t('order.dateRange') }}
        actions={canEdit ? <Button onClick={() => setCreating(true)}><FilePlus2 aria-hidden />{t('order.create')}</Button> : undefined}
      >
        <label className="flex items-center gap-2 text-sm">
          <Switch checked={list.filters.late === 'true'} onCheckedChange={(v: boolean) => list.setFilter('late', v ? 'true' : '')} />
          {t('order.lateOnly')}
        </label>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('order.tableLabel')}
        itemLabel={t('order.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)}
        rowClassName={(r) => (r.status === 'Cancelled' ? 'text-muted-foreground' : undefined)}
        density={density}
        onDensityChange={setDensity}
        empty={{
          title: t('order.empty.title'),
          description: t('order.empty.description'),
          action: canEdit ? <Button size="sm" onClick={() => setCreating(true)}><FilePlus2 aria-hidden />{t('order.create')}</Button> : undefined,
        }}
      />
      {creating && <OrderModal order={null} onClose={() => setCreating(false)} onSaved={(d) => { setCreating(false); onOpen(d.id); }} />}
      {openId && <OrderDetail id={openId} canEdit={canEdit} canRequisition={canRequisition} onClose={() => onOpen(null)} />}
    </div>
  );
}
