/**
 * Biaya & pendapatan proyek: baris jurnal bertanda proyek (filter aktivitas/jenis, total biaya & pendapatan), pilih baris
 * untuk ubah aktivitas/kategori atau lepas tanda, dan "Tandai baris jurnal" untuk menambahkan baris yang belum bertanda.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Link2, Plus, Unlink } from 'lucide-react';
import api from '@/lib/api';
import { formatDate, formatRupiah } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { ConfirmDialog, DataTable, FilterBar, listTableProps } from '@/components/shared';
import { ComboboxFilter } from '@/components/shared/combobox-filter';
import { AssignLinesDialog, RetagDialog, useUntag } from './TagDialogs';
import { PRJ_BASE, PRJ_KEY, type LedgerLine, type LedgerResponse, type ProjectDetail } from './common';

const FILTERS = ['activityId', 'rootType'] as const;

export default function CostsTab({ project: p, canEdit }: { project: ProjectDetail; canEdit: boolean }) {
  const { t } = useTranslation('project');
  const list = useListState({ filters: FILTERS });
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [assigning, setAssigning] = useState(false);
  const [retag, setRetag] = useState(false);
  const [untag, setUntag] = useState(false);
  const taggable = canEdit && !['Closed', 'Cancelled'].includes(p.status);
  const query = useQuery({
    queryKey: [PRJ_KEY, 'lines', p.id, list.params],
    queryFn: async () => (await api.get<LedgerResponse>(`${PRJ_BASE}/lines`, { params: { ...list.params, projectId: p.id, status: 'all' } })).data,
    placeholderData: keepPreviousData,
  });
  const rows = query.data?.data ?? [];
  const clear = () => setSelected(new Set());
  const untagger = useUntag(p, clear);
  const toggle = (id: string, on: boolean) => setSelected((prev) => {
    const next = new Set(prev);
    if (on) next.add(id); else next.delete(id);
    return next;
  });
  const columns = useMemo<ColumnDef<LedgerLine>[]>(() => [
    ...(taggable ? [{
      id: 'select',
      header: () => (
        <Checkbox aria-label={t('tag.selectAll')} checked={rows.length > 0 && rows.every((r) => selected.has(r.id))}
          onCheckedChange={(c) => setSelected(c === true ? new Set(rows.map((r) => r.id)) : new Set())} />
      ),
      cell: ({ row }: { row: { original: LedgerLine } }) => (
        <Checkbox aria-label={t('tag.selectLine', { entry: row.original.entryNumber, account: row.original.accountName })}
          checked={selected.has(row.original.id)} onCheckedChange={(c) => toggle(row.original.id, c === true)} />
      ),
    } as ColumnDef<LedgerLine>] : []),
    {
      id: 'journal', header: t('costs.journal'),
      cell: ({ row }) => (
        <div className="min-w-0">
          <span className="block font-mono text-xs">{row.original.entryNumber}</span>
          <span className="block text-xs text-muted-foreground">{formatDate(row.original.date)}</span>
          <span className="block max-w-72 truncate text-xs text-muted-foreground md:hidden">{row.original.accountName}</span>
        </div>
      ),
    },
    {
      id: 'account', header: t('costs.account'), meta: { hideBelow: 'md' },
      cell: ({ row }) => (
        <div className="min-w-0 text-sm">
          <span className="block">{row.original.accountNumber} · {row.original.accountName}</span>
          <span className="block max-w-80 truncate text-xs text-muted-foreground" title={row.original.description || row.original.narration || ''}>
            {row.original.description || row.original.narration || '—'}
          </span>
        </div>
      ),
    },
    {
      id: 'activity', header: t('costs.activity'), meta: { hideBelow: 'sm' },
      cell: ({ row }) => (
        <div className="text-sm">
          <span className="block">{row.original.activityCode ? `${row.original.activityCode}. ${row.original.activityName}` : t('tag.noActivity')}</span>
          <span className="block text-xs text-muted-foreground">
            {row.original.rootType === 'REVENUE' ? t('costs.revenue') : row.original.category ? t(`category.${row.original.category}`) : '—'}
            {row.original.source && ` · ${t(`source.${row.original.source}`)}`}
          </span>
        </div>
      ),
    },
    {
      id: 'amount', header: t('costs.amount'), meta: { align: 'right' },
      cell: ({ row }) => (
        <span className="num text-sm">
          {formatRupiah(row.original.amount)}
          <span className="block text-xs text-muted-foreground">{row.original.rootType === 'REVENUE' ? t('costs.revenue') : t('costs.cost')}</span>
        </span>
      ),
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
  ], [t, taggable, rows, selected]);
  const selectedRows = rows.filter((r) => selected.has(r.id));

  return (
    <div className="space-y-3">
      <div className="grid grid-cols-2 gap-3 sm:max-w-md">
        <div className="rounded-md border border-border p-3">
          <span className="block text-xs text-muted-foreground">{t('costs.totalCost')}</span>
          <span className="num block text-lg font-semibold">{formatRupiah(query.data?.totalCost ?? 0)}</span>
        </div>
        <div className="rounded-md border border-border p-3">
          <span className="block text-xs text-muted-foreground">{t('costs.totalRevenue')}</span>
          <span className="num block text-lg font-semibold">{formatRupiah(query.data?.totalRevenue ?? 0)}</span>
        </div>
      </div>
      <p className="text-sm text-muted-foreground">{t('costs.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('costs.searchPlaceholder')}
        actions={taggable ? <Button onClick={() => setAssigning(true)}><Plus aria-hidden />{t('costs.assign')}</Button> : undefined}>
        <ComboboxFilter label={t('costs.activity')} allLabel={t('costs.allActivities')} value={list.filters.activityId ?? ''}
          onChange={(v) => list.setFilter('activityId', v)}
          options={[{ value: 'none', label: t('tag.noActivity') }, ...p.activities.map((a) => ({ value: a.id, label: `${a.code}. ${a.name}` }))]} />
        <ComboboxFilter label={t('tag.type')} allLabel={t('tag.allTypes')} value={list.filters.rootType ?? ''} onChange={(v) => list.setFilter('rootType', v)}
          options={[{ value: 'EXPENSE', label: t('costs.cost') }, { value: 'REVENUE', label: t('costs.revenue') }]} />
      </FilterBar>
      {selected.size > 0 && (
        <div role="region" aria-label={t('costs.selection')} className="flex flex-wrap items-center gap-2 rounded-md bg-primary-subtle/40 px-3 py-2 text-sm">
          <span className="mr-auto">{t('tag.selected', { count: selected.size })}</span>
          <Button size="sm" variant="outline" onClick={() => setRetag(true)}><Link2 aria-hidden />{t('costs.retag')}</Button>
          <Button size="sm" variant="outline" className="text-danger-text" onClick={() => setUntag(true)}><Unlink aria-hidden />{t('costs.untag')}</Button>
          <Button size="sm" variant="ghost" onClick={clear}>{t('costs.clearSelection')}</Button>
        </div>
      )}
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('costs.tableLabel')}
        itemLabel={t('costs.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        empty={{ title: t('costs.empty.title'), description: t('costs.empty.description') }}
      />
      {assigning && <AssignLinesDialog project={p} onClose={() => setAssigning(false)} />}
      {retag && <RetagDialog project={p} lineIds={[...selected]} hasCost={selectedRows.some((r) => r.rootType !== 'REVENUE')}
        onClose={() => { setRetag(false); clear(); }} />}
      <ConfirmDialog open={untag} onOpenChange={setUntag} tone="danger" title={t('costs.untagTitle', { count: selected.size })}
        description={t('costs.untagDescription')} confirmLabel={t('costs.untag')} loading={untagger.pending}
        onConfirm={() => untagger.run([...selected])} />
    </div>
  );
}
