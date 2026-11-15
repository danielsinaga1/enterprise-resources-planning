/**
 * Permintaan penawaran (RFQ): daftar, tabel perbandingan harga per pemasok (termurah ditandai), catat penawaran,
 * tentukan pemenang per baris (manual / otomatis termurah), lalu buat PO per pemasok pemenang.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Award, Ban, ShoppingCart, Trophy } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import { RFQ_BASE, STATUS_TONE, errorMessage, money, num, qty, todayIso, type RfqDetail, type RfqRow } from './common';

const FILTER_KEYS = ['status'] as const;

export default function RfqTab({ canEdit, canOrder, openId, onOpen }: {
  canEdit: boolean; canOrder: boolean; openId: string | null; onOpen: (id: string | null) => void;
}) {
  const { t } = useTranslation('requisition');
  const list = useListState({ filters: FILTER_KEYS });
  const query = useQuery({
    queryKey: ['requisition', 'rfqs', list.params],
    queryFn: async () => (await api.get<Paginated<RfqRow>>(RFQ_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<RfqRow>[]>(
    () => [
      {
        id: 'number',
        header: t('rfq.columns.number'),
        cell: ({ row }) => (
          <div className="flex flex-col items-start gap-0.5">
            <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.rfqNumber}</DocumentLink>
            <span className="text-xs text-muted-foreground">{row.original.prNumber ?? ''}</span>
          </div>
        ),
      },
      { id: 'date', header: t('rfq.columns.date'), meta: { hideBelow: 'sm', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.date) },
      { id: 'due', header: t('rfq.columns.due'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => (row.original.dueDate ? formatDate(row.original.dueDate) : '—') },
      { id: 'quotes', header: t('rfq.columns.quotes'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{row.original.quotedCount}/{row.original.supplierCount}</span> },
      { id: 'status', header: t('common.status'),
        cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`rfqStatus.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} /> },
    ],
    [t, onOpen],
  );
  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('rfq.searchPlaceholder')}
        status={{ options: ['Open', 'Awarded', 'Cancelled'].map((s) => ({ value: s, label: t(`rfqStatus.${s}`) })) }} />
      <p className="text-sm text-muted-foreground">{t('rfq.hint')}</p>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('rfq.tableLabel')}
        itemLabel={t('rfq.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)}
        empty={{ title: t('rfq.empty.title'), description: t('rfq.empty.description') }}
      />
      {openId && <RfqDetailDialog id={openId} canEdit={canEdit} canOrder={canOrder} onClose={() => onOpen(null)} />}
    </div>
  );
}

function RfqDetailDialog({ id, canEdit, canOrder, onClose }: { id: string; canEdit: boolean; canOrder: boolean; onClose: () => void }) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const key = ['requisition', 'rfq', id];
  const { data } = useQuery({ queryKey: key, queryFn: async () => (await api.get<RfqDetail>(`${RFQ_BASE}/${id}`)).data });
  const [quoteFor, setQuoteFor] = useState<string | null>(null);
  const [poOpen, setPoOpen] = useState(false);
  const [cancelOpen, setCancelOpen] = useState(false);
  const [adding, setAdding] = useState('');
  const partyPicker = usePartyPicker({ type: 'Supplier', activeOnly: true });
  const done = (d: RfqDetail) => {
    queryClient.setQueryData(key, d);
    queryClient.invalidateQueries({ queryKey: ['requisition'] });
  };
  const award = useMutation({
    mutationFn: async (body: object) => (await api.put<RfqDetail>(`${RFQ_BASE}/${id}/award`, body)).data,
    onSuccess: (d) => { done(d); toast.success(t('rfq.awardSaved')); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const addSupplier = useMutation({
    mutationFn: async (partyId: string) => (await api.post<RfqDetail>(`${RFQ_BASE}/${id}/suppliers`, { partyId })).data,
    onSuccess: (d) => { done(d); setAdding(''); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const cancel = useMutation({
    mutationFn: async () => (await api.post<RfqDetail>(`${RFQ_BASE}/${id}/cancel`)).data,
    onSuccess: (d) => { done(d); toast.success(t('rfq.cancelled')); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const open = data?.status === 'Open' && canEdit;
  const supplierName = (sid: string | null) => data?.suppliers.find((s) => s.id === sid)?.partyName ?? '—';
  const awardedCount = (data?.items ?? []).filter((i) => i.awardedSupplierId && !i.purchaseOrderId).length;

  return (
    <>
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent size="doc" className={dialogShellClass}>
          <OverlayHeader>
            <DialogTitle>{data ? `${data.rfqNumber}${data.prNumber ? ` · ${data.prNumber}` : ''}` : '…'}</DialogTitle>
            <DialogDescription>
              {data ? `${t(`rfqStatus.${data.status}`)} · ${formatDate(data.date)}${data.dueDate ? ` · ${t('rfq.dueOn', { date: formatDate(data.dueDate) })}` : ''}` : ''}
            </DialogDescription>
          </OverlayHeader>
          <OverlayBody className="gap-4">
            {data && (
              <>
                <div className="overflow-x-auto rounded-md border border-border">
                  <table className="w-full text-sm">
                    <thead className="bg-muted/50 text-xs text-muted-foreground">
                      <tr>
                        <th className="px-2 py-1.5 text-left">{t('form.item')}</th>
                        {data.suppliers.map((s) => (
                          <th key={s.id} className="px-2 py-1.5 text-right align-bottom">
                            <span className="block font-medium text-foreground">{s.partyName}</span>
                            <StatusBadge status={s.status} label={t(`supplierStatus.${s.status}`)} tone={STATUS_TONE[s.status]} />
                            {s.leadDays != null && <span className="block">{t('rfq.leadDays', { count: s.leadDays })}</span>}
                            {open && <Button variant="link" size="sm" className="h-auto p-0 text-xs" onClick={() => setQuoteFor(s.id)}>{t('rfq.enterQuote')}</Button>}
                          </th>
                        ))}
                        <th className="px-2 py-1.5 text-left">{t('rfq.winner')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {data.items.map((i) => (
                        <tr key={i.id} className="border-t border-border align-top">
                          <td className="px-2 py-1.5">{i.itemName}<span className="block text-xs text-muted-foreground">{qty(i.quantity)} {i.unit}</span></td>
                          {data.suppliers.map((s) => {
                            const quote = i.quotes.find((x) => x.rfqSupplierId === s.id);
                            const lowest = i.lowestSupplierId === s.id;
                            return (
                              <td key={s.id} className={cn('num px-2 py-1.5 text-right', lowest && 'bg-success-subtle font-semibold')}>
                                {quote ? (
                                  <>
                                    {money(quote.unitPrice)}
                                    <span className="block text-xs font-normal text-muted-foreground">{money(quote.amount)}{num(quote.taxPct) > 0 ? ` · PPN ${num(quote.taxPct)}%` : ''}</span>
                                  </>
                                ) : '—'}
                              </td>
                            );
                          })}
                          <td className="px-2 py-1">
                            {i.purchaseOrderId ? (
                              <span className="text-sm">{supplierName(i.awardedSupplierId)}<span className="block text-xs text-muted-foreground">{i.poNumber}</span></span>
                            ) : open ? (
                              <Select value={i.awardedSupplierId ?? NONE_VALUE}
                                onValueChange={(v) => award.mutate({ awards: [{ rfqItemId: i.id, rfqSupplierId: !v || v === NONE_VALUE ? null : v }] })}>
                                <SelectTrigger className="h-8 min-w-36" aria-label={t('rfq.winnerFor', { item: i.itemName })}><SelectValue /></SelectTrigger>
                                <SelectContent>
                                  <SelectItem value={NONE_VALUE}>{t('rfq.noWinner')}</SelectItem>
                                  {i.quotes.map((x) => <SelectItem key={x.rfqSupplierId} value={x.rfqSupplierId}>{supplierName(x.rfqSupplierId)}</SelectItem>)}
                                </SelectContent>
                              </Select>
                            ) : <span className="text-sm">{i.awardedSupplierId ? supplierName(i.awardedSupplierId) : '—'}</span>}
                          </td>
                        </tr>
                      ))}
                      <tr className="border-t border-border bg-muted/40 font-semibold">
                        <td className="px-2 py-1.5">{t('rfq.quotedTotal')}</td>
                        {data.suppliers.map((s) => <td key={s.id} className="num px-2 py-1.5 text-right">{s.quotedTotal != null ? money(s.quotedTotal) : '—'}</td>)}
                        <td />
                      </tr>
                    </tbody>
                  </table>
                </div>
                {open && (
                  <div className="flex flex-wrap items-end gap-3">
                    <div className="w-72">
                      <ComboboxField label={t('rfq.addSupplier')} {...partyPicker.pickerProps} value={adding}
                        onChange={(v) => { setAdding(v); if (v) addSupplier.mutate(v); }} placeholder={t('form.supplierPlaceholder')} />
                    </div>
                    <p className="text-xs text-muted-foreground">{t('rfq.lowestHint')}</p>
                  </div>
                )}
                {data.createdPurchaseOrders && data.createdPurchaseOrders.length > 0 && (
                  <p className="text-sm text-success-text">{t('rfq.created', { list: data.createdPurchaseOrders.map((p) => `${p.poNumber} (${p.partyName})`).join(', ') })}</p>
                )}
              </>
            )}
          </OverlayBody>
          <OverlayFooter className="flex-wrap">
            <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
            {open && (
              <>
                <Button variant="outline" onClick={() => setCancelOpen(true)}><Ban aria-hidden />{t('rfq.cancel')}</Button>
                <Button variant="outline" onClick={() => award.mutate({ auto: true })} disabled={award.isPending}><Trophy aria-hidden />{t('rfq.autoAward')}</Button>
                {canOrder && <Button onClick={() => setPoOpen(true)} disabled={awardedCount === 0}><ShoppingCart aria-hidden />{t('rfq.createPo', { count: awardedCount })}</Button>}
              </>
            )}
          </OverlayFooter>
        </DialogContent>
      </Dialog>
      {quoteFor && data && <QuoteDialog rfq={data} supplierId={quoteFor} onClose={() => setQuoteFor(null)} onSaved={done} />}
      {poOpen && data && <RfqPoDialog rfq={data} onClose={() => setPoOpen(false)} onSaved={(d) => { done(d); setPoOpen(false); }} />}
      <ConfirmDialog open={cancelOpen} onOpenChange={setCancelOpen} title={t('rfq.cancelTitle')} description={t('rfq.cancelDescription', { number: data?.rfqNumber ?? '' })}
        confirmLabel={t('rfq.cancel')} tone="danger" loading={cancel.isPending}
        onConfirm={async () => { await cancel.mutateAsync(); setCancelOpen(false); }} />
    </>
  );
}

function QuoteDialog({ rfq, supplierId, onClose, onSaved }: { rfq: RfqDetail; supplierId: string; onClose: () => void; onSaved: (d: RfqDetail) => void }) {
  const { t } = useTranslation('requisition');
  const sup = rfq.suppliers.find((s) => s.id === supplierId);
  const [f, setF] = useState({
    quoteRef: sup?.quoteRef ?? '', quoteDate: sup?.quoteDate ?? todayIso(), validUntil: sup?.validUntil ?? '',
    leadDays: sup?.leadDays != null ? String(sup.leadDays) : '', paymentTermDays: sup?.paymentTermDays != null ? String(sup.paymentTermDays) : '',
    notes: sup?.notes ?? '',
  });
  const [prices, setPrices] = useState<Record<string, { price: string; tax: string; on: boolean }>>(() => Object.fromEntries(rfq.items.map((i) => {
    const q = i.quotes.find((x) => x.rfqSupplierId === supplierId);
    return [i.id, { price: q ? String(num(q.unitPrice)) : '', tax: q ? String(num(q.taxPct)) : '', on: !!q || i.quotes.length === 0 }];
  })));
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async (declined: boolean) => (await api.put<RfqDetail>(`${RFQ_BASE}/${rfq.id}/suppliers/${supplierId}`, {
      ...f, quoteDate: f.quoteDate || null, validUntil: f.validUntil || null,
      leadDays: f.leadDays ? Number(f.leadDays) : null, paymentTermDays: f.paymentTermDays ? Number(f.paymentTermDays) : null,
      declined,
      prices: declined ? [] : rfq.items.filter((i) => prices[i.id].on && prices[i.id].price !== '').map((i) => ({
        rfqItemId: i.id, unitPrice: Number(prices[i.id].price), taxPct: prices[i.id].tax ? Number(prices[i.id].tax) : 0,
      })),
    })).data,
    onSuccess: (d) => { toast.success(t('rfq.quoteSaved')); onSaved(d); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const set = <K extends keyof typeof f>(k: K, v: (typeof f)[K]) => setF((prev) => ({ ...prev, [k]: v }));
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('rfq.quoteTitle', { name: sup?.partyName ?? '' })}</DialogTitle>
          <DialogDescription>{t('rfq.quoteDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-3">
            <Field label={t('rfq.quoteRef')}><Input value={f.quoteRef} onChange={(e) => set('quoteRef', e.target.value)} /></Field>
            <Field label={t('rfq.quoteDate')}><DateInput value={f.quoteDate} onChange={(v) => set('quoteDate', v)} /></Field>
            <Field label={t('rfq.validUntil')}><DateInput value={f.validUntil} onChange={(v) => set('validUntil', v)} /></Field>
            <Field label={t('rfq.lead')}><NumberInput min={0} step={1} value={f.leadDays} onChange={(e) => set('leadDays', e.target.value)} /></Field>
            <Field label={t('toPo.term')}><NumberInput min={0} max={365} step={1} value={f.paymentTermDays} onChange={(e) => set('paymentTermDays', e.target.value)} /></Field>
            <Field label={t('common.notes')}><Input value={f.notes} onChange={(e) => set('notes', e.target.value)} /></Field>
          </div>
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <thead className="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th className="w-9 px-2 py-1.5" />
                  <th className="px-2 py-1.5 text-left">{t('form.item')}</th>
                  <th className="w-40 px-2 py-1.5 text-right">{t('rfq.unitPrice')}</th>
                  <th className="w-24 px-2 py-1.5 text-right">{t('toPo.tax')}</th>
                </tr>
              </thead>
              <tbody>
                {rfq.items.map((i) => (
                  <tr key={i.id} className="border-t border-border">
                    <td className="px-2 py-1.5">
                      <Checkbox aria-label={i.itemName} checked={prices[i.id].on}
                        onCheckedChange={(on: boolean) => setPrices((p) => ({ ...p, [i.id]: { ...p[i.id], on } }))} />
                    </td>
                    <td className="px-2 py-1.5">{i.itemName}<span className="block text-xs text-muted-foreground">{qty(i.quantity)} {i.unit}</span></td>
                    <td className="px-2 py-1"><NumberInput aria-label={t('rfq.unitPrice')} min={0} step="any" disabled={!prices[i.id].on} value={prices[i.id].price}
                      onChange={(e) => setPrices((p) => ({ ...p, [i.id]: { ...p[i.id], price: e.target.value } }))} /></td>
                    <td className="px-2 py-1"><NumberInput aria-label={t('toPo.tax')} min={0} max={100} step="any" disabled={!prices[i.id].on} value={prices[i.id].tax}
                      onChange={(e) => setPrices((p) => ({ ...p, [i.id]: { ...p[i.id], tax: e.target.value } }))} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button variant="outline" onClick={() => save.mutate(true)} disabled={save.isPending}>{t('rfq.declined')}</Button>
          <Button onClick={() => save.mutate(false)} disabled={save.isPending}><Award aria-hidden />{t('rfq.saveQuote')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function RfqPoDialog({ rfq, onClose, onSaved }: { rfq: RfqDetail; onClose: () => void; onSaved: (d: RfqDetail) => void }) {
  const { t } = useTranslation('requisition');
  const [date, setDate] = useState(todayIso());
  const [expected, setExpected] = useState('');
  const [saveAs, setSaveAs] = useState<'draft' | 'submit'>('draft');
  const [error, setError] = useState('');
  const create = useMutation({
    mutationFn: async () => (await api.post<RfqDetail>(`${RFQ_BASE}/${rfq.id}/purchase-orders`, { date, expectedDeliveryDate: expected || null, saveAs })).data,
    onSuccess: (d) => { toast.success(t('rfq.poDone', { count: d.createdPurchaseOrders?.length ?? 0 })); onSaved(d); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const groups = new Map<string, number>();
  rfq.items.filter((i) => i.awardedSupplierId && !i.purchaseOrderId).forEach((i) => groups.set(i.awardedSupplierId!, (groups.get(i.awardedSupplierId!) ?? 0) + 1));
  return (
    <Dialog open onOpenChange={(o) => !o && !create.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('rfq.poTitle')}</DialogTitle>
          <DialogDescription>{t('rfq.poDescription', { count: groups.size })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <ul className="text-sm">
            {[...groups.entries()].map(([sid, n]) => (
              <li key={sid}>{rfq.suppliers.find((s) => s.id === sid)?.partyName} · {t('rfq.lines', { count: n })}</li>
            ))}
          </ul>
          <Field label={t('toPo.date')} required><DateInput value={date} onChange={setDate} /></Field>
          <Field label={t('toPo.expected')} hint={t('rfq.expectedHint')}><DateInput value={expected} onChange={setExpected} /></Field>
          <Field label={t('toPo.saveAs')}>
            {(control) => (
              <Select value={saveAs} onValueChange={(v) => setSaveAs((v ?? saveAs) as 'draft' | 'submit')}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value="draft">{t('toPo.asDraft')}</SelectItem>
                  <SelectItem value="submit">{t('toPo.asSubmit')}</SelectItem>
                </SelectContent>
              </Select>
            )}
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={!date || groups.size === 0 || create.isPending}>{t('rfq.createPoSubmit', { count: groups.size })}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
