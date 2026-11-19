/** Form sirkuit kanban (dengan saran jumlah kartu) dan detail sirkuit (kartu, pengisian, riwayat, cetak kartu). */
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Pencil, Printer } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatDateTime, formatNumber } from '@/lib/format';
import { cn } from '@/lib/utils';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field, StatusBadge } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { NONE_VALUE, dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions, useWarehouseOptions } from '../toll/common';
import { useBomOptions } from '../manufacturing/common';
import { useDebounced } from '../lotbin/common';
import {
  ALERT_TONE, CARD_CLASS, KB_BASE, REP_TONE, SUPPLIES, documentHref, errorMessage, supplyText,
  type CircuitDetail, type Suggestion, type Supply,
} from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c] as string));
}

/** Kartu kanban siap cetak (2 kolom), satu per kontainer. */
function printCards(c: CircuitDetail, t: (k: string, o?: Record<string, unknown>) => string) {
  const qty = `${formatNumber(c.containerQty, { maxDecimals: 3 })} ${c.unit}`;
  const cards = c.cards.map((k) => `<div class="card"><div class="code">${escapeHtml(k.code)}</div><div class="item">${escapeHtml(c.itemName)}</div>`
    + `<div class="muted">${escapeHtml(c.itemCode)}</div><table><tr><td>${escapeHtml(t('print.qty'))}</td><td><b>${escapeHtml(qty)}</b></td></tr>`
    + `<tr><td>${escapeHtml(t('print.location'))}</td><td>${escapeHtml(c.warehouseName)}</td></tr><tr><td>${escapeHtml(t('print.source'))}</td>`
    + `<td>${escapeHtml(supplyText(c, t))}</td></tr><tr><td>${escapeHtml(t('print.card'))}</td><td>${k.cardNo} / ${c.cardCount}</td></tr></table></div>`).join('');
  const html = `<!doctype html><html><head><meta charset="utf-8"><title>${escapeHtml(c.code)}</title><style>
    body{font:12px system-ui,sans-serif;margin:16px;color:#111}.grid{display:grid;grid-template-columns:1fr 1fr;gap:12px}
    .card{border:2px solid #111;border-radius:6px;padding:12px;page-break-inside:avoid}.code{font:700 22px ui-monospace,monospace;letter-spacing:1px}
    .item{font-size:16px;font-weight:600;margin-top:6px}.muted{color:#555}table{width:100%;margin-top:8px;border-collapse:collapse}
    td{padding:3px 0;vertical-align:top}td:first-child{color:#555;width:38%}</style></head><body><div class="grid">${cards}</div></body></html>`;
  const frame = document.createElement('iframe');
  Object.assign(frame.style, { position: 'fixed', width: '0', height: '0', border: '0' });
  document.body.appendChild(frame);
  const doc = frame.contentWindow?.document;
  if (!doc) return;
  doc.open();
  doc.write(html);
  doc.close();
  setTimeout(() => { frame.contentWindow?.focus(); frame.contentWindow?.print(); setTimeout(() => frame.remove(), 1000); }, 100);
}

