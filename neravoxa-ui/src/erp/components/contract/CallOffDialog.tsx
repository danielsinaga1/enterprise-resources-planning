/**
 * PO call-off dari kontrak pasokan: isi kuantitas per baris kontrak (harga, satuan, dan barang mengikuti kontrak).
 * Server memeriksa ulang sisa komitmen, plafon, masa berlaku, dan pemasok; PO bisa disimpan Draft atau langsung diajukan.
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { useNavigate } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { useWarehouseOptions } from '@/components/toll/common';
import { KTR_BASE, KTR_KEY, errorMessage, n, todayIso, type ContractDetail } from './common';

const NONE = '__none__';
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const toNum = (v: string) => Number(v.replace(',', '.'));

export default function CallOffDialog({ contract: c, onClose }: { contract: ContractDetail; onClose: () => void }) {
  const { t } = useTranslation('contract');
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const { data: warehouses } = useWarehouseOptions();
  const today = todayIso();
  const [f, setF] = useState({
    date: today >= c.startDate && today <= c.endDate ? today : '',
    expectedDeliveryDate: '',
    warehouseId: '',
    taxPct: String(n(c.taxPct)),
    notes: '',
  });
  const [qty, setQty] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  const set = (patch: Partial<typeof f>) => setF((prev) => ({ ...prev, ...patch }));

  const picked = c.lines.filter((l) => (qty[l.id] ?? '').trim() !== '' && toNum(qty[l.id]) > 0);
  const subtotal = picked.reduce((s, l) => s + toNum(qty[l.id]) * n(l.rate), 0);
  const tax = subtotal * (toNum(f.taxPct || '0') / 100);
  const overRemaining = (id: string) => {
    const l = c.lines.find((x) => x.id === id);
    return !!l && l.remainingQty != null && toNum(qty[id] ?? '0') > n(l.remainingQty) + 0.0005;
  };
  const capLeft = c.totals.capRemaining != null ? n(c.totals.capRemaining) : null;
  const overCap = capLeft != null && subtotal > capLeft + 0.005;
  const outside = !!f.date && (f.date < c.startDate || f.date > c.endDate);

  const save = useMutation({
    mutationFn: async (saveAs: 'draft' | 'submit') => (await api.post<{ id: string; poNumber: string; status: string; approvalRequestId?: string | null }>(
      `${KTR_BASE}/${c.id}/purchase-orders`, {
        date: f.date,
        expectedDeliveryDate: f.expectedDeliveryDate || null,
        warehouseId: f.warehouseId || null,
        taxPct: f.taxPct.trim() === '' ? null : toNum(f.taxPct),
        notes: f.notes.trim() || null,
        saveAs,
        items: picked.map((l) => ({ contractLineId: l.id, quantity: toNum(qty[l.id]) })),
      })).data,
    onSuccess: (po, saveAs) => {
      queryClient.invalidateQueries({ queryKey: [KTR_KEY] });
      queryClient.invalidateQueries({ queryKey: ['purchase-orders'] });
      const msg = saveAs === 'draft' ? t('callOff.toastDraft', { number: po.poNumber })
        : po.approvalRequestId ? t('callOff.toastApproval', { number: po.poNumber }) : t('callOff.toastOrdered', { number: po.poNumber });
      toast.success(msg, { action: { label: t('callOff.openPo'), onClick: () => navigate(`/purchase-orders?po=${po.id}`) } });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = !!f.date && !outside && picked.length > 0;

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('callOff.title', { number: c.contractNumber })}</DialogTitle>
          <DialogDescription>{t('callOff.description', { supplier: c.partyName, from: formatDate(c.startDate), to: formatDate(c.endDate) })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4 [&>*]:min-w-0">
          <div className="grid min-w-0 grid-cols-2 gap-3 sm:grid-cols-4">
            <Field label={t('callOff.date')} required error={outside ? t('callOff.outside') : undefined}>
              <DateInput value={f.date} onChange={(v) => set({ date: v })} />
            </Field>
            <Field label={t('callOff.deliveryDate')}><DateInput value={f.expectedDeliveryDate} onChange={(v) => set({ expectedDeliveryDate: v })} /></Field>
            <ComboboxField label={t('callOff.warehouse')} value={f.warehouseId || NONE}
              options={[{ value: NONE, label: t('callOff.noWarehouse') }, ...(warehouses ?? []).map((w) => ({ value: w.value, label: w.label }))]}
              onChange={(v) => set({ warehouseId: v === NONE ? '' : v })} placeholder={t('callOff.noWarehouse')} />
            <Field label={t('callOff.taxPct')}><NumberInput min={0} max={100} step="any" value={f.taxPct} onChange={(e) => set({ taxPct: e.target.value })} /></Field>
          </div>
          <section aria-labelledby="ktr-calloff-lines" className="min-w-0 space-y-2">
            <div>
              <h3 id="ktr-calloff-lines" className="text-sm font-medium">{t('callOff.lines')}</h3>
              <p className="text-xs text-muted-foreground">{t('callOff.linesHint')}</p>
            </div>
            <ScrollRegion label={t('callOff.lines')} className="relative border border-border">
              <table className="w-full min-w-[36rem] text-sm">
                <thead className="bg-muted/50">
                  <tr>
                    <th scope="col" className={`${th} text-left`}>{t('lines.description')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('lines.remaining')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('lines.price')}</th>
                    <th scope="col" className={`${th} w-36 text-right`}>{t('callOff.qty')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('callOff.amount')}</th>
                  </tr>
                </thead>
                <tbody>
                  {c.lines.map((l) => {
                    const full = l.remainingQty != null && n(l.remainingQty) <= 0;
                    const over = overRemaining(l.id);
                    const v = qty[l.id] ?? '';
                    return (
                      <tr key={l.id} className="border-t border-border align-top">
                        <th scope="row" className="px-2 py-1.5 text-left font-normal">
                          <span className="block">{l.description}</span>
                          <span className="block text-xs text-muted-foreground">{l.itemCode ?? t('callOff.noItem')} · {l.unit}</span>
                        </th>
                        <td className={cn('num px-2 py-1.5 text-right', full && 'text-warning-text')}>
                          {l.remainingQty == null ? t('lines.open') : formatNumber(l.remainingQty, { maxDecimals: 3 })}
                        </td>
                        <td className="num px-2 py-1.5 text-right">{formatRupiah(l.rate)}</td>
                        <td className="px-2 py-1.5">
                          <Field label={t('callOff.qtyFor', { description: l.description })} hideLabel error={over ? t('callOff.overRemaining') : undefined}>
                            <NumberInput min={0} step="any" value={v} disabled={full} className="num text-right"
                              onChange={(e) => setQty((prev) => ({ ...prev, [l.id]: e.target.value }))} />
                          </Field>
                        </td>
                        <td className="num px-2 py-1.5 text-right">{v && toNum(v) > 0 ? formatRupiah(toNum(v) * n(l.rate)) : '—'}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </ScrollRegion>
            <dl className="ml-auto grid w-full max-w-xs grid-cols-[1fr_auto] gap-x-4 gap-y-1 text-sm">
              <dt className="text-muted-foreground">{t('callOff.subtotal')}</dt><dd className="num text-right">{formatRupiah(subtotal)}</dd>
              <dt className="text-muted-foreground">{t('callOff.tax', { pct: formatNumber(toNum(f.taxPct || '0'), { maxDecimals: 2 }) })}</dt><dd className="num text-right">{formatRupiah(tax)}</dd>
              <dt className="font-medium">{t('callOff.total')}</dt><dd className="num text-right font-semibold">{formatRupiah(subtotal + tax)}</dd>
            </dl>
            {capLeft != null && (
              <p className={cn('text-xs', overCap ? 'font-medium text-danger-text' : 'text-muted-foreground')}>
                {t(overCap ? 'callOff.overCap' : 'callOff.capLeft', { amount: formatRupiah(capLeft) })}
              </p>
            )}
          </section>
          <Field label={t('callOff.notes')}>
            <Input value={f.notes} maxLength={2000} onChange={(e) => set({ notes: e.target.value })} placeholder={t('callOff.notesPlaceholder', { number: c.contractNumber })} />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="ghost" className="mr-auto" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button variant="outline" onClick={() => { setError(''); save.mutate('draft'); }} disabled={!valid || save.isPending}>
            {save.isPending && save.variables === 'draft' ? t('common.saving') : t('callOff.saveDraft')}
          </Button>
          <Button onClick={() => { setError(''); save.mutate('submit'); }} disabled={!valid || save.isPending}>
            {save.isPending && save.variables === 'submit' ? t('common.saving') : t('callOff.submit')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
