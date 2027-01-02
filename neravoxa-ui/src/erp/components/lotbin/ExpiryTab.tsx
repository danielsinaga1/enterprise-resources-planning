/** Lot bersaldo yang sudah lewat atau akan kedaluwarsa dalam N hari, beserta lokasinya. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Download } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { exportToExcel } from '@/lib/exportExcel';
import { todayIso } from '@/lib/dates';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { DataTable, Field, StatCard, StatusBadge } from '@/components/shared';
import { LB_BASE, daysLabel, expiryTone, num, qty, useDebounced, useLbSettings, type ExpiryRow } from './common';

interface ExpiryResult {
  days: number;
  data: ExpiryRow[];
  expired: number;
  expiring: number;
}

export default function ExpiryTab({ onTrace }: { onTrace: (lotId: string) => void }) {
  const { t } = useTranslation('lotbin');
  const { data: settings } = useLbSettings();
  const warn = settings?.expiryWarningDays ?? 30;
  const [daysInput, setDaysInput] = useState('');
  const typed = useDebounced(daysInput);
  const days = typed !== '' && Number(typed) >= 0 ? Math.min(3650, Math.trunc(Number(typed))) : warn;
  const query = useQuery({
    queryKey: ['lotbin', 'expiry', days],
    queryFn: async () => (await api.get<ExpiryResult>(`${LB_BASE}/expiry`, { params: { days } })).data,
    placeholderData: keepPreviousData,
  });
  const rows = query.data?.data ?? [];

  const columns = useMemo<ColumnDef<ExpiryRow>[]>(
    () => [
      {
        id: 'lot',
        header: t('expiry.cols.lot'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="font-medium">{row.original.lotNumber}</p>
            <p className="truncate text-xs text-muted-foreground">{row.original.itemName} · {row.original.itemCode}</p>
          </div>
        ),
      },
      {
        id: 'expiry',
        header: t('expiry.cols.expiryDate'),
        cell: ({ row }) => (
          <span className="inline-flex flex-wrap items-center gap-1.5">
            <span className="num whitespace-nowrap">{formatDate(row.original.expiryDate)}</span>
            <StatusBadge status="expiry" tone={expiryTone(row.original.daysLeft, warn)} label={daysLabel(t, row.original.daysLeft)} />
          </span>
        ),
      },
      { id: 'locations', header: t('expiry.cols.locations'), meta: { hideBelow: 'md' },
        cell: ({ row }) => <span className="block max-w-80 truncate text-muted-foreground">{row.original.locations ?? '—'}</span> },
      { id: 'qty', header: t('expiry.cols.quantity'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num font-medium">{qty(row.original.quantity)} {row.original.unit}</span> },
    ],
    [t, warn],
  );

  const exportExcel = () => {
    void exportToExcel(rows.map((r) => ({
      [t('expiry.cols.lot')]: r.lotNumber,
      [t('stock.cols.itemCode')]: r.itemCode,
      [t('stock.cols.item')]: r.itemName,
      [t('expiry.cols.expiryDate')]: r.expiryDate,
      [t('stock.cols.daysLeft')]: r.daysLeft,
      [t('expiry.cols.quantity')]: num(r.quantity),
      [t('stock.cols.unit')]: r.unit,
      [t('expiry.cols.locations')]: r.locations ?? '',
    })), `Lot-Kedaluwarsa_${todayIso()}`);
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('expiry.within')} hint={t('expiry.withinHint', { days: warn })} className="w-56">
          <NumberInput min={0} max={3650} step={1} value={daysInput} placeholder={String(warn)} onChange={(e) => setDaysInput(e.target.value)} />
        </Field>
        <Button className="ml-auto" variant="outline" onClick={exportExcel} disabled={rows.length === 0}><Download aria-hidden />{t('common.exportExcel')}</Button>
      </div>
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <StatCard label={t('expiry.cards.expired')} loading={query.isLoading} value={query.data ? String(query.data.expired) : '—'} />
        <StatCard label={t('expiry.cards.expiring', { days })} loading={query.isLoading} value={query.data ? String(query.data.expiring) : '—'} />
      </section>
      <DataTable
        label={t('expiry.tableLabel')}
        columns={columns}
        data={rows}
        getRowId={(r) => r.lotId}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onTrace(r.lotId)}
        rowClassName={(r) => (r.daysLeft < 0 ? 'bg-danger-subtle/40' : undefined)}
        pageSize={50}
        empty={{ title: t('expiry.empty', { days }) }}
      />
    </div>
  );
}