export function CircuitForm({ circuit, onClose, onSaved }: { circuit: CircuitDetail | null; onClose: () => void; onSaved: (id: string) => void }) {
  const { t } = useTranslation('kanban');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions(!circuit);
  const { data: warehouses } = useWarehouseOptions();
  const [f, setF] = useState({
    itemId: circuit?.itemId ?? '', warehouseId: circuit?.warehouseId ?? '', supplyType: (circuit?.supplyType ?? 'Purchase') as Supply,
    sourceWarehouseId: circuit?.sourceWarehouseId ?? '', supplierId: circuit?.supplierId ?? '', bomId: circuit?.bomId ?? '',
    containerQty: circuit ? String(circuit.containerQty ?? '') : '', cardCount: String(circuit?.cardCount ?? 2), leadTimeDays: String(circuit?.leadTimeDays ?? 1),
    isActive: circuit?.isActive ?? true, notes: circuit?.notes ?? '',
  });
  const [error, setError] = useState('');
  const { data: boms } = useBomOptions(f.supplyType === 'Production' ? f.itemId : null);
  const supplier = usePartyPicker({ type: 'Supplier', selectedId: f.supplierId || null, activeOnly: true, enabled: f.supplyType === 'Purchase' });
  const sizingKey = useDebounced(`${f.itemId}|${f.warehouseId}|${f.containerQty}|${f.leadTimeDays}`, 400);
  const [sItem, sWh, sQty, sLead] = sizingKey.split('|');
  const sizing = { itemId: sItem, warehouseId: sWh, containerQty: sQty || undefined, leadTimeDays: sLead || undefined };
  const { data: suggestion } = useQuery({
    queryKey: ['kanban', 'suggest', sizing],
    queryFn: async () => (await api.get<Suggestion>(`${KB_BASE}/suggest`, { params: sizing })).data,
    enabled: !!sizing.itemId && !!sizing.warehouseId,
  });
  const save = useMutation({
    mutationFn: async () => {
      const body = { ...f, containerQty: Number(f.containerQty), cardCount: Number(f.cardCount), leadTimeDays: Number(f.leadTimeDays || 0),
        sourceWarehouseId: f.sourceWarehouseId || null, supplierId: f.supplierId || null, bomId: f.bomId || null, notes: f.notes || null };
      return (circuit ? await api.put<CircuitDetail>(`${KB_BASE}/circuits/${circuit.id}`, body) : await api.post<CircuitDetail>(`${KB_BASE}/circuits`, body)).data;
    },
    onSuccess: (d) => { toast.success(t('form.saved', { code: d.code })); queryClient.invalidateQueries({ queryKey: ['kanban'] }); onSaved(d.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{circuit ? t('form.editTitle', { code: circuit.code }) : t('form.newTitle')}</DialogTitle>
          <DialogDescription>{t('form.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {circuit ? (
            <p className="text-sm"><span className="font-medium">{circuit.itemName}</span> · {circuit.warehouseName}</p>
          ) : (
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <ComboboxField label={t('form.item')} required value={f.itemId} onChange={(v) => setF({ ...f, itemId: v, bomId: '' })}
                options={(items ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('form.itemPlaceholder')} />
              <Field label={t('form.warehouse')} required hint={t('form.warehouseHint')}>
                {(control) => (
                  <Select value={f.warehouseId} onValueChange={(v) => setF({ ...f, warehouseId: v })}>
                    <SelectTrigger {...control}><SelectValue placeholder={t('form.pickWarehouse')} /></SelectTrigger>
                    <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
                  </Select>
                )}
              </Field>
            </div>
          )}
          <Field label={t('form.supply')} required>
            {(control) => (
              <Select value={f.supplyType} onValueChange={(v) => setF({ ...f, supplyType: v as Supply })}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>{SUPPLIES.map((s) => <SelectItem key={s} value={s}>{t(`supply.${s}`)}</SelectItem>)}</SelectContent>
              </Select>
            )}
          </Field>
          {f.supplyType === 'Transfer' && (
            <Field label={t('form.source')} required>
              {(control) => (
                <Select value={f.sourceWarehouseId} onValueChange={(v) => setF({ ...f, sourceWarehouseId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('form.pickWarehouse')} /></SelectTrigger>
                  <SelectContent>{(warehouses ?? []).filter((w) => w.value !== f.warehouseId).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          )}
          {f.supplyType === 'Purchase' && (
            <ComboboxField label={t('form.supplier')} {...supplier.pickerProps} value={f.supplierId} onChange={(v) => setF({ ...f, supplierId: v })}
              placeholder={t('form.supplierPlaceholder')} hint={t('form.supplierHint')} />
          )}
          {f.supplyType === 'Production' && (
            <Field label={t('form.bom')} hint={t('form.bomHint')}>
              {(control) => (
                <Select value={f.bomId || NONE_VALUE} onValueChange={(v) => setF({ ...f, bomId: v === NONE_VALUE ? '' : v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('form.defaultBom')}</SelectItem>
                    {(boms ?? []).map((b) => <SelectItem key={b.id} value={b.id}>{b.bomNumber} · v{b.version}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
          )}
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('form.containerQty')} required><NumberInput min={0} step="any" value={f.containerQty} onChange={(e) => setF({ ...f, containerQty: e.target.value })} /></Field>
            <Field label={t('form.cardCount')} required><NumberInput min={1} max={100} step={1} value={f.cardCount} onChange={(e) => setF({ ...f, cardCount: e.target.value })} /></Field>
            <Field label={t('form.leadTime')}><NumberInput min={0} max={365} step={1} value={f.leadTimeDays} onChange={(e) => setF({ ...f, leadTimeDays: e.target.value })} /></Field>
          </div>
          {suggestion && (
            <div className="flex flex-wrap items-center justify-between gap-2 rounded-md bg-muted/50 px-3 py-2 text-sm">
              <span>{t('form.suggestion', { daily: formatNumber(suggestion.dailyUsage, { maxDecimals: 3 }), days: suggestion.basisDays })}
                {suggestion.suggestedCards != null && <> {t('form.suggestedCards', { count: suggestion.suggestedCards })}</>}</span>
              {suggestion.suggestedCards != null && String(suggestion.suggestedCards) !== f.cardCount && (
                <Button size="sm" variant="outline" onClick={() => setF({ ...f, cardCount: String(suggestion.suggestedCards) })}>{t('form.useSuggestion')}</Button>
              )}
            </div>
          )}
          <Field label={t('form.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          {circuit && (
            <label className="flex items-center gap-2 text-sm">
              <Checkbox checked={f.isActive} onCheckedChange={(v) => setF({ ...f, isActive: v === true })} />{t('form.active')}
            </label>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={save.isPending || !f.itemId || !f.warehouseId || !f.containerQty || !f.cardCount}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

export function CircuitDetailDialog({ id, canEdit, onClose }: { id: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('kanban');
  const queryClient = useQueryClient();
  const key = ['kanban', 'circuit', id];
  const { data: c } = useQuery({ queryKey: key, queryFn: async () => (await api.get<CircuitDetail>(`${KB_BASE}/circuits/${id}`)).data });
  const [editing, setEditing] = useState(false);
  const act = useMutation({
    mutationFn: async ({ path, done }: { path: string; done: string }) => ({
      data: (await api.post<CircuitDetail | { circuit: CircuitDetail; replenishment?: { number: string; documentNumber: string } }>(path)).data, done,
    }),
    onSuccess: ({ data, done }) => {
      queryClient.setQueryData(key, 'circuit' in data ? data.circuit : data);
      queryClient.invalidateQueries({ queryKey: ['kanban'], predicate: (q) => q.queryKey[1] !== 'circuit' });
      toast.success('replenishment' in data && data.replenishment
        ? t('actions.replenishedDoc', { number: data.replenishment.number, doc: data.replenishment.documentNumber }) : done);
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  return (
    <>
      <Dialog open={!editing} onOpenChange={(o) => !o && !act.isPending && onClose()}>
        <DialogContent size="lg" className={dialogShellClass}>
          <OverlayHeader>
            <DialogTitle className="flex flex-wrap items-center gap-2">
              {c ? <><span className="font-mono">{c.code}</span><span className="font-normal">· {c.itemName}</span>
                <StatusBadge status={c.alert} label={t(`alert.${c.alert}`)} tone={ALERT_TONE[c.alert]} /></> : t('common.loading')}
            </DialogTitle>
            <DialogDescription>{c ? `${c.warehouseName} · ${supplyText(c, t)}` : ' '}</DialogDescription>
          </OverlayHeader>
          <OverlayBody className="gap-4">
            {c && (
              <>
                <dl className="grid grid-cols-2 gap-x-6 gap-y-2 text-sm sm:grid-cols-4">
                  {[
                    [t('detail.container'), `${formatNumber(c.containerQty, { maxDecimals: 3 })} ${c.unit}`],
                    [t('detail.cards'), t('detail.cardsValue', { full: c.full, total: c.cardCount })],
                    [t('detail.stock'), `${formatNumber(c.stock, { maxDecimals: 3 })} ${c.unit}`],
                    [t('detail.cycle'), c.avgCycleDays != null ? t('detail.days', { days: formatNumber(c.avgCycleDays, { maxDecimals: 1 }) }) : '—'],
                  ].map(([k, v]) => <div key={k}><dt className="text-xs text-muted-foreground">{k}</dt><dd>{v}</dd></div>)}
                </dl>
                <section aria-label={t('detail.cardsTitle')} className="space-y-1.5">
                  <p className="text-sm font-medium">{t('detail.cardsTitle')}</p>
                  <ul className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                    {c.cards.map((k) => (
                      <li key={k.id} className={cn('flex items-center justify-between gap-2 rounded-md border px-3 py-2 text-sm', CARD_CLASS[k.status])}>
                        <div className="min-w-0">
                          <p className="font-mono font-medium">{k.code}</p>
                          <p className="text-xs">{t(`cardStatus.${k.status}`)}
                            {k.status === 'Empty' && k.emptiedAt ? ` · ${formatDateTime(k.emptiedAt)}` : ''}
                            {k.status === 'InProcess' && k.documentNumber ? ` · ${k.documentNumber}` : ''}</p>
                        </div>
                        {canEdit && c.isActive && (
                          k.status === 'Full'
                            ? <Button size="sm" variant="outline" disabled={act.isPending}
                                onClick={() => act.mutate({ path: `${KB_BASE}/cards/${k.id}/empty`, done: t('actions.emptied', { code: k.code }) })}>{t('actions.empty')}</Button>
                            : <Button size="sm" variant="outline" disabled={act.isPending}
                                onClick={() => act.mutate({ path: `${KB_BASE}/cards/${k.id}/fill`, done: t('actions.filled', { code: k.code }) })}>{t('actions.fill')}</Button>
                        )}
                      </li>
                    ))}
                  </ul>
                </section>
                {c.replenishments.length > 0 && (
                  <ScrollRegion label={t('detail.replenishments')} className="relative rounded-md border border-border">
                    <table className="w-full min-w-[620px] text-sm">
                      <thead className="bg-muted/50">
                        <tr>
                          <th className={`${th} text-left`}>{t('reps.cols.number')}</th>
                          <th className={`${th} text-left`}>{t('reps.cols.document')}</th>
                          <th className={`${th} text-right`}>{t('reps.cols.qty')}</th>
                          <th className={`${th} text-left`}>{t('reps.cols.status')}</th>
                          <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
                        </tr>
                      </thead>
                      <tbody>
                        {c.replenishments.map((r) => (
                          <tr key={r.id} className="border-t border-border">
                            <td className="px-2 py-1.5 font-mono text-xs">{r.number}<span className="block font-sans text-muted-foreground">{formatDate(r.date)}</span></td>
                            <td className="px-2 py-1.5"><Link className="text-primary underline-offset-2 hover:underline" to={documentHref(r)}>{r.documentNumber}</Link>
                              <span className="block text-xs text-muted-foreground">{t(`docTypes.${r.documentType}`)}{r.documentStatus ? ` · ${t(`docStatus.${r.documentStatus}`, { defaultValue: r.documentStatus })}` : ''}</span></td>
                            <td className="num px-2 py-1.5 text-right">{formatNumber(r.quantity, { maxDecimals: 3 })} {c.unit}</td>
                            <td className="px-2 py-1.5"><StatusBadge status={r.status} label={t(`repStatus.${r.status}`)} tone={REP_TONE[r.status]} /></td>
                            <td className="whitespace-nowrap px-2 py-1.5 text-right">
                              {canEdit && r.status === 'Open' && (
                                <>
                                  <Button size="sm" variant="outline" disabled={act.isPending}
                                    onClick={() => act.mutate({ path: `${KB_BASE}/replenishments/${r.id}/receive`, done: t('actions.received', { number: r.number }) })}>
                                    {t('actions.receive')}</Button>
                                  <Button size="sm" variant="ghost" className="ml-1" disabled={act.isPending}
                                    onClick={() => act.mutate({ path: `${KB_BASE}/replenishments/${r.id}/cancel`, done: t('actions.cancelled', { number: r.number }) })}>
                                    {t('actions.cancel')}</Button>
                                </>
                              )}
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </ScrollRegion>
                )}
                {c.events.length > 0 && (
                  <details className="text-sm">
                    <summary className="cursor-pointer text-muted-foreground">{t('detail.history')}</summary>
                    <ul className="mt-1.5 space-y-0.5">
                      {c.events.map((e) => (
                        <li key={e.id}>
                          <span className="text-muted-foreground">{formatDateTime(e.at)}</span> · {t('detail.cardNo', { no: e.cardNo })} {t(`events.${e.event}`)}
                          {e.replenishmentNumber ? ` · ${e.replenishmentNumber}` : ''}
                          {e.cycleMinutes != null ? ` · ${t('detail.cycleHours', { hours: formatNumber(e.cycleMinutes / 60, { maxDecimals: 1 }) })}` : ''}
                          {e.byName ? ` · ${e.byName}` : ''}
                        </li>
                      ))}
                    </ul>
                  </details>
                )}
              </>
            )}
          </OverlayBody>
          <OverlayFooter>
            {c && <Button variant="ghost" className="sm:mr-auto" onClick={() => printCards(c, t)}><Printer aria-hidden />{t('actions.print')}</Button>}
            {c && canEdit && <Button variant="outline" onClick={() => setEditing(true)}><Pencil aria-hidden />{t('actions.edit')}</Button>}
            {c && canEdit && c.empty > 0 && (
              <Button disabled={act.isPending} onClick={() => act.mutate({ path: `${KB_BASE}/circuits/${c.id}/replenish`, done: t('actions.replenished') })}>
                {t('actions.replenish', { count: c.empty })}
              </Button>
            )}
            <Button variant="outline" onClick={onClose} disabled={act.isPending}>{t('common.close')}</Button>
          </OverlayFooter>
        </DialogContent>
      </Dialog>
      {editing && c && <CircuitForm circuit={c} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); queryClient.invalidateQueries({ queryKey: key }); }} />}
    </>
  );
}
