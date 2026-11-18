/**
 * Hitung Siklus (/cycle-counts); tab di ?tab= (due | sheets | classes | settings), ?sheet=<id> membuka lembar hitung.
 * Kelas ABC dari nilai barang keluar, jadwal hitung per gudang, lembar hitung buta → Stok Opname. Hak akses modul Stok Opname.
 */
import { useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { can } from '@/lib/permissions';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { DataTable, DocumentLink, Field, FilterBar, PageHeader, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, ScrollRegion } from '@/components/sales/dialog-parts-b';
import CountSheetDialog from '@/components/cyclecount/CountSheetDialog';
import {
  CC_BASE, CLASS_TONE, COUNT_TONE, errorMessage, num, qty, useWarehouses,
  type AbcClass, type Accuracy, type CcSettings, type ClassRow, type CountDetail, type CountRow, type DueRow,
} from '@/components/cyclecount/common';

const TABS = ['due', 'sheets', 'classes', 'settings'] as const;
type Tab = (typeof TABS)[number];
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function CycleCounts() {
  const { t } = useTranslation('cyclecount');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'due';
  const canEdit = can('stock_opname', 'edit');
  const sheetId = searchParams.get('sheet');
  const openSheet = (id: string | null) => setSearchParams(id ? { tab: 'sheets', sheet: id } : { tab: 'sheets' });
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'due' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="due" className="mt-0">{tab === 'due' && <DueTab canEdit={canEdit} onCreated={openSheet} />}</TabsContent>
      <TabsContent value="sheets" className="mt-0">{tab === 'sheets' && <SheetsTab onOpen={openSheet} />}</TabsContent>
      <TabsContent value="classes" className="mt-0">{tab === 'classes' && <ClassesTab canEdit={canEdit} />}</TabsContent>
      <TabsContent value="settings" className="mt-0">{tab === 'settings' && <SettingsTab canEdit={canEdit} />}</TabsContent>
      {sheetId && <CountSheetDialog id={sheetId} canEdit={canEdit} onClose={() => openSheet(null)} />}
    </Tabs>
  );
}

