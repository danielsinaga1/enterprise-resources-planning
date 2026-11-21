/**
 * Atur jadwal kirim Sales Order: per baris barang, ikuti tanggal kirim SO (jadwal bawaan) atau pecah menjadi beberapa
 * tanggal × kuantitas (total = kuantitas pesanan), dengan bantuan "Bagi rata". Setelah SO disubmit, alasan wajib diisi.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { CalendarRange, Plus, RotateCcw, SplitSquareHorizontal, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { DS_KEY, errorMessage, num, qty, scheduleKey, splitEvenly, type OrderSchedule, type ScheduleLine } from './common';

interface RowForm {
  key: string;
  date: string;
  quantity: string;
  notes: string;
}

interface LineForm {
  /** false = ikut tanggal kirim SO (jadwal bawaan). */
  custom: boolean;
  rows: RowForm[];
}

const EPS = 0.0005;
const newRow = (date = '', quantity = '', notes = ''): RowForm => ({ key: crypto.randomUUID(), date, quantity, notes });

function initial(line: ScheduleLine): LineForm {
  if (!line.explicit) return { custom: false, rows: [] };
  return {
    custom: true,
    rows: line.slots.filter((s) => s.id).map((s) => newRow(s.date ?? '', String(num(s.quantity)), s.notes ?? '')),
  };
}

/** Bentuk pembanding untuk mendeteksi perubahan. */
function signature(f: LineForm): string {
  if (!f.custom) return 'default';
  return JSON.stringify([...f.rows].map((r) => [r.date, Number(r.quantity || 0), r.notes.trim()]).sort());
}

