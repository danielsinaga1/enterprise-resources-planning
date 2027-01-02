/**
 * Tab Kondisi mesin di halaman Pemeliharaan: ringkasan (alarm, waspada, normal, belum dibaca, terlambat dibaca), daftar
 * titik pemantauan dengan nilai terakhir & tren, form titik, dan detail titik. Parameter URL: ?point=<id> membuka detail,
 * ?newPoint=1 membuka form titik baru.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime, formatNumber } from '@/lib/format';
import { useSearchParams } from '@/lib/router';
import { useListState } from '@/hooks/useListState';
import { ComboboxFilter, DataTable, DocumentLink, FilterBar, StatusBadge, listTableProps } from '@/components/shared';
import { assetOptions, useGaAssetOptions } from '../maintenance/queries';
import PointDialog from './PointDialog';
import PointFormDialog from './PointFormDialog';
import Sparkline from './Sparkline';
import { CM_BASE, CM_KEY, READING_TONE, toNum, type ConditionPoint, type PointDetail, type PointListResponse } from './common';

export const CONDITION_FILTER_KEYS = ['status', 'assetId'] as const;
export const CONDITION_PARAMS = ['point', 'newPoint'] as const;

const CARDS = [
  { key: 'alarm', status: 'Alarm', tone: 'text-danger-text' },
  { key: 'warning', status: 'Warning', tone: 'text-warning-text' },
  { key: 'normal', status: 'Normal', tone: 'text-success-text' },
  { key: 'noReading', status: 'NoReading', tone: '' },
  { key: 'overdue', status: 'Overdue', tone: 'text-danger-text' },
] as const;

export function ConditionTab({ canEdit, onOpenWorkOrder }: { canEdit: boolean; onOpenWorkOrder: (woId: string) => void }) {
  const { t } = useTranslation('condition');
  const list = useListState({ filters: CONDITION_FILTER_KEYS });
  const [searchParams, setSearchParams] = useSearchParams();
  const [editing, setEditing] = useState<PointDetail | null>(null);
  const { data: assets } = useGaAssetOptions();
  const openId = searchParams.get('point');
  const creating = searchParams.get('newPoint') === '1';
  const query = useQuery({
    queryKey: [CM_KEY, 'list', list.params],
    queryFn: async () => (await api.get<PointListResponse>(`${CM_BASE}/points`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const setParam = (key: string, value: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (value) next.set(key, value);
    else next.delete(key);
    return next;
  });
  const summary = query.data?.summary;
  const fmt = (v: unknown) => (toNum(v as string) === null ? '—' : formatNumber(toNum(v as string), { maxDecimals: 4 }));
  const columns = useMemo<ColumnDef<ConditionPoint>[]>(
    () => [
      {
        id: 'point', header: t('cols.point'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start">
            <DocumentLink onClick={() => setParam('point', row.original.id)}>{row.original.name}</DocumentLink>
            <span className="text-xs text-muted-foreground">{row.original.assetCode} · {row.original.assetName}</span>
            <span className="text-xs text-muted-foreground">{t(`parameter.${row.original.parameter}`)}{row.original.isActive ? '' : ` · ${t('point.inactive')}`}</span>
          </div>
        ),
      },
      {
        id: 'last', header: t('cols.last'),
        cell: ({ row }) => {
          const r = row.original;
          if (!r.lastStatus) return <span className="text-sm text-muted-foreground">{t('cols.noReading')}</span>;
          return (
            <div className="flex flex-col items-start gap-1">
              <span className="text-sm font-medium">{fmt(r.lastValue)} {r.unit}</span>
              <StatusBadge status={r.lastStatus} label={t(`status.${r.lastStatus}`)} tone={READING_TONE[r.lastStatus]} />
              <span className="text-xs text-muted-foreground">{formatDateTime(r.lastAt)}</span>
            </div>
          );
        },
      },
      {
        id: 'trend', header: t('cols.trend'), meta: { hideBelow: 'md' },
        cell: ({ row }) => <Sparkline points={row.original.trend ?? []} />,
      },
      {
        id: 'limits', header: t('cols.limits'), meta: { hideBelow: 'lg' },
        cell: ({ row }) => {
          const r = row.original;
          return (
            <div className="text-xs text-muted-foreground">
              {(toNum(r.warningLow) !== null || toNum(r.warningHigh) !== null) && (
                <span className="block">{t('cols.warningRange', { low: fmt(r.warningLow), high: fmt(r.warningHigh) })}</span>
              )}
              {(toNum(r.alarmLow) !== null || toNum(r.alarmHigh) !== null) && (
                <span className="block">{t('cols.alarmRange', { low: fmt(r.alarmLow), high: fmt(r.alarmHigh) })}</span>
              )}
            </div>
          );
        },
      },
      {
        id: 'due', header: t('cols.nextDue'), meta: { hideBelow: 'sm' },
        cell: ({ row }) => {
          const r = row.original;
          if (!r.intervalDays) return <span className="text-xs text-muted-foreground">{t('point.noInterval')}</span>;
          return (
            <div className={cn('text-sm', r.overdue && 'font-medium text-danger-text')}>
              <span className="block">{r.nextDue ? formatDate(r.nextDue) : t('point.readNow')}</span>
              <span className="block text-xs text-muted-foreground">{r.overdue ? t('point.overdue') : t('cols.every', { count: r.intervalDays })}</span>
            </div>
          );
        },
      },
      {
        id: 'wo', header: t('cols.workOrder'), meta: { hideBelow: 'sm' },
        cell: ({ row }) => (row.original.openWorkOrder ? (
          <DocumentLink onClick={() => onOpenWorkOrder(row.original.openWorkOrder!.id)}>{row.original.openWorkOrder.code}</DocumentLink>
        ) : <span className="text-muted-foreground">—</span>),
      },
    ],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [t, onOpenWorkOrder],
  );

  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">{t('tab.hint')}</p>
      <div role="group" aria-label={t('tab.summaryLabel')} className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5">
        {CARDS.map((c) => (
          <button key={c.key} type="button" aria-pressed={list.filters.status === c.status}
            onClick={() => list.setFilter('status', list.filters.status === c.status ? '' : c.status)}
            className={cn('rounded-md border border-border p-3 text-left transition-colors hover:bg-muted/50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring',
              list.filters.status === c.status && 'border-primary bg-primary-subtle/40')}>
            <span className="block text-xs text-muted-foreground">{t(`tab.cards.${c.key}`)}</span>
            <span className={cn('num block text-lg font-semibold', (summary?.[c.key] ?? 0) > 0 && c.tone)}>{summary?.[c.key] ?? 0}</span>
          </button>
        ))}
      </div>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('tab.searchPlaceholder')}
        status={{ key: 'status', label: t('cols.status'), allLabel: t('tab.allStatus'),
          options: (['Alarm', 'Warning', 'Normal', 'NoReading', 'Overdue', 'Inactive'] as const).map((v) => ({ value: v, label: t(`tab.filter.${v}`) })) }}>
        <ComboboxFilter label={t('cols.asset')} allLabel={t('tab.allAssets')} value={list.filters.assetId}
          options={assetOptions(assets)} onChange={(v) => list.setFilter('assetId', v)} className="w-full sm:w-64" />
      </FilterBar>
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
        onRowClick={(r) => setParam('point', r.id)}
        empty={{ title: t('tab.empty.title'), description: t('tab.empty.description') }}
      />
      {openId && !editing && (
        <PointDialog id={openId} canEdit={canEdit} onEdit={(p) => setEditing(p)} onOpenWorkOrder={onOpenWorkOrder} onClose={() => setParam('point', null)} />
      )}
      {(editing || creating) && (
        <PointFormDialog point={editing} onClose={() => { setEditing(null); setParam('newPoint', null); }}
          onSaved={(id) => {
            setEditing(null);
            setSearchParams((prev) => {
              const next = new URLSearchParams(prev);
              next.delete('newPoint');
              next.set('point', id);
              return next;
            });
          }} />
      )}
    </div>
  );
}