function DueTab({ canEdit, onCreated }: { canEdit: boolean; onCreated: (id: string) => void }) {
  const { t } = useTranslation('cyclecount');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouses();
  const [warehouseId, setWarehouseId] = useState('');
  const [onlyDue, setOnlyDue] = useState(true);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [error, setError] = useState('');
  const wh = warehouseId || warehouses?.find((w) => w.isDefault)?.id || warehouses?.[0]?.id || '';
  const { data, isLoading } = useQuery({
    queryKey: ['cycle-counts', 'due', wh, onlyDue],
    queryFn: async () => (await api.get<{ data: DueRow[]; dueCount: number; total: number }>(`${CC_BASE}/due`, { params: { warehouseId: wh, onlyDue: onlyDue || undefined } })).data,
    enabled: !!wh,
    placeholderData: keepPreviousData,
  });
  const rows = data?.data ?? [];
  const create = useMutation({
    mutationFn: async () => (await api.post<CountDetail>(CC_BASE, { warehouseId: wh, itemIds: selected.size ? [...selected] : null, limit: 20 })).data,
    onSuccess: (c) => { toast.success(t('due.created', { number: c.countNumber, count: c.lines.length })); setSelected(new Set()); setError('');
      queryClient.invalidateQueries({ queryKey: ['cycle-counts'] }); onCreated(c.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const pickable = rows.filter((r) => !r.openCount);
  const toggle = (id: string, on: boolean) => setSelected((s) => { const n = new Set(s); if (on) n.add(id); else n.delete(id); return n; });
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('due.warehouse')} className="w-64">
          {(control) => (
            <Select value={wh} onValueChange={(v) => { setWarehouseId(v); setSelected(new Set()); }}>
              <SelectTrigger {...control}><SelectValue /></SelectTrigger>
              <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.id} value={w.id}>{w.name}</SelectItem>)}</SelectContent>
            </Select>
          )}
        </Field>
        <label className="flex items-center gap-2 pb-2 text-sm"><Checkbox checked={onlyDue} onCheckedChange={(v) => setOnlyDue(v === true)} />{t('due.onlyDue')}</label>
        {canEdit && (
          <Button className="ml-auto" onClick={() => create.mutate()} disabled={create.isPending || (selected.size === 0 && !data?.dueCount)}>
            {selected.size ? t('due.createSelected', { count: selected.size }) : t('due.createTop')}
          </Button>
        )}
      </div>
      {data && <p className="text-sm text-muted-foreground">{t('due.summary', { due: data.dueCount, total: data.total })}</p>}
      <FormError message={error} />
      <ScrollRegion label={t('due.tableLabel')} className="border border-border">
        <table className="w-full min-w-[720px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              {canEdit && <th className={`${th} w-10`}><Checkbox aria-label={t('due.selectAll')} checked={pickable.length > 0 && pickable.every((r) => selected.has(r.itemId))}
                onCheckedChange={(v) => setSelected(v === true ? new Set(pickable.map((r) => r.itemId)) : new Set())} /></th>}
              <th className={`${th} text-left`}>{t('due.cols.item')}</th>
              <th className={`${th} text-right`}>{t('due.cols.stock')}</th>
              <th className={`${th} text-left`}>{t('due.cols.last')}</th>
              <th className={`${th} text-left`}>{t('due.cols.next')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.itemId} className="border-t border-border">
                {canEdit && <td className="px-2 py-1.5"><Checkbox aria-label={t('due.select', { name: r.itemName })} disabled={!!r.openCount}
                  checked={selected.has(r.itemId)} onCheckedChange={(v) => toggle(r.itemId, v === true)} /></td>}
                <td className="px-2 py-1.5">
                  <span className="flex items-center gap-1.5"><StatusBadge status={r.abcClass} label={r.abcClass} tone={CLASS_TONE[r.abcClass]} dot={false} />
                    <span className="font-medium">{r.itemName}</span></span>
                  <span className="block text-xs text-muted-foreground">{r.itemCode}{r.openCount ? ` · ${t('due.inSheet', { number: r.openCount })}` : ''}</span>
                </td>
                <td className="num px-2 py-1.5 text-right">{qty(r.stock)} {r.unit}</td>
                <td className="px-2 py-1.5 text-xs">{r.lastCounted ? formatDate(r.lastCounted) : t('due.never')}</td>
                <td className={cn('px-2 py-1.5 text-xs', r.isDue && 'font-medium text-warning-text')}>
                  {r.lastCounted ? formatDate(r.nextDue) : t('due.now')}
                  {r.isDue && r.daysOverdue != null && r.daysOverdue > 0 && <span className="block">{t('due.overdue', { days: r.daysOverdue })}</span>}
                </td>
              </tr>
            ))}
            {!isLoading && rows.length === 0 && <tr><td colSpan={5} className="px-2 py-8 text-center text-muted-foreground">{t('due.empty')}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
    </div>
  );
}

const SHEET_FILTERS = ['status'] as const;

