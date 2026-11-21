/**
 * Detail titik pemantauan: batas, pembacaan terakhir & jadwal baca, WO terbuka, grafik tren, catat pembacaan (alarm →
 * WO korektif otomatis), dan riwayat pembacaan (tampilan tabel grafik).
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Trash2, Wrench } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime, formatNumber } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DateInput, Field, LoadingState, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../../sales/dialog-parts-b';
import { dialogShellClass } from '../../sales/dialog-classes-b';
import { fromLocalParts, localPartsFromNow } from '../permits/common';
import ConditionTrendChart from './ConditionTrendChart';
import { CM_BASE, CM_KEY, READING_TONE, errorMessage, pointKey, toNum, usePoint, type Num, type PointDetail, type ReadingResult } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function PointDialog({ id, canEdit, onEdit, onOpenWorkOrder, onClose }: {
  id: string; canEdit: boolean; onEdit: (p: PointDetail) => void; onOpenWorkOrder: (woId: string) => void; onClose: () => void;
}) {
  const { t } = useTranslation('condition');
  const queryClient = useQueryClient();
  const { data: p, isLoading } = usePoint(id);
  const now = localPartsFromNow(0);
  const [r, setR] = useState({ value: '', date: now.date, time: now.time, notes: '' });
  const [error, setError] = useState('');
  const [deleting, setDeleting] = useState(false);
  const fmt = (v: Num) => (toNum(v) === null ? '—' : formatNumber(toNum(v), { maxDecimals: 4 }));

  const add = useMutation({
    mutationFn: async () => (await api.post<ReadingResult>(`${CM_BASE}/points/${id}/readings`, {
      value: Number(r.value.replace(',', '.')), readingAt: fromLocalParts(r.date, r.time), notes: r.notes.trim() || null,
    })).data,
    onSuccess: (d) => {
      queryClient.setQueryData(pointKey(id), d.point);
      queryClient.invalidateQueries({ queryKey: [CM_KEY] });
      queryClient.invalidateQueries({ queryKey: ['ga-work-orders'] });
      const status = t(`status.${d.reading.status}`);
      if (d.workOrder) toast.warning(t('reading.alarmWo', { code: d.workOrder.code }), { duration: 10_000 });
      else if (d.existingWorkOrder) toast.warning(t('reading.alarmExisting', { code: d.existingWorkOrder.code }), { duration: 10_000 });
      else toast.success(t('reading.saved', { status }));
      const fresh = localPartsFromNow(0);
      setR({ value: '', date: fresh.date, time: fresh.time, notes: '' });
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const removeReading = useMutation({
    mutationFn: async (readingId: string) => api.delete(`${CM_BASE}/readings/${readingId}`),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: [CM_KEY] });
      toast.success(t('reading.deleted'));
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 }),
  });
  const removePoint = useMutation({
    mutationFn: async () => api.delete(`${CM_BASE}/points/${id}`),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: [CM_KEY] });
      toast.success(t('point.deleted'));
      onClose();
    },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setDeleting(false); },
  });

  if (isLoading || !p) {
    return (
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent size="doc" className={dialogShellClass}>
          <OverlayHeader><DialogTitle>{t('point.title')}</DialogTitle><DialogDescription className="sr-only">{t('common.loading')}</DialogDescription></OverlayHeader>
          <OverlayBody><LoadingState label={t('common.loading')} /></OverlayBody>
        </DialogContent>
      </Dialog>
    );
  }

  const limitText = [
    toNum(p.alarmLow) !== null ? `${t('chart.alarmLow')} ${fmt(p.alarmLow)}` : null,
    toNum(p.warningLow) !== null ? `${t('chart.warningLow')} ${fmt(p.warningLow)}` : null,
    toNum(p.warningHigh) !== null ? `${t('chart.warningHigh')} ${fmt(p.warningHigh)}` : null,
    toNum(p.alarmHigh) !== null ? `${t('chart.alarmHigh')} ${fmt(p.alarmHigh)}` : null,
  ].filter(Boolean).join(' · ');
  const validValue = r.value.trim() !== '' && !Number.isNaN(Number(r.value.replace(',', '.')));

  return (
    <Dialog open onOpenChange={(o) => !o && !add.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-sm text-muted-foreground">{p.assetCode} · {p.assetName}</span>
            {!p.isActive && <StatusBadge status="Inactive" label={t('point.inactive')} tone="neutral" />}
          </div>
          <DialogTitle>{p.name}</DialogTitle>
          <DialogDescription>{t(`parameter.${p.parameter}`)} ({p.unit}) · {limitText} {p.unit}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-5 [&>*]:min-w-0">
          <dl className="grid grid-cols-2 gap-3 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-4">
            <div>
              <dt className="text-xs text-muted-foreground">{t('point.last')}</dt>
              <dd className="flex flex-wrap items-center gap-1.5">
                <span className="text-base font-semibold">{p.lastValue === null ? '—' : `${fmt(p.lastValue)} ${p.unit}`}</span>
                {p.lastStatus && <StatusBadge status={p.lastStatus} label={t(`status.${p.lastStatus}`)} tone={READING_TONE[p.lastStatus]} />}
              </dd>
            </div>
            <div>
              <dt className="text-xs text-muted-foreground">{t('point.lastAt')}</dt>
              <dd>{p.lastAt ? formatDateTime(p.lastAt) : '—'}</dd>
            </div>
            <div>
              <dt className="text-xs text-muted-foreground">{t('point.nextDue')}</dt>
              <dd className={cn(p.overdue && 'font-medium text-danger-text')}>
                {p.intervalDays ? (p.nextDue ? formatDate(p.nextDue) : t('point.readNow')) : t('point.noInterval')}
                {p.overdue && ` · ${t('point.overdue')}`}
              </dd>
            </div>
            <div>
              <dt className="text-xs text-muted-foreground">{t('point.autoWo')}</dt>
              <dd>{p.autoWorkOrder ? t(`priority.${p.woPriority}`) : t('point.autoOff')}</dd>
            </div>
          </dl>
          {p.openWorkOrder && (
            <p className="flex flex-wrap items-center gap-2 rounded-md bg-danger-subtle px-3 py-2 text-sm text-danger-text">
              <AlertTriangle className="size-4 shrink-0" aria-hidden />
              {t('point.openWo')}
              <button type="button" className="font-mono font-medium underline underline-offset-2" onClick={() => onOpenWorkOrder(p.openWorkOrder!.id)}>
                {p.openWorkOrder.code}
              </button>
            </p>
          )}

          <section aria-labelledby="cm-trend" className="space-y-2">
            <h3 id="cm-trend" className="text-sm font-semibold">{t('point.trend', { count: p.readings.length })}</h3>
            <ConditionTrendChart readings={p.readings} unit={p.unit} label={p.name}
              limits={{ warningLow: p.warningLow, warningHigh: p.warningHigh, alarmLow: p.alarmLow, alarmHigh: p.alarmHigh }} />
          </section>

          {canEdit && p.isActive && (
            <section aria-labelledby="cm-new" className="space-y-2">
              <h3 id="cm-new" className="text-sm font-semibold">{t('reading.title')}</h3>
              <div className="grid min-w-0 grid-cols-2 items-end gap-3 rounded-md bg-muted/40 p-3 sm:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_minmax(0,0.8fr)_minmax(0,1.6fr)_auto]">
                <Field label={t('reading.value', { unit: p.unit })} required>
                  <NumberInput step="any" value={r.value} onChange={(e) => setR({ ...r, value: e.target.value })} />
                </Field>
                <Field label={t('reading.date')}><DateInput value={r.date} onChange={(v) => setR({ ...r, date: v })} /></Field>
                <Field label={t('reading.time')}><Input type="time" value={r.time} onChange={(e) => setR({ ...r, time: e.target.value })} /></Field>
                <Field label={t('reading.notes')}><Input value={r.notes} maxLength={500} onChange={(e) => setR({ ...r, notes: e.target.value })} /></Field>
                <Button className="col-span-2 sm:col-span-1" disabled={!validValue || add.isPending} onClick={() => { setError(''); add.mutate(); }}>
                  {add.isPending ? t('common.saving') : t('reading.save')}
                </Button>
              </div>
              <FormError message={error} />
            </section>
          )}

          <section aria-labelledby="cm-history" className="space-y-2">
            <h3 id="cm-history" className="text-sm font-semibold">{t('reading.history')}</h3>
            {p.readings.length === 0 ? (
              <p className="text-sm text-muted-foreground">{t('reading.none')}</p>
            ) : (
              <ScrollRegion label={t('reading.history')} className="relative max-h-80 overflow-y-auto border border-border">
                <table className="w-full min-w-[36rem] text-sm">
                  <thead className="sticky top-0 bg-muted">
                    <tr>
                      <th scope="col" className={`${th} text-left`}>{t('reading.time')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('reading.valueShort')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('reading.status')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('reading.notes')}</th>
                      <th scope="col" className={`${th} text-right`}><span className="sr-only">{t('reading.actions')}</span></th>
                    </tr>
                  </thead>
                  <tbody>
                    {p.readings.map((x) => (
                      <tr key={x.id} className="border-t border-border align-top">
                        <th scope="row" className="px-2 py-1.5 text-left font-normal">
                          <span className="block">{formatDateTime(x.readingAt)}</span>
                          <span className="block text-xs text-muted-foreground">{x.createdByName ?? '—'}</span>
                        </th>
                        <td className="num px-2 py-1.5 text-right font-medium">{fmt(x.value)}</td>
                        <td className="px-2 py-1.5"><StatusBadge status={x.status} label={t(`status.${x.status}`)} tone={READING_TONE[x.status]} /></td>
                        <td className="px-2 py-1.5">
                          {x.notes && <span className="block">{x.notes}</span>}
                          {x.workOrderId && (
                            <button type="button" className="inline-flex items-center gap-1 font-mono text-xs text-primary underline-offset-2 hover:underline"
                              onClick={() => onOpenWorkOrder(x.workOrderId!)}>
                              <Wrench className="size-3" aria-hidden />{x.workOrderCode}
                            </button>
                          )}
                        </td>
                        <td className="px-2 py-1.5 text-right">
                          {canEdit && !x.workOrderId && (
                            <Button variant="ghost" size="icon-sm" className="max-sm:size-11" aria-label={t('reading.delete', { at: formatDateTime(x.readingAt) })}
                              disabled={removeReading.isPending} onClick={() => removeReading.mutate(x.id)}>
                              <Trash2 aria-hidden />
                            </Button>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </ScrollRegion>
            )}
          </section>
        </OverlayBody>
        <OverlayFooter>
          {canEdit && p.readingCount === 0 && (
            <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setDeleting(true)}><Trash2 aria-hidden />{t('point.delete')}</Button>
          )}
          {canEdit && <Button variant="outline" onClick={() => onEdit(p)}>{t('point.edit')}</Button>}
          <Button onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={deleting} onOpenChange={setDeleting} tone="danger" title={t('point.deleteConfirm')} confirmLabel={t('point.delete')}
          loading={removePoint.isPending} onConfirm={() => { removePoint.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}
