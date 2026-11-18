/** Dokumen valas: daftar invoice bernilai valas, penandaan invoice, dan pelunasan dengan selisih kurs terealisasi. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatRupiah } from '@/lib/format';
import { can } from '@/lib/permissions';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import {
  FX_BASE, errorMessage, fc, num, rateText, todayIso, useCashAccounts, useCurrencies, useRateOn,
  type DocType, type FxDoc, type FxDocDetail, type Num,
} from './common';

const FILTERS = ['docType'] as const;
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function DocumentsTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('fx');
  const list = useListState({ filters: FILTERS });
  const [registering, setRegistering] = useState(false);
  const [openId, setOpenId] = useState<string | null>(null);
  const query = useQuery({
    queryKey: ['fx', 'documents', list.params],
    queryFn: async () => (await api.get<Paginated<FxDoc>>(`${FX_BASE}/documents`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<FxDoc>[]>(() => [
    {
      id: 'doc', header: t('docs.cols.document'),
      cell: ({ row }) => <div className="flex flex-col items-start"><DocumentLink onClick={() => setOpenId(row.original.id)}>{row.original.docNumber}</DocumentLink>
        <span className="text-xs text-muted-foreground">{t(`docTypes.${row.original.docType}`)} · {formatDate(row.original.docDate)}</span></div>,
    },
    { id: 'party', header: t('docs.cols.party'), cell: ({ row }) => row.original.partyName },
    { id: 'total', header: t('docs.cols.total'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{fc(row.original.currencyCode, row.original.foreignTotal)}
      <span className="block text-xs text-muted-foreground">@ {rateText(row.original.rate)}</span></span> },
    { id: 'open', header: t('docs.cols.outstanding'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-medium">{fc(row.original.currencyCode, row.original.foreignOutstanding)}
      <span className="block text-xs font-normal text-muted-foreground">{formatRupiah(row.original.idrOutstanding)}</span></span> },
    { id: 'gain', header: t('docs.cols.realized'), meta: { align: 'right' }, cell: ({ row }) => num(row.original.realizedGain) === 0 ? <span className="text-muted-foreground">—</span>
      : <span className={cn('num', num(row.original.realizedGain) < 0 ? 'text-danger-text' : 'text-success-text')}>{formatRupiah(row.original.realizedGain)}</span> },
  ], [t]);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('docs.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('docs.searchPlaceholder')}
        status={{ key: 'docType', label: t('docs.type'), allLabel: t('docs.allTypes'), options: (['SalesInvoice', 'PurchaseInvoice'] as const).map((d) => ({ value: d, label: t(`docTypes.${d}`) })) }}
        actions={canEdit ? <Button onClick={() => setRegistering(true)}><Plus aria-hidden />{t('docs.register')}</Button> : undefined} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('docs.tableLabel')} itemLabel={t('docs.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        onRowClick={(r) => setOpenId(r.id)} empty={{ title: t('docs.empty.title'), description: t('docs.empty.description') }} />
      {registering && <RegisterDialog onClose={() => setRegistering(false)} onDone={(id) => { setRegistering(false); setOpenId(id); }} />}
      {openId && <DocDialog id={openId} canEdit={canEdit} onClose={() => setOpenId(null)} />}
    </div>
  );
}

function RegisterDialog({ onClose, onDone }: { onClose: () => void; onDone: (id: string) => void }) {
  const { t } = useTranslation('fx');
  const queryClient = useQueryClient();
  const { data: currencies } = useCurrencies();
  const [f, setF] = useState({ docType: 'PurchaseInvoice' as DocType, docId: '', currencyCode: 'USD', mode: 'rate' as 'rate' | 'foreign', value: '', search: '' });
  const [error, setError] = useState('');
  const { data: candidates } = useQuery({
    queryKey: ['fx', 'candidates', f.docType, f.search],
    queryFn: async () => (await api.get<Array<{ id: string; invoiceNumber: string; date: string; partyName: string; grandTotal: Num }>>(`${FX_BASE}/documents/candidates`,
      { params: { docType: f.docType, search: f.search || undefined } })).data,
  });
  const picked = candidates?.find((c) => c.id === f.docId);
  const { data: rate } = useRateOn(f.currencyCode, picked?.date ?? '');
  const effectiveRate = f.mode === 'rate' ? (f.value ? Number(f.value) : num(rate?.rate)) : (f.value && picked ? num(picked.grandTotal) / Number(f.value) : 0);
  const foreign = picked && effectiveRate > 0 ? num(picked.grandTotal) / effectiveRate : 0;
  const save = useMutation({
    mutationFn: async () => (await api.post<FxDocDetail>(`${FX_BASE}/documents`, {
      docType: f.docType, docId: f.docId, currencyCode: f.currencyCode,
      rate: f.mode === 'rate' && f.value ? Number(f.value) : null, foreignTotal: f.mode === 'foreign' && f.value ? Number(f.value) : null,
    })).data,
    onSuccess: (d) => { toast.success(t('docs.registered', { number: d.docNumber })); queryClient.invalidateQueries({ queryKey: ['fx'] }); onDone(d.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('docs.register')}</DialogTitle>
          <DialogDescription>{t('docs.registerDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('docs.type')} required>
              {(control) => (
                <Select value={f.docType} onValueChange={(v) => setF({ ...f, docType: v as DocType, docId: '' })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{(['PurchaseInvoice', 'SalesInvoice'] as const).map((d) => <SelectItem key={d} value={d}>{t(`docTypes.${d}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('docs.currency')} required>
              {(control) => (
                <Select value={f.currencyCode} onValueChange={(v) => setF({ ...f, currencyCode: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{(currencies ?? []).filter((c) => c.isActive && c.code !== 'IDR').map((c) => <SelectItem key={c.code} value={c.code}>{c.code} · {c.name}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <ComboboxField label={t('docs.invoice')} required value={f.docId} onSearchChange={(q) => setF((x) => ({ ...x, search: q }))}
            options={(candidates ?? []).map((c) => ({ value: c.id, label: `${c.invoiceNumber} · ${c.partyName} · ${formatRupiah(c.grandTotal)}` }))}
            onChange={(v) => setF({ ...f, docId: v })} placeholder={t('docs.invoicePlaceholder')} />
          <Field label={t('docs.basis')}>
            {(control) => (
              <Select value={f.mode} onValueChange={(v) => setF({ ...f, mode: v as 'rate' | 'foreign', value: '' })}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value="rate">{t('docs.byRate')}</SelectItem>
                  <SelectItem value="foreign">{t('docs.byForeign')}</SelectItem>
                </SelectContent>
              </Select>
            )}
          </Field>
          <Field label={f.mode === 'rate' ? t('docs.rate') : t('docs.foreignTotal', { code: f.currencyCode })}
            hint={f.mode === 'rate' && picked ? (rate?.found ? t('docs.rateFromTable', { rate: rateText(rate.rate), date: formatDate(rate.rateDate) }) : t('docs.noRate')) : undefined}>
            <NumberInput min={0} step="any" value={f.value} onChange={(e) => setF({ ...f, value: e.target.value })}
              placeholder={f.mode === 'rate' && rate?.found ? String(num(rate.rate)) : ''} />
          </Field>
          {picked && effectiveRate > 0 && (
            <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('docs.summary', { idr: formatRupiah(picked.grandTotal), fc: fc(f.currencyCode, foreign), rate: rateText(effectiveRate) })}</p>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.docId || effectiveRate <= 0 || save.isPending}>{t('docs.registerConfirm')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function DocDialog({ id, canEdit, onClose }: { id: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('fx');
  const queryClient = useQueryClient();
  const { data: doc } = useQuery({ queryKey: ['fx', 'document', id], queryFn: async () => (await api.get<FxDocDetail>(`${FX_BASE}/documents/${id}`)).data });
  const { data: accounts } = useCashAccounts();
  const [f, setF] = useState({ date: todayIso(), foreignAmount: '', rate: '', accountId: '' });
  const [error, setError] = useState('');
  const [unmarking, setUnmarking] = useState(false);
  const { data: rate } = useRateOn(doc?.currencyCode ?? '', f.date);
  const payRate = f.rate ? Number(f.rate) : num(rate?.rate);
  const amount = f.foreignAmount ? Number(f.foreignAmount) : num(doc?.foreignOutstanding);
  const diff = doc ? amount * (payRate - num(doc.rate)) * (doc.docType === 'SalesInvoice' ? 1 : -1) : 0;
  const accountId = f.accountId || accounts?.[0]?.id || '';
  const canSettle = canEdit && can('payment', 'edit') && doc && num(doc.foreignOutstanding) > 0.005;
  const settle = useMutation({
    mutationFn: () => api.post(`${FX_BASE}/documents/${id}/settle`, { date: f.date, foreignAmount: amount, rate: f.rate ? Number(f.rate) : null, accountId }),
    onSuccess: () => { toast.success(t('detail.settled')); setError(''); setF({ ...f, foreignAmount: '', rate: '' });
      queryClient.invalidateQueries({ queryKey: ['fx'] }); queryClient.invalidateQueries({ queryKey: ['payments'] }); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const unmark = useMutation({
    mutationFn: () => api.delete(`${FX_BASE}/documents/${id}`),
    onSuccess: () => { toast.success(t('detail.unregistered')); queryClient.invalidateQueries({ queryKey: ['fx'] }); onClose(); },
    onError: (err) => { setUnmarking(false); setError(errorMessage(err, t('common.failed'))); },
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !settle.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{doc ? `${doc.docNumber} · ${doc.partyName}` : t('detail.loading')}</DialogTitle>
          <DialogDescription>
            {doc ? t('detail.summary', { total: fc(doc.currencyCode, doc.foreignTotal), rate: rateText(doc.rate), idr: formatRupiah(doc.idrTotal),
              open: fc(doc.currencyCode, doc.foreignOutstanding) }) : ' '}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <ScrollRegion label={t('detail.history')} className="border border-border">
            <table className="w-full min-w-[640px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} text-left`}>{t('detail.cols.date')}</th>
                  <th className={`${th} text-right`}>{t('detail.cols.amount')}</th>
                  <th className={`${th} text-right`}>{t('detail.cols.rate')}</th>
                  <th className={`${th} text-right`}>{t('detail.cols.idr')}</th>
                  <th className={`${th} text-right`}>{t('detail.cols.gain')}</th>
                </tr>
              </thead>
              <tbody>
                {(doc?.settlements ?? []).map((s) => (
                  <tr key={s.id} className="border-t border-border">
                    <td className="px-2 py-1.5">{formatDate(s.date)}<span className="block font-mono text-xs text-muted-foreground">{s.paymentNumber}{s.journalNumber ? ` · ${s.journalNumber}` : ''}</span></td>
                    <td className="num px-2 py-1.5 text-right">{doc ? fc(doc.currencyCode, s.foreignAmount) : ''}</td>
                    <td className="num px-2 py-1.5 text-right">{rateText(s.rate)}</td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(s.idrAtPaymentRate)}</td>
                    <td className={cn('num px-2 py-1.5 text-right', num(s.fxGain) < 0 ? 'text-danger-text' : num(s.fxGain) > 0 && 'text-success-text')}>{formatRupiah(s.fxGain)}</td>
                  </tr>
                ))}
                {(doc?.settlements.length ?? 0) === 0 && <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('detail.noSettlements')}</td></tr>}
              </tbody>
            </table>
          </ScrollRegion>
          {canSettle && doc && (
            <section aria-label={t('detail.settleTitle')} className="space-y-3 rounded-md border border-border p-3">
              <p className="text-sm font-medium">{t('detail.settleTitle')}</p>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <Field label={t('detail.cols.date')} required><DateInput value={f.date} onChange={(v) => setF({ ...f, date: v })} /></Field>
                <Field label={t('detail.amountLabel', { code: doc.currencyCode })} required hint={t('detail.amountHint')}>
                  <NumberInput min={0} step="any" value={f.foreignAmount} placeholder={String(num(doc.foreignOutstanding))} onChange={(e) => setF({ ...f, foreignAmount: e.target.value })} />
                </Field>
                <Field label={t('detail.payRate')} hint={rate?.found ? t('docs.rateFromTable', { rate: rateText(rate.rate), date: formatDate(rate.rateDate) }) : t('docs.noRate')}>
                  <NumberInput min={0} step="any" value={f.rate} placeholder={rate?.found ? String(num(rate.rate)) : ''} onChange={(e) => setF({ ...f, rate: e.target.value })} />
                </Field>
                <Field label={doc.docType === 'SalesInvoice' ? t('detail.toAccount') : t('detail.fromAccount')} required>
                  {(control) => (
                    <Select value={accountId} onValueChange={(v) => setF({ ...f, accountId: v })}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{(accounts ?? []).map((a) => <SelectItem key={a.id} value={a.id}>{a.accountNumber} · {a.name}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
              </div>
              {payRate > 0 && (
                <p className={cn('rounded-md px-3 py-2 text-sm', diff < 0 ? 'bg-danger-subtle text-danger-text' : 'bg-muted/50')}>
                  {t('detail.preview', { idr: formatRupiah(amount * payRate), book: formatRupiah(amount * num(doc.rate)) })}{' '}
                  {Math.abs(diff) >= 0.005 && t(diff > 0 ? 'detail.gain' : 'detail.loss', { amount: formatRupiah(Math.abs(diff)) })}
                </p>
              )}
            </section>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {canEdit && doc && doc.settlements.length === 0 && (
            <Button variant="ghost" className="text-danger-text sm:mr-auto" onClick={() => setUnmarking(true)} disabled={unmark.isPending}>{t('detail.unregister')}</Button>
          )}
          <Button variant="outline" onClick={onClose} disabled={settle.isPending}>{t('common.close')}</Button>
          {canSettle && <Button onClick={() => settle.mutate()} disabled={settle.isPending || payRate <= 0 || amount <= 0 || !accountId}>{t('detail.settle')}</Button>}
        </OverlayFooter>
      </DialogContent>
      <ConfirmDialog open={unmarking} onOpenChange={setUnmarking} tone="danger" title={t('detail.unregisterTitle')} description={t('detail.unregisterDescription')}
        confirmLabel={t('detail.unregister')} loading={unmark.isPending} onConfirm={() => unmark.mutateAsync()} />
    </Dialog>
  );
}