function SheetsTab({ onOpen }: { onOpen: (id: string) => void }) {
  const { t } = useTranslation('cyclecount');
  const list = useListState({ filters: SHEET_FILTERS });
  const query = useQuery({
    queryKey: ['cycle-counts', 'sheets', list.params],
    queryFn: async () => (await api.get<Paginated<CountRow>>(CC_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<CountRow>[]>(() => [
    { id: 'number', header: t('sheets.cols.number'), cell: ({ row }) => <div className="flex flex-col items-start"><DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.countNumber}</DocumentLink>
      <span className="text-xs text-muted-foreground">{formatDate(row.original.date)}</span></div> },
    { id: 'wh', header: t('sheets.cols.warehouse'), cell: ({ row }) => row.original.warehouseName },
    { id: 'progress', header: t('sheets.cols.progress'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.countedCount}/{row.original.lineCount}</span> },
    { id: 'opname', header: t('sheets.cols.opname'), cell: ({ row }) => <span className="font-mono text-xs">{row.original.opnameNumber ?? '—'}</span> },
    { id: 'status', header: t('sheets.cols.status'), cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={COUNT_TONE[row.original.status]} /> },
  ], [t, onOpen]);
  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')}
        status={{ key: 'status', label: t('sheets.cols.status'), allLabel: t('sheets.allStatuses'), options: (['Open', 'Submitted', 'Cancelled'] as const).map((s) => ({ value: s, label: t(`status.${s}`) })) }} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('sheets.tableLabel')} itemLabel={t('sheets.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)} empty={{ title: t('sheets.empty.title'), description: t('sheets.empty.description') }} />
    </div>
  );
}

const CLASS_FILTERS = ['class'] as const;

function ClassesTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('cyclecount');
  const queryClient = useQueryClient();
  const list = useListState({ filters: CLASS_FILTERS });
  const query = useQuery({
    queryKey: ['cycle-counts', 'classes', list.params],
    queryFn: async () => (await api.get<Paginated<ClassRow> & { counts: Record<AbcClass, number> }>(`${CC_BASE}/classes`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const setClass = useMutation({
    mutationFn: ({ itemId, cls }: { itemId: string; cls: string | null }) => api.put(`${CC_BASE}/classes/${itemId}`, { abcClass: cls }),
    onSuccess: () => { toast.success(t('classes.saved')); queryClient.invalidateQueries({ queryKey: ['cycle-counts'] }); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const columns = useMemo<ColumnDef<ClassRow>[]>(() => [
    { id: 'item', header: t('classes.cols.item'), cell: ({ row }) => <div><span className="font-medium">{row.original.itemName}</span><span className="block text-xs text-muted-foreground">{row.original.itemCode}</span></div> },
    { id: 'value', header: t('classes.cols.value'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{formatRupiah(row.original.value)}
      <span className="block text-xs text-muted-foreground">{t('classes.share', { share: formatNumber(row.original.sharePct, { maxDecimals: 2 }), cum: formatNumber(row.original.cumulativePct, { maxDecimals: 2 }) })}</span></span> },
    {
      id: 'class', header: t('classes.cols.class'),
      cell: ({ row }) => canEdit ? (
        <Select value={row.original.manualClass ?? 'auto'} onValueChange={(v) => setClass.mutate({ itemId: row.original.itemId, cls: v === 'auto' ? null : v })}>
          <SelectTrigger className="h-8 w-40" aria-label={t('classes.classFor', { name: row.original.itemName })}><SelectValue /></SelectTrigger>
          <SelectContent>
            <SelectItem value="auto">{t('classes.auto', { cls: row.original.autoClass })}</SelectItem>
            {(['A', 'B', 'C'] as const).map((c) => <SelectItem key={c} value={c}>{t('classes.manual', { cls: c })}</SelectItem>)}
          </SelectContent>
        </Select>
      ) : <StatusBadge status={row.original.abcClass} label={row.original.abcClass} tone={CLASS_TONE[row.original.abcClass]} dot={false} />,
    },
    { id: 'freq', header: t('classes.cols.frequency'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{t('classes.days', { days: row.original.frequencyDays })}</span> },
  ], [t, canEdit, setClass]);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('classes.hint')}</p>
      {query.data?.counts && <p className="text-sm">{t('classes.counts', { a: query.data.counts.A, b: query.data.counts.B, c: query.data.counts.C })}</p>}
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('classes.searchPlaceholder')}
        status={{ key: 'class', label: t('classes.cols.class'), allLabel: t('classes.all'), options: (['A', 'B', 'C'] as const).map((c) => ({ value: c, label: t('classes.classLabel', { cls: c }) })) }} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('classes.tableLabel')} itemLabel={t('classes.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.itemId} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        empty={{ title: t('classes.empty'), description: '' }} />
    </div>
  );
}

function SettingsTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('cyclecount');
  const queryClient = useQueryClient();
  const { data } = useQuery({ queryKey: ['cycle-counts', 'settings'], queryFn: async () => (await api.get<CcSettings>(`${CC_BASE}/settings`)).data });
  const { data: acc } = useQuery({ queryKey: ['cycle-counts', 'accuracy'], queryFn: async () => (await api.get<Accuracy>(`${CC_BASE}/accuracy`, { params: { days: 90 } })).data });
  const [f, setF] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  useEffect(() => {
    if (data) setF({ classAPct: String(num(data.classAPct)), classBPct: String(num(data.classBPct)), basisDays: String(data.basisDays), freqADays: String(data.freqADays),
      freqBDays: String(data.freqBDays), freqCDays: String(data.freqCDays), tolerancePct: String(num(data.tolerancePct)) });
  }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${CC_BASE}/settings`, Object.fromEntries(Object.entries(f).map(([k, v]) => [k, Number(v)]))),
    onSuccess: () => { toast.success(t('settings.saved')); setError(''); queryClient.invalidateQueries({ queryKey: ['cycle-counts'] }); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const fields: Array<[string, string]> = [['classAPct', 'settings.classA'], ['classBPct', 'settings.classB'], ['basisDays', 'settings.basis'],
    ['freqADays', 'settings.freqA'], ['freqBDays', 'settings.freqB'], ['freqCDays', 'settings.freqC'], ['tolerancePct', 'settings.tolerance']];
  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <Card>
        <CardHeader><CardTitle className="text-base">{t('accuracy.title')}</CardTitle></CardHeader>
        <CardContent className="space-y-3 text-sm">
          {acc && (
            <>
              <p className="text-2xl font-semibold">{acc.accuracyPct == null ? '—' : `${formatNumber(acc.accuracyPct, { maxDecimals: 1 })}%`}</p>
              <p className="text-muted-foreground">{t('accuracy.summary', { accurate: acc.accurate, lines: acc.lines, days: acc.days, tol: num(acc.tolerancePct) })}</p>
              <ul className="divide-y divide-border rounded-md border border-border">
                {acc.byClass.map((c) => (
                  <li key={c.abcClass} className="flex items-center justify-between px-3 py-2">
                    <span>{t('classes.classLabel', { cls: c.abcClass })}</span>
                    <span className="num">{c.accuracyPct == null ? '—' : `${formatNumber(c.accuracyPct, { maxDecimals: 1 })}%`} <span className="text-xs text-muted-foreground">({c.accurate}/{c.lines})</span></span>
                  </li>
                ))}
              </ul>
              <p className="text-muted-foreground">{t('accuracy.value', { abs: formatRupiah(acc.absVarianceValue), net: formatRupiah(acc.netVarianceValue) })}</p>
            </>
          )}
        </CardContent>
      </Card>
      <Card>
        <CardHeader><CardTitle className="text-base">{t('settings.title')}</CardTitle></CardHeader>
        <CardContent className="space-y-3">
          <fieldset disabled={!canEdit} className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            {fields.map(([k, label]) => (
              <Field key={k} label={t(label)}><NumberInput min={0} step="any" value={f[k] ?? ''} onChange={(e) => setF({ ...f, [k]: e.target.value })} /></Field>
            ))}
          </fieldset>
          <p className="text-xs text-muted-foreground">{t('settings.hint')}</p>
          <FormError message={error} />
          {canEdit && <div className="flex justify-end"><Button onClick={() => save.mutate()} disabled={save.isPending}>{t('common.save')}</Button></div>}
        </CardContent>
      </Card>
    </div>
  );
}
