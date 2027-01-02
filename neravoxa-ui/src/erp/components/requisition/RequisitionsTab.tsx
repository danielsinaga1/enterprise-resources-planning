/** Daftar SPP (semua / milik saya) dengan status persetujuan dan pemenuhan PO. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { FilePlus2 } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { useTableDensity } from '@/hooks/useTableDensity';
import { Button } from '@/components/ui/button';
import { Switch } from '@/components/ui/switch';
import { DataTable, DocumentLink, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import RequisitionModal from './RequisitionModal';
import RequisitionDetail from './RequisitionDetail';
import { PR_BASE, PR_STATUSES, STATUS_TONE, money, type RequisitionRow } from './common';

const FILTER_KEYS = ['status', 'mine', 'startDate', 'endDate'] as const;

export default function RequisitionsTab({ canEdit, canOrder, openId, onOpen, onOpenRfq }: {
  canEdit: boolean;
  canOrder: boolean;
  openId: string | null;
  onOpen: (id: string | null) => void;
  onOpenRfq: (id: string) => void;
}) {
  const { t } = useTranslation('requisition');
  const list = useListState({ filters: FILTER_KEYS });
  const [density, setDensity] = useTableDensity();
  const [creating, setCreating] = useState(false);
  const query = useQuery({
    queryKey: ['requisition', 'list', list.params],
    queryFn: async () => (await api.get<Paginated<RequisitionRow>>(PR_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });

  const columns = useMemo<ColumnDef<RequisitionRow>[]>(
    () => [
      {
        id: 'number',
        header: t('list.columns.number'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.prNumber}</DocumentLink>
            <span className="max-w-64 truncate text-xs text-muted-foreground">{row.original.purpose ?? row.original.department ?? ''}</span>
          </div>
        ),
      },
      { id: 'date', header: t('list.columns.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.date) },
      { id: 'requester', header: t('list.columns.requester'), meta: { hideBelow: 'sm' }, cell: ({ row }) => row.original.requesterName },
      { id: 'total', header: t('list.columns.total'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{money(row.original.totalEstimated)}</span> },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => {
          const r = row.original;
          return (
            <span className="inline-flex flex-wrap items-center gap-1.5">
              <StatusBadge status={r.status} label={t(`status.${r.status}`)} tone={STATUS_TONE[r.status]} />
              {r.status === 'PendingApproval' && r.pendingPosition && <span className="text-xs text-muted-foreground">L{r.currentLevel} · {r.pendingPosition}</span>}
              {(r.status === 'Approved' || r.status === 'Closed') && r.fulfillment !== 'None' && (
                <StatusBadge status={r.fulfillment} label={t(`fulfillment.${r.fulfillment}`)} tone={r.fulfillment === 'Full' ? 'success' : 'info'} />
              )}
            </span>
          );
        },
      },
    ],
    [t, onOpen],
  );

  return (
    <div className="space-y-3">
      <FilterBar
        list={list}
        searchLabel={t('common.search')}
        searchPlaceholder={t('list.searchPlaceholder')}
        status={{ options: PR_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) })) }}
        dateRange={{ label: t('list.dateRange') }}
        actions={canEdit ? <Button onClick={() => setCreating(true)}><FilePlus2 aria-hidden />{t('list.create')}</Button> : undefined}
      >
        <label className="flex items-center gap-2 text-sm">
          <Switch checked={list.filters.mine === 'true'} onCheckedChange={(v: boolean) => list.setFilter('mine', v ? 'true' : '')} />
          {t('list.mine')}
        </label>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('list.tableLabel')}
        itemLabel={t('list.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)}
        rowClassName={(r) => (r.status === 'Cancelled' || r.status === 'Rejected' ? 'text-muted-foreground' : undefined)}
        density={density}
        onDensityChange={setDensity}
        empty={{
          title: t('list.empty.title'),
          description: t('list.empty.description'),
          action: canEdit ? <Button size="sm" onClick={() => setCreating(true)}><FilePlus2 aria-hidden />{t('list.create')}</Button> : undefined,
        }}
      />
      {creating && <RequisitionModal pr={null} onClose={() => setCreating(false)} onSaved={(d) => { setCreating(false); onOpen(d.id); }} />}
      {openId && <RequisitionDetail id={openId} canEdit={canEdit} canOrder={canOrder} onClose={() => onOpen(null)} onOpenRfq={onOpenRfq} />}
    </div>
  );
}
