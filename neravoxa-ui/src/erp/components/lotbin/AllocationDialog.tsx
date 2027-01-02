/**
 * Alokasi satu gerakan stok ke rak & lot.
 * Masuk: tentukan rak penyimpanan dan lot (lot baru bisa dibuat langsung). Keluar: pilih sumber saldo rak/lot, atau
 * ambil otomatis FEFO (kedaluwarsa terdekat dulu). Menyimpan mengganti seluruh alokasi gerakan ini.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Wand2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import LinesEditor, { linesProblem, sourceKey, sourceLabel, type SourceOption } from './LinesEditor';
import { LB_BASE, errorMessage, lineBody, newLine, num, qty, type LineForm, type MovementDetail } from './common';

function initialLines(d: MovementDetail): LineForm[] {
  if (d.allocations.length > 0) {
    return d.allocations.map((a) => newLine({ binId: a.binId ?? '', lotId: a.lotId ?? '', quantity: String(num(a.quantity)) }));
  }
  if (d.direction === 'In') {
    return [newLine({ binId: d.bins.length === 1 ? d.bins[0].id : '', quantity: String(num(d.remaining)) })];
  }
  return [];
}

export default function AllocationDialog({ movementId, canEdit, onClose }: { movementId: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const key = ['lotbin', 'movement', movementId];
  const query = useQuery({ queryKey: key, queryFn: async () => (await api.get<MovementDetail>(`${LB_BASE}/movements/${movementId}`)).data });
  const d = query.data;
  const [lines, setLines] = useState<LineForm[] | null>(null);
  const [error, setError] = useState('');
  if (d && lines === null) setLines(initialLines(d));

  const sources = useMemo<SourceOption[]>(() => {
    if (!d || d.direction !== 'Out') return [];
    const map = new Map<string, SourceOption>();
    for (const a of d.available) {
      const k = sourceKey(a.binId, a.lotId);
      map.set(k, { key: k, binId: a.binId, lotId: a.lotId, max: num(a.quantity), label: '' });
    }
    // Alokasi milik gerakan ini sendiri boleh dipakai ulang saat diedit.
    for (const a of d.allocations) {
      const k = sourceKey(a.binId, a.lotId);
      const cur = map.get(k);
      map.set(k, { key: k, binId: a.binId, lotId: a.lotId, max: (cur?.max ?? 0) + num(a.quantity), label: '' });
    }
    const meta = new Map([...d.available, ...d.allocations].map((r) => [sourceKey(r.binId, r.lotId), r]));
    return [...map.values()].map((s) => {
      const m = meta.get(s.key);
      return { ...s, label: sourceLabel(t, { binCode: m?.binCode ?? null, lotNumber: m?.lotNumber ?? null, expiryDate: m?.expiryDate ?? null }, s.max, d.unit) };
    });
  }, [d, t]);

  const done = (detail: MovementDetail, message: string) => {
    toast.success(message);
    queryClient.setQueryData(key, detail);
    queryClient.invalidateQueries({ queryKey: ['lotbin'] });
  };
  const save = useMutation({
    mutationFn: async () => (await api.put<MovementDetail>(`${LB_BASE}/movements/${movementId}/allocations`,
      { lines: (lines ?? []).map((l) => lineBody(l, !!d?.trackLots)) })).data,
    onSuccess: (detail) => {
      done(detail, t('alloc.saved', { number: detail.movementNumber }));
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const fefo = useMutation({
    mutationFn: async () => (await api.post<MovementDetail>(`${LB_BASE}/movements/${movementId}/auto`)).data,
    onSuccess: (detail) => {
      done(detail, t('alloc.fefoDone', { qty: qty(detail.allocated), unit: detail.unit }));
      setLines(initialLines(detail));
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const editable = canEdit && !!d && !d.isCancelled && !d.beforeStart;
  const rules = d ? { mode: d.direction === 'In' ? 'in' as const : 'out' as const, hasBins: d.hasBins, trackLots: d.trackLots, trackExpiry: d.trackExpiry,
    max: num(d.quantity), sources } : null;
  const problem = rules && lines ? linesProblem(lines, rules) : null;
  const unchangedEmpty = !!d && d.allocations.length === 0 && (lines?.length ?? 0) === 0;
  const busy = save.isPending || fefo.isPending;

  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{d ? t(`alloc.title.${d.direction}`, { number: d.movementNumber }) : t('common.loading')}</DialogTitle>
          <DialogDescription>{d ? t(`alloc.description.${d.direction}`) : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {query.isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
          {query.error && <FormError message={errorMessage(query.error, t('common.failed'))} />}
          {d && lines && rules && (
            <>
              <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-3">
                <div><dt className="text-xs text-muted-foreground">{t('alloc.item')}</dt><dd className="font-medium">{d.itemName} <span className="text-xs text-muted-foreground">{d.itemCode}</span></dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('alloc.warehouse')}</dt><dd>{d.warehouseName ?? '—'}</dd></div>
                <div>
                  <dt className="text-xs text-muted-foreground">{t('alloc.movement')}</dt>
                  <dd>{t(`movementTypes.${d.movementType}`, { defaultValue: d.movementType })} · {formatDate(d.date)}</dd>
                </div>
                <div>
                  <dt className="text-xs text-muted-foreground">{t('alloc.reference')}</dt>
                  <dd>{d.referenceNumber ?? '—'}{d.partyName ? <span className="text-muted-foreground"> · {d.partyName}</span> : null}</dd>
                </div>
                <div><dt className="text-xs text-muted-foreground">{t('alloc.quantity')}</dt><dd className="num">{qty(d.quantity)} {d.unit}</dd></div>
                <div>
                  <dt className="text-xs text-muted-foreground">{t('alloc.tracking')}</dt>
                  <dd>{[d.hasBins ? t('alloc.usesBins') : null, d.trackLots ? (d.trackExpiry ? t('alloc.lotsExpiry') : t('alloc.lots')) : null].filter(Boolean).join(' · ') || '—'}</dd>
                </div>
              </dl>

              {d.isCancelled && <Notice text={t('alloc.cancelled')} />}
              {d.beforeStart && <Notice text={t('alloc.beforeStart')} />}

              {d.direction === 'In' && d.suggestedLots && d.suggestedLots.length > 0 && editable && (
                <div className="flex flex-wrap items-center gap-2 rounded-md border border-info/40 bg-info-subtle p-3 text-sm text-info-text">
                  <span className="flex-1">
                    {t('alloc.suggested', { lots: d.suggestedLots.map((s) => `${s.lotNumber} (${qty(s.quantity)})`).join(', ') })}
                  </span>
                  <Button size="sm" variant="outline" onClick={() => setLines(d.suggestedLots!.map((s) => newLine({
                    binId: d.bins.length === 1 ? d.bins[0].id : '', lotId: s.lotId, quantity: String(num(s.quantity)),
                  })))}>{t('alloc.useSuggested')}</Button>
                </div>
              )}

              {d.direction === 'Out' && editable && (
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <p className="text-sm text-muted-foreground">
                    {sources.length === 0 ? t('alloc.noStock') : t('alloc.fefoHint')}
                  </p>
                  <Button size="sm" variant="outline" disabled={busy || num(d.remaining) <= 0 || sources.length === 0} onClick={() => fefo.mutate()}>
                    <Wand2 aria-hidden />{t('alloc.fefo')}
                  </Button>
                </div>
              )}

              <LinesEditor rules={rules} lines={lines} onChange={(next) => { setLines(next); setError(''); }} bins={d.bins} lots={d.lots}
                unit={d.unit} disabled={!editable} />
              {problem && lines.length > 0 && editable && <p className="text-xs text-warning-text">{t(problem)}</p>}
              <FormError message={error} />
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={busy}>{editable ? t('common.cancel') : t('common.close')}</Button>
          {editable && (
            <Button onClick={() => save.mutate()} disabled={busy || !!problem || unchangedEmpty}>
              {save.isPending ? t('common.saving') : t('alloc.save')}
            </Button>
          )}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function Notice({ text }: { text: string }) {
  return (
    <p className="flex items-center gap-1.5 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
      <AlertTriangle className="size-4 shrink-0" aria-hidden />{text}
    </p>
  );
}
