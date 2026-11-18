/**
 * Operasi SPK (dari routing BOM): jadwal per pusat kerja, rencana vs realisasi jam & biaya konversi, laporan pengerjaan.
 * Dipakai di detail SPK dan antrian kerja.
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { CalendarClock, ClipboardCheck, RotateCcw, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { RT_BASE, errorMessage, hours, num, todayIso, type Operation, type RoutingSummary } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const OP_TONE = { Pending: 'neutral', InProgress: 'info', Done: 'success' } as const;

/** Hasil mutasi operasi: daftar operasi SPK + ringkasan. */
type OpsResult = { operations: Operation[]; summary: RoutingSummary };

export function OpStatusBadge({ status }: { status: Operation['status'] }) {
  const { t } = useTranslation('routing');
  return <StatusBadge status={status} label={t(`opStatus.${status}`)} tone={OP_TONE[status]} />;
}

export function ReportDialog({ op, unit, onClose, onDone }: { op: Operation; unit?: string; onClose: () => void; onDone: (r: OpsResult) => void }) {
  const { t } = useTranslation('routing');
  const [f, setF] = useState({ date: todayIso(), hours: '', goodQty: '', scrapQty: '', operator: '', notes: '', finish: false });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async () => (await api.post<OpsResult>(`${RT_BASE}/operations/${op.id}/reports`, {
      date: f.date, hours: f.hours === '' ? 0 : Number(f.hours), goodQty: f.goodQty === '' ? 0 : Number(f.goodQty),
      scrapQty: f.scrapQty === '' ? 0 : Number(f.scrapQty), operator: f.operator || null, notes: f.notes || null, finish: f.finish,
    })).data,
    onSuccess: (r) => { toast.success(t(f.finish ? 'report.finished' : 'report.saved')); onDone(r); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const done = num(op.goodQty);
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('report.title', { op: `${op.opNo} · ${op.name}` })}</DialogTitle>
          <DialogDescription>
            {t('report.description', { wc: op.workCenterName, planned: hours(op.plannedHours), actual: hours(op.actualHours),
              good: formatNumber(done, { maxDecimals: 3 }), qty: formatNumber(op.plannedQty, { maxDecimals: 3 }), unit: unit ?? '' })}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('report.date')} required><DateInput value={f.date} onChange={(v) => setF({ ...f, date: v })} /></Field>
            <Field label={t('report.hours')} hint={t('report.hoursHint')}>
              <NumberInput min={0} step="any" value={f.hours} onChange={(e) => setF({ ...f, hours: e.target.value })} />
            </Field>
            <Field label={t('report.good', { unit: unit ?? '' })}>
              <NumberInput min={0} step="any" value={f.goodQty} onChange={(e) => setF({ ...f, goodQty: e.target.value })} />
            </Field>
            <Field label={t('report.scrap', { unit: unit ?? '' })}>
              <NumberInput min={0} step="any" value={f.scrapQty} onChange={(e) => setF({ ...f, scrapQty: e.target.value })} />
            </Field>
          </div>
          <Field label={t('report.operator')}><Input value={f.operator} onChange={(e) => setF({ ...f, operator: e.target.value })} /></Field>
          <Field label={t('report.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <label className="flex items-center gap-2 text-sm">
            <Checkbox checked={f.finish} onCheckedChange={(v) => setF({ ...f, finish: v === true })} />
            {t('report.finish')}
          </label>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={save.isPending || (!f.finish && !f.hours && !f.goodQty && !f.scrapQty)}>{t('report.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

export default function OrderOperations({ orderId, status, unit, canEdit, operations, summary }: {
  orderId: string;
  status: string;
  unit: string;
  canEdit: boolean;
  operations: Operation[];
  summary: RoutingSummary | undefined;
}) {
  const { t } = useTranslation('routing');
  const queryClient = useQueryClient();
  const [reporting, setReporting] = useState<Operation | null>(null);
  const running = status === 'Released' || status === 'InProgress';
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['manufacturing', 'order', orderId] });
    queryClient.invalidateQueries({ queryKey: ['routing'] });
  };
  const act = useMutation({
    mutationFn: async ({ kind, id }: { kind: 'reopen' | 'cancel' | 'reschedule'; id: string }) => {
      if (kind === 'cancel') return (await api.delete<OpsResult>(`${RT_BASE}/reports/${id}`)).data;
      if (kind === 'reopen') return (await api.post<OpsResult>(`${RT_BASE}/operations/${id}/reopen`)).data;
      return (await api.post<OpsResult>(`${RT_BASE}/production-orders/${id}/reschedule`)).data;
    },
    onSuccess: (_r, v) => { toast.success(t(`ops.${v.kind}Done`)); refresh(); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  if (operations.length === 0) {
    return (
      <section className="space-y-1">
        <h3 className="text-sm font-medium">{t('ops.title')}</h3>
        <p className="text-sm text-muted-foreground">{t('ops.noRouting')}</p>
      </section>
    );
  }
  return (
    <section className="space-y-2" aria-labelledby={`ops-${orderId}`}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 id={`ops-${orderId}`} className="text-sm font-medium">{t('ops.title')}</h3>
        {canEdit && status !== 'Completed' && status !== 'Cancelled' && (
          <Button variant="outline" size="sm" onClick={() => act.mutate({ kind: 'reschedule', id: orderId })} disabled={act.isPending}>
            <CalendarClock aria-hidden />{t('ops.reschedule')}
          </Button>
        )}
      </div>
      {summary && (
        <p className={cn('text-sm', summary.lateVsPlan && 'text-warning-text')}>
          {t('ops.summary', { done: summary.done, total: summary.operations, planned: hours(summary.plannedHours), actual: hours(summary.actualHours),
            std: formatRupiah(summary.standardCost), act: formatRupiah(summary.actualCost) })}
          {summary.scheduledEnd && <> {t(summary.lateVsPlan ? 'ops.endLate' : 'ops.end', { date: formatDate(summary.scheduledEnd) })}</>}
        </p>
      )}
      <ScrollRegion label={t('ops.title')} className="relative rounded-md border border-border">
        <table className="w-full min-w-[720px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('ops.cols.op')}</th>
              <th className={`${th} text-left`}>{t('ops.cols.wc')}</th>
              <th className={`${th} text-left`}>{t('ops.cols.schedule')}</th>
              <th className={`${th} text-right`}>{t('ops.cols.hours')}</th>
              <th className={`${th} text-right`}>{t('ops.cols.output')}</th>
              <th className={`${th} text-left`}>{t('ops.cols.status')}</th>
              <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
            </tr>
          </thead>
          <tbody>
            {operations.map((op) => (
              <tr key={op.id} className="border-t border-border align-top">
                <td className="px-2 py-1.5"><span className="font-mono text-xs text-muted-foreground">{op.opNo}</span> {op.name}</td>
                <td className="px-2 py-1.5">{op.workCenterCode}<span className="block text-xs text-muted-foreground">{op.workCenterName}</span></td>
                <td className={cn('whitespace-nowrap px-2 py-1.5', op.isLate && 'text-danger-text')}>
                  {op.plannedStart ? `${formatDate(op.plannedStart)} – ${formatDate(op.plannedEnd)}` : '—'}
                </td>
                <td className="num px-2 py-1.5 text-right">{hours(op.actualHours)} / {hours(op.plannedHours)}</td>
                <td className="num px-2 py-1.5 text-right">
                  {formatNumber(op.goodQty, { maxDecimals: 3 })}
                  {num(op.scrapQty) > 0 && <span className="block text-xs text-warning-text">{t('ops.scrap', { qty: formatNumber(op.scrapQty, { maxDecimals: 3 }) })}</span>}
                </td>
                <td className="px-2 py-1.5"><OpStatusBadge status={op.status} /></td>
                <td className="whitespace-nowrap px-2 py-1.5 text-right">
                  {canEdit && running && op.status !== 'Done' && (
                    <Button size="sm" variant="outline" onClick={() => setReporting(op)}><ClipboardCheck aria-hidden />{t('ops.report')}</Button>
                  )}
                  {canEdit && running && op.status === 'Done' && (
                    <Button size="sm" variant="ghost" onClick={() => act.mutate({ kind: 'reopen', id: op.id })} disabled={act.isPending}>
                      <RotateCcw aria-hidden />{t('ops.reopen')}
                    </Button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </ScrollRegion>
      {operations.some((o) => (o.reports?.length ?? 0) > 0) && (
        <details className="text-sm">
          <summary className="cursor-pointer text-muted-foreground">{t('ops.reportsTitle')}</summary>
          <ul className="mt-1.5 space-y-1">
            {operations.flatMap((op) => (op.reports ?? []).map((r) => (
              <li key={r.id} className="flex flex-wrap items-center gap-x-2 text-sm">
                <span className="text-muted-foreground">{formatDate(r.date)}</span>
                <span>{op.opNo} · {op.name}</span>
                <span className="num">{t('ops.reportLine', { hours: hours(r.hours), good: formatNumber(r.goodQty, { maxDecimals: 3 }),
                  scrap: formatNumber(r.scrapQty, { maxDecimals: 3 }) })}</span>
                {r.operator && <span className="text-muted-foreground">· {r.operator}</span>}
                {canEdit && running && (
                  <Button variant="ghost" size="icon-sm" aria-label={t('ops.cancelReport', { date: formatDate(r.date), op: op.name })}
                    onClick={() => act.mutate({ kind: 'cancel', id: r.id })} disabled={act.isPending}>
                    <Trash2 aria-hidden />
                  </Button>
                )}
              </li>
            )))}
          </ul>
        </details>
      )}
      {reporting && <ReportDialog op={reporting} unit={unit} onClose={() => setReporting(null)} onDone={refresh} />}
    </section>
  );
}