export default function ScheduleDialog({ schedule, onClose }: { schedule: OrderSchedule; onClose: () => void }) {
  const { t } = useTranslation('schedule');
  const queryClient = useQueryClient();
  const [forms, setForms] = useState<Record<string, LineForm>>(() =>
    Object.fromEntries(schedule.lines.map((l) => [l.salesOrderItemId, initial(l)])));
  const baseline = useMemo(() => Object.fromEntries(schedule.lines.map((l) => [l.salesOrderItemId, signature(initial(l))])), [schedule]);
  const [splitFor, setSplitFor] = useState<string | null>(null);
  const [split, setSplit] = useState({ count: '4', start: schedule.expectedDelivery ?? schedule.asOf, every: 'Weekly' as 'Weekly' | 'Biweekly' | 'Monthly' });
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');

  const setLine = (id: string, patch: Partial<LineForm>) => setForms((prev) => ({ ...prev, [id]: { ...prev[id], ...patch } }));
  const setRow = (id: string, key: string, patch: Partial<RowForm>) =>
    setForms((prev) => ({ ...prev, [id]: { ...prev[id], rows: prev[id].rows.map((r) => (r.key === key ? { ...r, ...patch } : r)) } }));

  const dirty = schedule.lines.filter((l) => signature(forms[l.salesOrderItemId]) !== baseline[l.salesOrderItemId]);
  const problems = schedule.lines.flatMap((l) => {
    const f = forms[l.salesOrderItemId];
    if (!f.custom) return [];
    const total = f.rows.reduce((s, r) => s + Number(r.quantity || 0), 0);
    const out: string[] = [];
    if (f.rows.length === 0) out.push(t('dialog.errors.noRows', { item: l.itemName }));
    if (f.rows.some((r) => !r.date)) out.push(t('dialog.errors.dateRequired', { item: l.itemName }));
    if (f.rows.some((r) => !(Number(r.quantity) > 0))) out.push(t('dialog.errors.qtyPositive', { item: l.itemName }));
    if (f.rows.some((r) => r.date && r.date < schedule.soDate)) out.push(t('dialog.errors.beforeOrder', { item: l.itemName, date: formatDate(schedule.soDate) }));
    const dates = f.rows.map((r) => r.date).filter(Boolean);
    if (new Set(dates).size !== dates.length) out.push(t('dialog.errors.duplicateDate', { item: l.itemName }));
    if (f.rows.length > 0 && Math.abs(total - num(l.quantity)) > EPS) {
      out.push(t('dialog.errors.total', { item: l.itemName, total: qty(total), quantity: qty(l.quantity), unit: l.unit }));
    }
    return out;
  });
  const needsReason = schedule.reasonRequired && dirty.length > 0;

  const save = useMutation({
    mutationFn: async () => {
      const lines = dirty.map((l) => {
        const f = forms[l.salesOrderItemId];
        return {
          salesOrderItemId: l.salesOrderItemId,
          rows: f.custom ? f.rows.map((r) => ({ date: r.date, quantity: Number(r.quantity), notes: r.notes.trim() || null })) : [],
        };
      });
      return (await api.put<OrderSchedule>(`/sales-orders/${schedule.salesOrderId}/schedule`, { reason: reason.trim() || null, lines })).data;
    },
    onSuccess: (data) => {
      queryClient.setQueryData(scheduleKey(schedule.salesOrderId), data);
      queryClient.invalidateQueries({ queryKey: ['sales-orders'] });
      queryClient.invalidateQueries({ queryKey: [DS_KEY] });
      toast.success(t('dialog.saved'));
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const applySplit = (line: ScheduleLine) => {
    const count = Number(split.count);
    if (!(count >= 1) || !split.start) return;
    const rows = splitEvenly(num(line.quantity), count, split.start, split.every).map((r) => newRow(r.date, String(r.quantity)));
    setLine(line.salesOrderItemId, { custom: true, rows });
    setSplitFor(null);
  };

  const defaultDate = schedule.expectedDelivery ? formatDate(schedule.expectedDelivery) : t('dialog.noDate');
  const canSave = dirty.length > 0 && problems.length === 0 && (!needsReason || reason.trim() !== '') && !save.isPending;

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('dialog.title', { number: schedule.soNumber })}</DialogTitle>
          <DialogDescription>{t('dialog.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {schedule.lines.map((line) => {
            const f = forms[line.salesOrderItemId];
            const total = f.rows.reduce((s, r) => s + Number(r.quantity || 0), 0);
            const diff = num(line.quantity) - total;
            const balanced = Math.abs(diff) <= EPS;
            return (
              <section key={line.salesOrderItemId} aria-label={line.itemName} className="min-w-0 space-y-3 rounded-md border border-border p-3">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0">
                    <h3 className="text-sm font-medium">{line.itemName}</h3>
                    <p className="text-xs text-muted-foreground">
                      {t('dialog.ordered', { quantity: qty(line.quantity), unit: line.unit })}
                      {num(line.delivered) > 0 && ` · ${t('dialog.delivered', { quantity: qty(line.delivered), unit: line.unit })}`}
                    </p>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <Button variant="outline" size="sm" aria-expanded={splitFor === line.salesOrderItemId}
                      onClick={() => setSplitFor(splitFor === line.salesOrderItemId ? null : line.salesOrderItemId)}>
                      <SplitSquareHorizontal aria-hidden />{t('dialog.split.open')}
                    </Button>
                    {f.custom ? (
                      <Button variant="ghost" size="sm" onClick={() => setLine(line.salesOrderItemId, { custom: false, rows: [] })}>
                        <RotateCcw aria-hidden />{t('dialog.useDefault')}
                      </Button>
                    ) : (
                      <Button variant="ghost" size="sm" onClick={() => setLine(line.salesOrderItemId, {
                        custom: true, rows: [newRow(schedule.expectedDelivery ?? schedule.asOf, String(num(line.quantity)))],
                      })}>
                        <CalendarRange aria-hidden />{t('dialog.custom')}
                      </Button>
                    )}
                  </div>
                </div>

                {splitFor === line.salesOrderItemId && (
                  <div className="grid min-w-0 grid-cols-1 items-end gap-3 rounded-md bg-muted/40 p-3 sm:grid-cols-[6rem_minmax(0,1fr)_minmax(0,1fr)_auto]">
                    <Field label={t('dialog.split.count')}>
                      <NumberInput min={1} max={52} step={1} value={split.count} onChange={(e) => setSplit({ ...split, count: e.target.value })} />
                    </Field>
                    <Field label={t('dialog.split.start')}>
                      <DateInput value={split.start} onChange={(v) => setSplit({ ...split, start: v })} />
                    </Field>
                    <Field label={t('dialog.split.every')}>
                      {(control) => (
                        <Select value={split.every} onValueChange={(v) => setSplit({ ...split, every: v as typeof split.every })}>
                          <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                          <SelectContent>
                            {(['Weekly', 'Biweekly', 'Monthly'] as const).map((k) => <SelectItem key={k} value={k}>{t(`dialog.split.${k}`)}</SelectItem>)}
                          </SelectContent>
                        </Select>
                      )}
                    </Field>
                    <Button onClick={() => applySplit(line)} disabled={!(Number(split.count) >= 1) || !split.start}>{t('dialog.split.apply')}</Button>
                  </div>
                )}

                {!f.custom ? (
                  <p className="text-sm text-muted-foreground">{t('dialog.followsOrder', { date: defaultDate })}</p>
                ) : (
                  <div className="min-w-0 space-y-2">
                    {f.rows.map((r, idx) => (
                      <div key={r.key} className="grid min-w-0 grid-cols-[minmax(0,1fr)_minmax(0,7rem)_auto] items-end gap-2 sm:grid-cols-[minmax(0,10rem)_minmax(0,8rem)_minmax(0,1fr)_auto]">
                        <Field label={t('dialog.rowDate', { n: idx + 1 })} required>
                          <DateInput value={r.date} onChange={(v) => setRow(line.salesOrderItemId, r.key, { date: v })} />
                        </Field>
                        <Field label={t('dialog.rowQty', { n: idx + 1, unit: line.unit })} required>
                          <NumberInput min={0} step="any" value={r.quantity} onChange={(e) => setRow(line.salesOrderItemId, r.key, { quantity: e.target.value })} />
                        </Field>
                        <Field label={t('dialog.rowNotes', { n: idx + 1 })} className="col-span-2 row-start-2 sm:col-span-1 sm:row-start-auto">
                          <Input value={r.notes} maxLength={200} onChange={(e) => setRow(line.salesOrderItemId, r.key, { notes: e.target.value })} />
                        </Field>
                        <Button variant="ghost" size="icon" className="max-sm:size-11" aria-label={t('dialog.removeRow', { n: idx + 1, item: line.itemName })}
                          onClick={() => setLine(line.salesOrderItemId, { rows: f.rows.filter((x) => x.key !== r.key) })}>
                          <Trash2 aria-hidden />
                        </Button>
                      </div>
                    ))}
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <Button variant="outline" size="sm" onClick={() => setLine(line.salesOrderItemId, {
                        rows: [...f.rows, newRow('', diff > EPS ? String(Math.round(diff * 1000) / 1000) : '')],
                      })}>
                        <Plus aria-hidden />{t('dialog.addRow')}
                      </Button>
                      <p className={cn('text-xs', balanced ? 'text-success-text' : 'text-warning-text')} aria-live="polite">
                        {balanced
                          ? t('dialog.balanced', { quantity: qty(total), unit: line.unit })
                          : t(diff > 0 ? 'dialog.short' : 'dialog.over', { quantity: qty(total), ordered: qty(line.quantity), diff: qty(Math.abs(diff)), unit: line.unit })}
                      </p>
                    </div>
                  </div>
                )}
              </section>
            );
          })}

          {needsReason && (
            <Field label={t('dialog.reason')} required hint={t('dialog.reasonHint')}>
              <Textarea value={reason} maxLength={500} rows={2} onChange={(e) => setReason(e.target.value)} />
            </Field>
          )}
          {problems.length > 0 && dirty.length > 0 && (
            <ul className="list-disc space-y-0.5 rounded-md bg-warning-subtle px-6 py-2 text-xs text-warning-text">
              {problems.map((p) => <li key={p}>{p}</li>)}
            </ul>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!canSave}>{save.isPending ? t('common.saving') : t('dialog.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
