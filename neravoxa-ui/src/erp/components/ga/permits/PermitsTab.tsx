/**
 * Tab Izin kerja di halaman Pemeliharaan: ringkasan (aktif, kedaluwarsa, ditangguhkan, draft, diserahkan kembali, isolasi
 * terpasang), daftar izin, form Draft, dan detail. Parameter URL: ?permit=<id> membuka detail, ?newPermit=new|<woId>
 * membuka form izin baru (opsional untuk work order tertentu).
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Lock } from 'lucide-react';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDateTime } from '@/lib/format';
import { useSearchParams } from '@/lib/router';
import { useListState } from '@/hooks/useListState';
import { DataTable, DocumentLink, FilterBar, StatusBadge, listTableProps } from '@/components/shared';
import PermitFormDialog from './PermitFormDialog';
import PermitDetailDialog from './PermitDetailDialog';
import { PTW_BASE, PTW_KEY, STATUS_TONE, type PermitDetail, type PermitListResponse, type PermitRow } from './common';

export const PERMIT_FILTER_KEYS = ['status'] as const;
export const PERMIT_PARAMS = ['permit', 'newPermit'] as const;

const CARDS = [
  { key: 'active', status: 'Issued', tone: 'text-success-text' },
  { key: 'expired', status: 'Expired', tone: 'text-danger-text' },
  { key: 'suspended', status: 'Suspended', tone: 'text-warning-text' },
  { key: 'draft', status: 'Draft', tone: '' },
  { key: 'handedBack', status: 'HandedBack', tone: 'text-info-text' },
] as const;

export function PermitsTab({ canEdit, canIssue, onOpenWorkOrder }: { canEdit: boolean; canIssue: boolean; onOpenWorkOrder: (woId: string) => void }) {
  const { t } = useTranslation('permit');
  const list = useListState({ filters: PERMIT_FILTER_KEYS });
  const [searchParams, setSearchParams] = useSearchParams();
  const [editing, setEditing] = useState<PermitDetail | null>(null);
  const openId = searchParams.get('permit');
  const newFor = searchParams.get('newPermit');
  const query = useQuery({
    queryKey: [PTW_KEY, 'list', list.params],
    queryFn: async () => (await api.get<PermitListResponse>(PTW_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const setParam = (key: string, value: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (value) next.set(key, value);
    else next.delete(key);
    return next;
  });
  const summary = query.data?.summary;
  const columns = useMemo<ColumnDef<PermitRow>[]>(
    () => [
      {
        id: 'number', header: t('cols.permit'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start">
            <DocumentLink onClick={() => setParam('permit', row.original.id)}>{row.original.permitNumber}</DocumentLink>
            <span className="text-sm">{row.original.title}</span>
            <span className="text-xs text-muted-foreground">
              {[row.original.assetCode ? `${row.original.assetCode} · ${row.original.assetName}` : null, row.original.location].filter(Boolean).join(' · ')}
            </span>
          </div>
        ),
      },
      {
        id: 'types', header: t('cols.workTypes'), meta: { hideBelow: 'lg' },
        cell: ({ row }) => <span className="text-sm">{row.original.workTypes.map((wt) => t(`workType.${wt}`)).join(', ')}</span>,
      },
      {
        id: 'validity', header: t('cols.validity'), meta: { hideBelow: 'md' },
        cell: ({ row }) => (
          <div className={cn('text-sm', row.original.expired && 'text-danger-text')}>
            <span className="block">{formatDateTime(row.original.validFrom)}</span>
            <span className="block">{formatDateTime(row.original.validTo)}</span>
          </div>
        ),
      },
      {
        id: 'receiver', header: t('cols.receiver'), meta: { hideBelow: 'lg' },
        cell: ({ row }) => (
          <div className="text-sm">
            <span className="block">{row.original.receiverName}</span>
            {row.original.workOrderCode && <span className="block font-mono text-xs text-muted-foreground">{row.original.workOrderCode}</span>}
          </div>
        ),
      },
      {
        id: 'isolations', header: t('cols.isolations'), meta: { align: 'right', hideBelow: 'sm' },
        cell: ({ row }) => (row.original.isolationCount === 0 ? <span className="text-muted-foreground">—</span> : (
          <span className={cn('inline-flex items-center gap-1 text-sm', row.original.isolationsInPlace > 0 && 'font-medium')}>
            {row.original.isolationsInPlace > 0 && <Lock className="size-3.5" aria-hidden />}
            {t('cols.isolationCount', { inPlace: row.original.isolationsInPlace, total: row.original.isolationCount })}
          </span>
        )),
      },
      {
        id: 'status', header: t('cols.status'),
        cell: ({ row }) => (
          <div className="flex flex-col items-start gap-1">
            <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />
            {row.original.expired && <StatusBadge status="Expired" label={t('status.Expired')} tone="danger" />}
          </div>
        ),
      },
    ],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [t],
  );

  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">{t('tab.hint')}</p>
      <div role="group" aria-label={t('tab.summaryLabel')} className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
        {CARDS.map((c) => (
          <button key={c.key} type="button" aria-pressed={list.filters.status === c.status}
            onClick={() => list.setFilter('status', list.filters.status === c.status ? '' : c.status)}
            className={cn('rounded-md border border-border p-3 text-left transition-colors hover:bg-muted/50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring',
              list.filters.status === c.status && 'border-primary bg-primary-subtle/40')}>
            <span className="block text-xs text-muted-foreground">{t(`tab.cards.${c.key}`)}</span>
            <span className={cn('num block text-lg font-semibold', (summary?.[c.key] ?? 0) > 0 && c.tone)}>{summary?.[c.key] ?? 0}</span>
          </button>
        ))}
        <div className="rounded-md border border-border p-3">
          <span className="block text-xs text-muted-foreground">{t('tab.cards.isolationsInPlace')}</span>
          <span className="num block text-lg font-semibold">{summary?.isolationsInPlace ?? 0}</span>
        </div>
      </div>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('tab.searchPlaceholder')}
        status={{ key: 'status', label: t('cols.status'), allLabel: t('tab.allStatus'),
          options: (['Open', 'Draft', 'Issued', 'Expired', 'Suspended', 'HandedBack', 'Closed', 'Cancelled'] as const).map((v) => ({ value: v, label: t(`status.${v}`) })) }} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('tab.tableLabel')}
        itemLabel={t('tab.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setParam('permit', r.id)}
        empty={{ title: t('tab.empty.title'), description: t('tab.empty.description') }}
      />
      {openId && !editing && (
        <PermitDetailDialog id={openId} canEdit={canEdit} canIssue={canIssue} onEdit={(p) => setEditing(p)}
          onOpenWorkOrder={onOpenWorkOrder} onClose={() => setParam('permit', null)} />
      )}
      {(editing || newFor) && (
        <PermitFormDialog permit={editing} workOrderId={newFor && newFor !== 'new' ? newFor : null}
          onClose={() => { setEditing(null); setParam('newPermit', null); }}
          onSaved={(id) => {
            setEditing(null);
            setSearchParams((prev) => {
              const next = new URLSearchParams(prev);
              next.delete('newPermit');
              next.set('permit', id);
              return next;
            });
          }} />
      )}
    </div>
  );
}
