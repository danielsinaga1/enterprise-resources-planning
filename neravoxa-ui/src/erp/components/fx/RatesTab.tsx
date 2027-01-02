/** Kurs harian per mata uang (input manual / BI / KMK) dan daftar mata uang. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, Field, FilterBar, RowActions, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { FX_BASE, errorMessage, rateText, todayIso, useCurrencies, type Currency, type RateRow } from './common';

const FILTERS = ['currency'] as const;
const SOURCES = ['Manual', 'BI', 'KMK'] as const;
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function RatesTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('fx');
  const queryClient = useQueryClient();
  const list = useListState({ filters: FILTERS });
  const { data: currencies } = useCurrencies();
  const [rateOpen, setRateOpen] = useState(false);
  const [editCurrency, setEditCurrency] = useState<Currency | 'new' | null>(null);
  const [deleting, setDeleting] = useState<RateRow | null>(null);
  const query = useQuery({
    queryKey: ['fx', 'rates', list.params],
    queryFn: async () => (await api.get<Paginated<RateRow>>(`${FX_BASE}/rates`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const remove = useMutation({
    mutationFn: (id: string) => api.delete(`${FX_BASE}/rates/${id}`),
    onSuccess: () => { toast.success(t('rates.deleted')); setDeleting(null); queryClient.invalidateQueries({ queryKey: ['fx'] }); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const foreign = (currencies ?? []).filter((c) => c.code !== 'IDR');
  const columns = useMemo<ColumnDef<RateRow>[]>(() => [
    { id: 'date', header: t('rates.cols.date'), cell: ({ row }) => formatDate(row.original.rateDate) },
    { id: 'currency', header: t('rates.cols.currency'), cell: ({ row }) => <span className="font-mono">{row.original.currencyCode}</span> },
    { id: 'rate', header: t('rates.cols.rate'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-medium">{rateText(row.original.rate)}</span> },
    { id: 'source', header: t('rates.cols.source'), cell: ({ row }) => t(`sources.${row.original.source}`) },
    { id: 'notes', header: t('rates.cols.notes'), cell: ({ row }) => <span className="text-sm text-muted-foreground">{[row.original.notes, row.original.createdByName].filter(Boolean).join(' · ') || '—'}</span> },
    {
      id: 'actions', header: () => <span className="sr-only">{t('common.actions')}</span>,
      cell: ({ row }) => canEdit ? <RowActions label={t('rates.actionsFor', { currency: row.original.currencyCode, date: formatDate(row.original.rateDate) })}
        actions={[{ label: t('common.delete'), icon: Trash2, tone: 'danger', onSelect: () => setDeleting(row.original) }]} /> : null,
    },
  ], [t, canEdit]);
  return (
    <div className="space-y-6">
      <section aria-labelledby="fx-currencies" className="space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 id="fx-currencies" className="text-base font-semibold">{t('currencies.title')}</h2>
          {canEdit && <Button variant="outline" size="sm" onClick={() => setEditCurrency('new')}><Plus aria-hidden />{t('currencies.add')}</Button>}
        </div>
        <ScrollRegion label={t('currencies.title')} className="relative rounded-md border border-border">
          <table className="w-full min-w-[560px] text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th className={`${th} text-left`}>{t('currencies.cols.code')}</th>
                <th className={`${th} text-left`}>{t('currencies.cols.name')}</th>
                <th className={`${th} text-right`}>{t('currencies.cols.latest')}</th>
                <th className={`${th} text-left`}>{t('currencies.cols.status')}</th>
                <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
              </tr>
            </thead>
            <tbody>
              {(currencies ?? []).map((c) => (
                <tr key={c.code} className="border-t border-border">
                  <td className="px-2 py-1.5 font-mono">{c.code}{c.symbol ? <span className="ml-1 text-muted-foreground">{c.symbol}</span> : null}</td>
                  <td className="px-2 py-1.5">{c.name}</td>
                  <td className="num px-2 py-1.5 text-right">{c.code === 'IDR' ? '1' : c.latestRate ? <>{rateText(c.latestRate)}
                    <span className="block text-xs text-muted-foreground">{formatDate(c.latestDate)}</span></> : <span className="text-warning-text">{t('currencies.noRate')}</span>}</td>
                  <td className="px-2 py-1.5">{c.isActive ? t('currencies.active') : <span className="text-muted-foreground">{t('currencies.inactive')}</span>}</td>
                  <td className="px-2 py-1.5 text-right">
                    {canEdit && c.code !== 'IDR' && (
                      <Button variant="ghost" size="icon-sm" aria-label={t('currencies.editFor', { code: c.code })} onClick={() => setEditCurrency(c)}><Pencil aria-hidden /></Button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </ScrollRegion>
      </section>
      <section aria-labelledby="fx-rates" className="space-y-2">
        <h2 id="fx-rates" className="text-base font-semibold">{t('rates.title')}</h2>
        <p className="text-sm text-muted-foreground">{t('rates.hint')}</p>
        <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('rates.searchPlaceholder')}
          status={{ key: 'currency', label: t('rates.cols.currency'), allLabel: t('rates.allCurrencies'), options: foreign.map((c) => ({ value: c.code, label: `${c.code} · ${c.name}` })) }}
          actions={canEdit ? <Button onClick={() => setRateOpen(true)}><Plus aria-hidden />{t('rates.add')}</Button> : undefined} />
        <DataTable {...listTableProps(list, query.data?.total)} label={t('rates.tableLabel')} itemLabel={t('rates.itemLabel')} columns={columns}
          data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
          empty={{ title: t('rates.empty.title'), description: t('rates.empty.description') }} />
      </section>
      {rateOpen && <RateDialog currencies={foreign.filter((c) => c.isActive)} onClose={() => setRateOpen(false)} />}
      {editCurrency && <CurrencyDialog currency={editCurrency === 'new' ? null : editCurrency} onClose={() => setEditCurrency(null)} />}
      <ConfirmDialog open={!!deleting} onOpenChange={(o) => !o && setDeleting(null)} tone="danger" title={t('rates.deleteTitle')}
        description={deleting ? t('rates.deleteDescription', { currency: deleting.currencyCode, date: formatDate(deleting.rateDate), rate: rateText(deleting.rate) }) : undefined}
        confirmLabel={t('common.delete')} loading={remove.isPending} onConfirm={() => (deleting ? remove.mutateAsync(deleting.id) : undefined)} />
    </div>
  );
}

function RateDialog({ currencies, onClose }: { currencies: Currency[]; onClose: () => void }) {
  const { t } = useTranslation('fx');
  const queryClient = useQueryClient();
  const [f, setF] = useState({ currencyCode: (currencies.find((c) => c.code === 'USD') ?? currencies[0])?.code ?? 'USD', rateDate: todayIso(), rate: '', source: 'Manual', notes: '' });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.post(`${FX_BASE}/rates`, { ...f, rate: Number(f.rate), notes: f.notes || null }),
    onSuccess: () => { toast.success(t('rates.saved')); queryClient.invalidateQueries({ queryKey: ['fx'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('rates.add')}</DialogTitle>
          <DialogDescription>{t('rates.addDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('rates.cols.currency')} required>
              {(control) => (
                <Select value={f.currencyCode} onValueChange={(v) => setF({ ...f, currencyCode: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{currencies.map((c) => <SelectItem key={c.code} value={c.code}>{c.code} · {c.name}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('rates.cols.date')} required><DateInput value={f.rateDate} onChange={(v) => setF({ ...f, rateDate: v })} /></Field>
            <Field label={t('rates.rateLabel', { code: f.currencyCode })} required>
              <NumberInput min={0} step="any" value={f.rate} onChange={(e) => setF({ ...f, rate: e.target.value })} />
            </Field>
            <Field label={t('rates.cols.source')}>
              {(control) => (
                <Select value={f.source} onValueChange={(v) => setF({ ...f, source: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{SOURCES.map((s) => <SelectItem key={s} value={s}>{t(`sources.${s}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <Field label={t('rates.cols.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.rate || Number(f.rate) <= 0 || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function CurrencyDialog({ currency, onClose }: { currency: Currency | null; onClose: () => void }) {
  const { t } = useTranslation('fx');
  const queryClient = useQueryClient();
  const [f, setF] = useState({ code: currency?.code ?? '', name: currency?.name ?? '', symbol: currency?.symbol ?? '',
    decimals: String(currency?.decimals ?? 2), isActive: currency?.isActive ?? true });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.put(`${FX_BASE}/currencies`, { ...f, decimals: Number(f.decimals || 2), symbol: f.symbol || null }),
    onSuccess: () => { toast.success(t('currencies.saved')); queryClient.invalidateQueries({ queryKey: ['fx'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{currency ? t('currencies.editTitle', { code: currency.code }) : t('currencies.add')}</DialogTitle>
          <DialogDescription>{t('currencies.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('currencies.cols.code')} required hint={t('currencies.codeHint')}>
              <Input value={f.code} maxLength={3} disabled={!!currency} className="font-mono uppercase" onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} />
            </Field>
            <Field label={t('currencies.symbol')}><Input value={f.symbol} maxLength={8} onChange={(e) => setF({ ...f, symbol: e.target.value })} /></Field>
          </div>
          <Field label={t('currencies.cols.name')} required><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          <Field label={t('currencies.decimals')}>
            <NumberInput min={0} max={4} step={1} value={f.decimals} onChange={(e) => setF({ ...f, decimals: e.target.value })} />
          </Field>
          <label className="flex items-center gap-2 text-sm">
            <Checkbox checked={f.isActive} onCheckedChange={(v) => setF({ ...f, isActive: v === true })} />
            {t('currencies.active')}
          </label>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={f.code.length !== 3 || !f.name.trim() || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
