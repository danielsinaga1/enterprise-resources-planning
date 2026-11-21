/**
 * Scrap Kawasan Berikat (padanan IFS "Scrap Data Entry"): ringkasan asal & tujuan scrap per periode, daftar dokumen scrap,
 * catat scrap timbul (produksi, barang rusak/reject dengan barang asal, sisa proses) atau pemusnahan, detail dengan
 * pembatalan dan pencatatan dokumen pabean (BA Pemusnahan) untuk pemusnahan. Detail dibuka lewat ?open=<id>.
 */
import { useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { FilePlus2, Flame, Plus, X } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatDateTime } from '@/lib/format';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ComboboxFilter, ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, LoadingState, StatusBadge,
  listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions, useWarehouseOptions } from '../toll/common';
import DocumentDialog from './DocumentDialog';
import { KB_BASE, errorMessage, money, monthStartIso, qty, todayIso, type Num } from './common';

export type ScrapKind = 'Generate' | 'Dispose';
const GENERATE_SOURCES = ['Production', 'Damaged', 'Process', 'Other'] as const;
const DISPOSE_SOURCES = ['Destruction', 'Other'] as const;

export interface ScrapRow {
  id: string;
  entryNumber: string;
  date: string;
  kind: ScrapKind;
  source: string;
  status: 'Posted' | 'Cancelled';
  warehouseId: string;
  warehouseName: string;
  productionRunNumber: string | null;
  offsetAccountNumber: string | null;
  offsetAccountName: string | null;
  notes: string | null;
  cancelReason: string | null;
  createdByName: string | null;
  createdAt: string;
  cancelledByName: string | null;
  cancelledAt: string | null;
  customsDocument: string | null;
  lineCount: number;
  items: string | null;
  totalQty: Num;
}

export interface ScrapDetail extends ScrapRow {
  lines: Array<{
    lineNo: number; scrapItemId: string; scrapItemCode: string; scrapItemName: string; unit: string; hsCode: string | null; quantity: Num;
    unitValue: Num; sourceItemId: string | null; sourceItemCode: string | null; sourceItemName: string | null; sourceUnit: string | null;
    sourceQuantity: Num; reason: string | null; scrapMovementNumber: string | null; scrapValue: Num; sourceMovementNumber: string | null; sourceValue: Num;
  }>;
}

interface SummaryRow {
  itemId: string; itemCode: string; itemName: string; unit: string; hsCode: string | null;
  fromProductionEntry: Num; fromDamaged: Num; fromProcess: Num; fromProductionRun: Num; otherIn: Num; destroyed: Num; sold: Num; otherOut: Num; closing: Num;
}

const SUMMARY_COLS = ['fromProductionRun', 'fromProductionEntry', 'fromDamaged', 'fromProcess', 'otherIn', 'destroyed', 'sold', 'otherOut', 'closing'] as const;
const FILTERS = ['kind'] as const;

