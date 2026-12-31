/**
 * Nomor seri satu gerakan stok. Masuk: ketik/tempel/pindai nomor (atau isi urutan dari awalan barang, atau saran dari
 * transfer/pengiriman ke pelanggan retur). Keluar: pilih nomor yang ada di stok gudang, pindai, atau pilih otomatis FIFO.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ListOrdered, Wand2, X } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { Textarea } from '@/components/ui/textarea';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import ScanBar from '../barcode/ScanBar';
import type { ScanMatch } from '../barcode/common';
import { SN_BASE, duplicateSerials, errorMessage, parseSerials, sequenceSerials, type MovementDetail } from './common';

export default function AssignDialog({ id, canEdit, onClose }: { id: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation(['serial', 'barcode']);
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey: ['serial', 'movement', id],
    queryFn: async () => (await api.get<MovementDetail>(`${SN_BASE}/movements/${id}`)).data,
  });
  const m = query.data;
  const [text, setText] = useState('');
  const [picked, setPicked] = useState<string[]>([]);
  const [filter, setFilter] = useState('');
  const [error, setError] = useState('');
  const done = (d: MovementDetail, message: string) => {
    queryClient.setQueryData(['serial', 'movement', id], d);
    queryClient.invalidateQueries({ queryKey: ['serial'], predicate: (q) => q.queryKey[1] !== 'movement' });
    setText('');
    setPicked([]);
    setError('');
    toast.success(message);
  };
  const save = useMutation({
    mutationFn: async (body: { serials?: string[]; serialIds?: string[] }) => (await api.put<MovementDetail>(`${SN_BASE}/movements/${id}/serials`, body)).data,
    onSuccess: (d) => done(d, t('assign.saved')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const auto = useMutation({
    mutationFn: async () => (await api.post<MovementDetail>(`${SN_BASE}/movements/${id}/auto`)).data,
    onSuccess: (d) => done(d, t('assign.autoDone')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: (eventId: string) => api.delete(`${SN_BASE}/events/${eventId}`),
    onSuccess: () => {
      toast.success(t('assign.removed'));
      setError('');
      queryClient.invalidateQueries({ queryKey: ['serial'] });
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const busy = save.isPending || auto.isPending || remove.isPending;
  const typed = useMemo(() => parseSerials(text), [text]);
  const dups = useMemo(() => duplicateSerials(typed), [typed]);
  const remaining = m?.remaining ?? 0;
  const isIn = m?.direction === 'In';
  const blocked = !m || m.isCancelled || !m.trackSerial || m.beforeStart || !m.warehouseId;
  const editable = canEdit && !blocked && remaining > 0;
  const available = useMemo(() => {
    const q = filter.trim().toUpperCase();
    return (m?.available ?? []).filter((a) => !q || a.serialNo.toUpperCase().includes(q));
  }, [m?.available, filter]);
  const togglePick = (serialId: string) => setPicked((p) => (p.includes(serialId) ? p.filter((x) => x !== serialId)
    : p.length >= remaining ? p : [...p, serialId]));
  const isOwnSerial = (x: ScanMatch) => x.type === 'serial' && x.itemId === m?.itemId;
  const addPicked = (serialNo: string) => {
    const hit = m?.available.find((a) => a.serialNo.toUpperCase() === serialNo.trim().toUpperCase());
    if (!hit) return { ok: false, message: t('assign.notInStock', { serial: serialNo, warehouse: m?.warehouseName ?? '' }) };
    if (picked.includes(hit.serialId)) return { ok: false, message: t('barcode:scan.serialTwice', { serial: hit.serialNo }) };
    if (picked.length >= remaining) return { ok: false, message: t('assign.tooMany', { remaining }) };
    setPicked([...picked, hit.serialId]);
    return { ok: true, message: hit.serialNo };
  };
  const addTyped = (serialNo: string) => {
    if (typed.some((x) => x.toUpperCase() === serialNo.toUpperCase())) return { ok: false, message: t('barcode:scan.serialTwice', { serial: serialNo }) };
    if (typed.length >= remaining) return { ok: false, message: t('assign.tooMany', { remaining }) };
    setText(text.trim() ? `${text.trim()}\n${serialNo}` : serialNo);
    return { ok: true, message: serialNo };
  };
  const count = isIn ? typed.length : picked.length;
  const canSave = editable && count > 0 && count <= remaining && dups.length === 0 && !busy;
  const notice = !m ? null : m.isCancelled ? t('assign.cancelled') : !m.trackSerial ? t('assign.notTracked')
    : m.beforeStart ? t('assign.beforeStart', { date: formatDate(m.trackedSince) }) : null;

  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{m ? `${m.movementNumber} · ${m.itemName}` : t('common.loading')}</DialogTitle>
          <DialogDescription>
            {m ? [t(`movementTypes.${m.movementType}`, { defaultValue: m.movementType }), m.warehouseName, formatDate(m.date),
              m.referenceNumber ? `${t(`referenceTypes.${m.referenceType}`, { defaultValue: m.referenceType ?? '' })} ${m.referenceNumber}` : null,
              m.partyName].filter(Boolean).join(' · ') : ' '}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {m && (
            <p className="text-sm">
              {t('assign.summary', { needed: m.needed, assigned: m.assigned, remaining })}
              {m.needed !== Number(m.quantity) && <span className="ml-1 text-warning-text">{t('assign.fractional', { qty: formatNumber(m.quantity, { maxDecimals: 3 }) })}</span>}
            </p>
          )}
          {notice && <p role="status" className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text">{notice}</p>}
          {m && m.serials.length > 0 && (
            <section aria-label={t('assign.attached')} className="space-y-1.5">
              <p className="text-sm font-medium">{t('assign.attached')}</p>
              <ul className="flex flex-wrap gap-1.5">
                {m.serials.map((s) => (
                  <li key={s.eventId} className="inline-flex items-center gap-1 rounded-md border border-border bg-muted/40 py-0.5 pl-2 pr-1 font-mono text-xs">
                    {s.serialNo}
                    {canEdit && !m.isCancelled && (
                      <button type="button" className="rounded p-0.5 text-muted-foreground hover:bg-muted hover:text-foreground disabled:opacity-50"
                        aria-label={t('assign.removeOne', { serial: s.serialNo })} disabled={busy} onClick={() => remove.mutate(s.eventId)}>
                        <X className="size-3.5" aria-hidden />
                      </button>
                    )}
                  </li>
                ))}
              </ul>
            </section>
          )}
          {m && editable && isIn && (
            <section aria-label={t('assign.inTitle')} className="space-y-3">
              {m.suggestions.length > 0 && (
                <div className="space-y-1.5">
                  <p className="text-sm text-muted-foreground">{t(m.movementType === 'TransferIn' ? 'assign.suggestTransfer' : 'assign.suggestReturn')}</p>
                  <div className="flex flex-wrap gap-1.5">
                    {m.suggestions.map((s) => (
                      <Button key={s.serialId} type="button" size="sm" variant="outline" className="font-mono"
                        disabled={typed.some((x) => x.toUpperCase() === s.serialNo.toUpperCase())}
                        onClick={() => setText((v) => (v.trim() ? `${v.trim()}\n${s.serialNo}` : s.serialNo))}>
                        {s.serialNo}
                      </Button>
                    ))}
                  </div>
                </div>
              )}
              {m.sequence && (
                <Button type="button" variant="outline" size="sm" onClick={() => setText(sequenceSerials(m.sequence!, remaining).join('\n'))}>
                  <ListOrdered aria-hidden />
                  {t('assign.fillSequence', { from: sequenceSerials(m.sequence, 1)[0], count: remaining })}
                </Button>
              )}
              <ScanBar label={t('assign.scanLabel')} disabled={busy} accept={isOwnSerial} onMatch={(x) => addTyped(x.serialNo ?? x.code)} onUnknown={addTyped} />
              <Field label={t('assign.serialsLabel')} hint={dups.length > 0 ? undefined : t('assign.serialsHint', { count: typed.length, remaining })}
                error={dups.length > 0 ? t('assign.duplicates', { serials: dups.join(', ') }) : typed.length > remaining ? t('assign.tooMany', { remaining }) : undefined}>
                <Textarea rows={6} className="font-mono" value={text} onChange={(e) => setText(e.target.value)} placeholder={t('assign.serialsPlaceholder')} />
              </Field>
            </section>
          )}
          {m && editable && !isIn && (
            <section aria-label={t('assign.outTitle')} className="space-y-3">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <ScanBar label={t('assign.scanLabel')} hint={t('assign.scanHint')} disabled={busy} accept={isOwnSerial}
                  onMatch={(x) => addPicked(x.serialNo ?? x.code)} onUnknown={addPicked} />
                <Field label={t('assign.filterLabel')}>
                  <Input type="search" value={filter} onChange={(e) => setFilter(e.target.value)} />
                </Field>
              </div>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <p className="text-sm text-muted-foreground">{t('assign.inStockCount', { count: m.available.length, warehouse: m.warehouseName ?? '' })}</p>
                <Button type="button" variant="outline" size="sm" onClick={() => auto.mutate()} disabled={busy || m.available.length === 0}>
                  <Wand2 aria-hidden />{t('assign.auto', { count: Math.min(remaining, m.available.length) })}
                </Button>
              </div>
              <ScrollRegion label={t('assign.availableLabel')} className="relative max-h-64 rounded-md border border-border">
                <ul className="divide-y divide-border">
                  {available.map((a) => {
                    const on = picked.includes(a.serialId);
                    return (
                      <li key={a.serialId}>
                        <label className={cn('flex cursor-pointer items-center gap-3 px-3 py-2 text-sm hover:bg-muted/40', on && 'bg-primary/5')}>
                          <Checkbox checked={on} disabled={!on && picked.length >= remaining} onCheckedChange={() => togglePick(a.serialId)}
                            aria-label={t('assign.pickOne', { serial: a.serialNo })} />
                          <span className="font-mono">{a.serialNo}</span>
                          <span className="ml-auto text-xs text-muted-foreground">{a.receivedAt ? t('assign.receivedOn', { date: formatDate(a.receivedAt) }) : ''}</span>
                        </label>
                      </li>
                    );
                  })}
                  {available.length === 0 && <li className="px-3 py-6 text-center text-sm text-muted-foreground">{t('assign.noneInStock')}</li>}
                </ul>
              </ScrollRegion>
            </section>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={busy}>{t('common.close')}</Button>
          {editable && (
            <Button disabled={!canSave} onClick={() => save.mutate(isIn ? { serials: typed } : { serialIds: picked })}>
              {t(isIn ? 'assign.saveIn' : 'assign.saveOut', { count })}
            </Button>
          )}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