export default function ScrapTab({ canEdit, canCancel }: { canEdit: boolean; canCancel: boolean }) {
  const { t } = useTranslation('bonded');
  const [searchParams, setSearchParams] = useSearchParams();
  const openId = searchParams.get('open');
  const setOpen = (id: string | null) => {
    const next = new URLSearchParams(searchParams);
    if (id) next.set('open', id);
    else next.delete('open');
    setSearchParams(next);
  };
  const list = useListState({ filters: FILTERS });
  const [creating, setCreating] = useState<ScrapKind | null>(null);
  const query = useQuery({
    queryKey: ['bonded', 'scrap', list.params],
    queryFn: async () => (await api.get<Paginated<ScrapRow>>(`${KB_BASE}/scrap`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<ScrapRow>[]>(() => [
    {
      id: 'number', header: t('scrap.cols.number'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start">
          <DocumentLink onClick={() => setOpen(row.original.id)}>{row.original.entryNumber}</DocumentLink>
          <span className="text-xs text-muted-foreground">{formatDate(row.original.date)}</span>
        </div>
      ),
    },
    {
      id: 'kind', header: t('scrap.cols.kind'),
      cell: ({ row }) => (
        <div>
          <p>{t(`scrap.kinds.${row.original.kind}`)}</p>
          <p className="text-xs text-muted-foreground">{t(`scrap.sources.${row.original.source}`)}</p>
        </div>
      ),
    },
    {
      id: 'items', header: t('scrap.cols.items'),
      cell: ({ row }) => (
        <div className="min-w-0">
          <p className="truncate">{row.original.items ?? '—'}</p>
          <p className="num text-xs text-muted-foreground">{t('scrap.totalQty', { qty: qty(row.original.totalQty), count: row.original.lineCount })}</p>
        </div>
      ),
    },
    { id: 'warehouse', header: t('scrap.cols.warehouse'), meta: { hideBelow: 'md' }, cell: ({ row }) => row.original.warehouseName },
    {
      id: 'customs', header: t('scrap.cols.customs'), meta: { hideBelow: 'lg' },
      cell: ({ row }) => row.original.kind === 'Generate' ? <span className="text-muted-foreground">{t('scrap.internal')}</span>
        : row.original.customsDocument ?? <span className="text-warning-text">{t('scrap.noCustoms')}</span>,
    },
    {
      id: 'status', header: t('scrap.cols.status'),
      cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`scrap.status.${row.original.status}`)}
        tone={row.original.status === 'Posted' ? 'success' : 'neutral'} />,
    },
  // eslint-disable-next-line react-hooks/exhaustive-deps
  ], [t, searchParams]);
  return (
    <div className="space-y-6">
      <SummarySection />
      <section aria-labelledby="kb-scrap-docs" className="space-y-3">
        <h2 id="kb-scrap-docs" className="text-base font-semibold">{t('scrap.docsTitle')}</h2>
        <p className="max-w-3xl text-sm text-muted-foreground">{t('scrap.hint')}</p>
        <FilterBar list={list} searchLabel={t('scrap.search')} searchPlaceholder={t('scrap.searchPlaceholder')}
          status={{ key: 'kind', label: t('scrap.cols.kind'), allLabel: t('scrap.allKinds'),
            options: (['Generate', 'Dispose'] as const).map((k) => ({ value: k, label: t(`scrap.kinds.${k}`) })) }}
          actions={canEdit ? (
            <div className="flex flex-wrap gap-2">
              <Button onClick={() => setCreating('Generate')}><Plus aria-hidden />{t('scrap.createGenerate')}</Button>
              <Button variant="outline" onClick={() => setCreating('Dispose')}><Flame aria-hidden />{t('scrap.createDispose')}</Button>
            </div>
          ) : undefined} />
        <DataTable {...listTableProps(list, query.data?.total)} label={t('scrap.tableLabel')} itemLabel={t('scrap.itemLabel')} columns={columns}
          data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
          onRowClick={(r) => setOpen(r.id)} empty={{ title: t('scrap.empty'), description: t('scrap.emptyHint') }} />
      </section>
      {creating && <ScrapDialog kind={creating} onClose={() => setCreating(null)} onCreated={(id) => { setCreating(null); setOpen(id); }} />}
      {openId && <ScrapDetailDialog key={openId} id={openId} canEdit={canEdit} canCancel={canCancel} onClose={() => setOpen(null)} />}
    </div>
  );
}

function SummarySection() {
  const { t } = useTranslation('bonded');
  const [range, setRange] = useState({ start: monthStartIso(), end: todayIso() });
  const { data, isLoading, error } = useQuery({
    queryKey: ['bonded', 'scrap-summary', range],
    queryFn: async () => (await api.get<{ data: SummaryRow[]; totals: Record<string, Num> }>(`${KB_BASE}/scrap/summary`,
      { params: { startDate: range.start || undefined, endDate: range.end || undefined } })).data,
  });
  const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
  return (
    <section aria-labelledby="kb-scrap-summary" className="space-y-3">
      <h2 id="kb-scrap-summary" className="text-base font-semibold">{t('scrap.summaryTitle')}</h2>
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('scrap.startDate')} className="w-44"><DateInput value={range.start} onChange={(v) => setRange({ ...range, start: v })} /></Field>
        <Field label={t('scrap.endDate')} className="w-44"><DateInput value={range.end} onChange={(v) => setRange({ ...range, end: v })} /></Field>
      </div>
      {isLoading && <LoadingState size="sm" />}
      {error && <p role="alert" className="text-sm text-danger-text">{errorMessage(error, t('common.failed'))}</p>}
      {data && data.data.length === 0 && <p className="text-sm text-muted-foreground">{t('scrap.summaryEmpty')}</p>}
      {data && data.data.length > 0 && (
        <ScrollRegion label={t('scrap.summaryTitle')} className="relative rounded-md border border-border">
          <table className="w-full min-w-[56rem] text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th scope="col" className={`${th} text-left`}>{t('scrap.cols.item')}</th>
                {SUMMARY_COLS.map((c) => <th key={c} scope="col" className={`${th} text-right`}>{t(`scrap.summary.${c}`)}</th>)}
              </tr>
            </thead>
            <tbody>
              {data.data.map((r) => (
                <tr key={r.itemId} className="border-t border-border">
                  <th scope="row" className="px-2 py-1.5 text-left font-normal">
                    <span className="block">{r.itemName}</span>
                    <span className="block text-xs text-muted-foreground">{r.itemCode}{r.hsCode ? ` · HS ${r.hsCode}` : ''} · {r.unit}</span>
                  </th>
                  {SUMMARY_COLS.map((c) => (
                    <td key={c} className={cn('num px-2 py-1.5 text-right', c === 'closing' && 'font-medium')}>{qty(r[c])}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </ScrollRegion>
      )}
    </section>
  );
}

type DraftLine = { scrapItemId: string; quantity: string; unitValue: string; sourceItemId: string; sourceQuantity: string; reason: string };
const emptyLine = (): DraftLine => ({ scrapItemId: '', quantity: '', unitValue: '', sourceItemId: '', sourceQuantity: '', reason: '' });

function useScrapItems() {
  return useQuery({
    queryKey: ['bonded', 'scrap-items'],
    queryFn: async () => (await api.get<Paginated<{ id: string; code: string; name: string; unit: string; currentStock: Num }>>(`${KB_BASE}/items`,
      { params: { category: 'BarangSisa', limit: 500 } })).data.data,
    staleTime: 60_000,
  });
}

function useOffsetAccounts() {
  return useQuery({
    queryKey: ['coa', 'flat', 'detail-expense'],
    queryFn: async () => {
      const res = await api.get('/coa/flat');
      const all = (res.data?.data ?? res.data) as Array<{ id: string; accountNumber: string; name: string; isGroup: boolean; rootType: string }>;
      return all.filter((a) => !a.isGroup && (a.rootType === 'EXPENSE' || a.rootType === 'REVENUE'));
    },
    staleTime: 60_000,
  });
}

function ScrapDialog({ kind, onClose, onCreated }: { kind: ScrapKind; onClose: () => void; onCreated: (id: string) => void }) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const generate = kind === 'Generate';
  const scrapItems = useScrapItems();
  const items = useInventoryItemOptions(generate);
  const warehouses = useWarehouseOptions();
  const accounts = useOffsetAccounts();
  const [f, setF] = useState({ date: todayIso(), warehouseId: '', source: generate ? 'Damaged' : 'Destruction', offsetAccountId: '', notes: '' });
  const [lines, setLines] = useState<DraftLine[]>([emptyLine()]);
  const [error, setError] = useState('');
  const warehouseId = f.warehouseId || warehouses.data?.find((w) => w.isDefault)?.value || '';
  const damaged = generate && f.source === 'Damaged';
  const scrapOptions = useMemo(() => (scrapItems.data ?? []).map((i) => ({ value: i.id, label: `${i.code} · ${i.name}`,
    hint: t('scrap.form.stock', { qty: qty(i.currentStock), unit: i.unit }) })), [scrapItems.data, t]);
  const save = useMutation({
    mutationFn: async () => (await api.post<ScrapDetail>(`${KB_BASE}/scrap`, {
      kind, date: f.date, warehouseId, source: f.source, offsetAccountId: f.offsetAccountId || null, notes: f.notes || null,
      lines: lines.map((l) => ({
        scrapItemId: l.scrapItemId, quantity: Number(l.quantity), unitValue: generate && l.unitValue ? Number(l.unitValue) : 0,
        sourceItemId: damaged ? l.sourceItemId || null : null, sourceQuantity: damaged && l.sourceQuantity ? Number(l.sourceQuantity) : null,
        reason: l.reason || null,
      })),
    })).data,
    onSuccess: (d) => {
      queryClient.invalidateQueries({ queryKey: ['bonded'] });
      toast.success(t(generate ? 'scrap.createdGenerate' : 'scrap.createdDispose', { number: d.entryNumber }));
      onCreated(d.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const setLine = (i: number, patch: Partial<DraftLine>) => setLines(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  const ok = !!f.date && !!warehouseId && lines.length > 0 && lines.every((l) => l.scrapItemId && Number(l.quantity) > 0
    && (!damaged || (l.sourceItemId && Number(l.sourceQuantity) > 0)));
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t(generate ? 'scrap.createGenerate' : 'scrap.createDispose')}</DialogTitle>
          <DialogDescription>{t(generate ? 'scrap.form.generateDescription' : 'scrap.form.disposeDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('scrap.form.date')} required><DateInput value={f.date} onChange={(v) => setF({ ...f, date: v })} /></Field>
            <Field label={t('scrap.cols.warehouse')} required>
              {(control) => (
                <Select value={warehouseId} onValueChange={(v) => setF({ ...f, warehouseId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('scrap.form.warehousePlaceholder')} /></SelectTrigger>
                  <SelectContent>{(warehouses.data ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t(generate ? 'scrap.form.source' : 'scrap.form.method')} required>
              {(control) => (
                <Select value={f.source} onValueChange={(v) => setF({ ...f, source: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    {(generate ? GENERATE_SOURCES : DISPOSE_SOURCES).map((s) => <SelectItem key={s} value={s}>{t(`scrap.sources.${s}`)}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <p className="text-sm text-muted-foreground">{t(`scrap.sourceHints.${f.source}`)}</p>
          <ol className="space-y-2" aria-label={t('scrap.form.lines')}>
            {lines.map((l, i) => {
              const unit = scrapItems.data?.find((s) => s.id === l.scrapItemId)?.unit ?? '';
              return (
                <li key={i} className="space-y-2 rounded-md border border-border p-2">
                  <div className="grid grid-cols-1 gap-2 sm:grid-cols-[minmax(0,1fr)_8rem_8rem_auto] sm:items-end">
                    <Field label={t('scrap.form.scrapItem', { n: i + 1 })}>
                      {() => <ComboboxFilter label={t('scrap.form.scrapItem', { n: i + 1 })} value={l.scrapItemId} options={scrapOptions}
                        allLabel={t('scrap.form.scrapItemPlaceholder')} loading={scrapItems.isLoading} className="w-full"
                        onChange={(v) => setLine(i, { scrapItemId: v })} />}
                    </Field>
                    <Field label={t('scrap.form.quantity', { unit })}>
                      <NumberInput min={0} step="any" value={l.quantity} onChange={(e) => setLine(i, { quantity: e.target.value })} />
                    </Field>
                    {generate ? (
                      <Field label={t('scrap.form.unitValue')}>
                        <NumberInput min={0} step="any" value={l.unitValue} placeholder="0" onChange={(e) => setLine(i, { unitValue: e.target.value })} />
                      </Field>
                    ) : <span className="hidden sm:block" />}
                    <Button variant="ghost" size="icon" aria-label={t('scrap.form.removeLine', { n: i + 1 })} disabled={lines.length <= 1}
                      onClick={() => setLines(lines.filter((_, j) => j !== i))}><X aria-hidden /></Button>
                  </div>
                  {damaged && (
                    <div className="grid grid-cols-1 gap-2 sm:grid-cols-[minmax(0,1fr)_10rem] sm:items-end">
                      <ComboboxField label={t('scrap.form.sourceItem')} required value={l.sourceItemId}
                        options={(items.data ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('scrap.form.sourceItemPlaceholder')}
                        onChange={(v) => setLine(i, { sourceItemId: v })} />
                      <Field label={t('scrap.form.sourceQuantity')} required>
                        <NumberInput min={0} step="any" value={l.sourceQuantity} onChange={(e) => setLine(i, { sourceQuantity: e.target.value })} />
                      </Field>
                    </div>
                  )}
                  <Input aria-label={t('scrap.form.reason', { n: i + 1 })} placeholder={t('scrap.form.reasonPlaceholder')} value={l.reason}
                    onChange={(e) => setLine(i, { reason: e.target.value })} />
                </li>
              );
            })}
          </ol>
          <Button variant="outline" size="sm" className="self-start" onClick={() => setLines([...lines, emptyLine()])}><Plus aria-hidden />{t('scrap.form.addLine')}</Button>
          <ComboboxField label={t('scrap.form.offsetAccount')} value={f.offsetAccountId}
            options={(accounts.data ?? []).map((a) => ({ value: a.id, label: `${a.accountNumber} ${a.name}` }))}
            placeholder={t('scrap.form.offsetAccountPlaceholder')} hint={t(generate ? 'scrap.form.offsetHintGenerate' : 'scrap.form.offsetHintDispose')}
            onChange={(v) => setF({ ...f, offsetAccountId: v })} loading={accounts.isLoading} />
          <Field label={t('scrap.form.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!ok || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function ScrapDetailDialog({ id, canEdit, canCancel, onClose }: { id: string; canEdit: boolean; canCancel: boolean; onClose: () => void }) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const key = ['bonded', 'scrap-detail', id];
  const { data: d, isLoading, error } = useQuery({ queryKey: key, queryFn: async () => (await api.get<ScrapDetail>(`${KB_BASE}/scrap/${id}`)).data });
  const [cancelling, setCancelling] = useState(false);
  const [recording, setRecording] = useState(false);
  const cancel = useMutation({
    mutationFn: async (reason: string) => (await api.post<ScrapDetail>(`${KB_BASE}/scrap/${id}/cancel`, { reason })).data,
    onSuccess: (res) => {
      queryClient.setQueryData(key, res);
      queryClient.invalidateQueries({ queryKey: ['bonded'], predicate: (q) => q.queryKey[1] !== 'scrap-detail' });
      setCancelling(false);
      toast.success(t('scrap.cancelled', { number: res.entryNumber }));
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
  return (
    <Dialog open onOpenChange={(o) => !o && !cancel.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{d ? `${d.entryNumber} · ${t(`scrap.kinds.${d.kind}`)}` : t('scrap.detailTitle')}</DialogTitle>
          <DialogDescription>{d ? `${formatDate(d.date)} · ${t(`scrap.sources.${d.source}`)} · ${d.warehouseName}` : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {isLoading && <LoadingState size="sm" />}
          {error && <p role="alert" className="text-sm text-danger-text">{errorMessage(error, t('common.failed'))}</p>}
          {d && (
            <>
              <div className="flex flex-wrap items-center gap-2 text-sm">
                <StatusBadge status={d.status} label={t(`scrap.status.${d.status}`)} tone={d.status === 'Posted' ? 'success' : 'neutral'} />
                {d.kind === 'Dispose' && (d.customsDocument
                  ? <span>{t('scrap.customsRecorded', { doc: d.customsDocument })}</span>
                  : <span className="text-warning-text">{t('scrap.noCustoms')}</span>)}
              </div>
              {d.status === 'Cancelled' && (
                <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">
                  {t('scrap.cancelledNote', { date: formatDateTime(d.cancelledAt), name: d.cancelledByName ?? '—', reason: d.cancelReason ?? '' })}
                </p>
              )}
              <ScrollRegion label={t('scrap.form.lines')} className="relative rounded-md border border-border">
                <table className="w-full min-w-[40rem] text-sm">
                  <thead className="bg-muted/50">
                    <tr>
                      <th scope="col" className={`${th} text-left`}>{t('scrap.cols.item')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('scrap.cols.quantity')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('scrap.cols.value')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('scrap.cols.origin')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {d.lines.map((l) => (
                      <tr key={l.lineNo} className="border-t border-border align-top">
                        <td className="px-2 py-1.5">
                          <span className="block">{l.scrapItemName}</span>
                          <span className="block text-xs text-muted-foreground">{l.scrapItemCode}{l.hsCode ? ` · HS ${l.hsCode}` : ''}
                            {l.scrapMovementNumber ? ` · ${l.scrapMovementNumber}` : ''}</span>
                          {l.reason && <span className="block text-xs text-muted-foreground">{l.reason}</span>}
                        </td>
                        <td className="num px-2 py-1.5 text-right">{qty(l.quantity)} {l.unit}</td>
                        <td className="num px-2 py-1.5 text-right">{money(l.scrapValue)}</td>
                        <td className="px-2 py-1.5">
                          {l.sourceItemName ? (
                            <>
                              <span className="block">{l.sourceItemName}</span>
                              <span className="block text-xs text-muted-foreground">
                                {qty(l.sourceQuantity)} {l.sourceUnit} · {money(l.sourceValue)}{l.sourceMovementNumber ? ` · ${l.sourceMovementNumber}` : ''}
                              </span>
                            </>
                          ) : '—'}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </ScrollRegion>
              <dl className="grid grid-cols-1 gap-2 text-sm sm:grid-cols-2">
                <div><dt className="text-xs text-muted-foreground">{t('scrap.form.offsetAccount')}</dt>
                  <dd>{d.offsetAccountNumber ? `${d.offsetAccountNumber} ${d.offsetAccountName}` : '—'}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('scrap.createdBy')}</dt>
                  <dd>{d.createdByName ?? '—'} · {formatDateTime(d.createdAt)}</dd></div>
                {d.notes && <div className="sm:col-span-2"><dt className="text-xs text-muted-foreground">{t('scrap.form.notes')}</dt><dd>{d.notes}</dd></div>}
              </dl>
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          {d && d.status === 'Posted' && canCancel && (
            <Button variant="outline" className="mr-auto text-danger-text" onClick={() => setCancelling(true)}>{t('scrap.cancel')}</Button>
          )}
          {d && d.status === 'Posted' && d.kind === 'Dispose' && !d.customsDocument && canEdit && (
            <Button variant="outline" onClick={() => setRecording(true)}><FilePlus2 aria-hidden />{t('check.record')}</Button>
          )}
          <Button onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
        {d && (
          <ConfirmDialog open={cancelling} onOpenChange={setCancelling} tone="danger" title={t('scrap.cancelTitle', { number: d.entryNumber })}
            description={t('scrap.cancelDescription')} confirmLabel={t('scrap.cancel')} requireReason={{ label: t('scrap.cancelReason') }}
            loading={cancel.isPending} onConfirm={(reason) => cancel.mutateAsync(reason ?? '')} />
        )}
        {recording && d && (
          <DocumentDialog direction="Out" preselect={{ sourceType: 'KbScrap', sourceId: d.id, number: d.entryNumber }}
            onClose={() => { setRecording(false); queryClient.invalidateQueries({ queryKey: ['bonded'] }); }} />
        )}
      </DialogContent>
    </Dialog>
  );
}
