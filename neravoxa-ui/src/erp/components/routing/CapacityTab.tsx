/** Beban vs kapasitas per pusat kerja per hari, dan antrian kerja (operasi terbuka SPK yang berjalan). */
import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ClipboardCheck } from 'lucide-react';
import api from '@/lib/api';
import { formatDate, formatNumber } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DateInput, DocumentLink, Field } from '@/components/shared';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { ScrollRegion } from '../sales/dialog-parts-b';
import { OpStatusBadge, ReportDialog } from './OrderOperations';
import { RT_BASE, WEEKDAYS, addDays, hours, loadTone, num, todayIso, useWorkCenters, type CapacityResult, type Operation } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const TONE: Record<ReturnType<typeof loadTone>, string> = {
  none: 'text-muted-foreground',
  ok: 'bg-success-subtle text-success-text',
  busy: 'bg-warning-subtle text-warning-text',
  over: 'bg-danger-subtle text-danger-text font-medium',
  closed: 'bg-muted/60 text-muted-foreground',
};

function WorkCenterSelect({ value, onChange }: { value: string; onChange: (v: string) => void }) {
  const { t } = useTranslation('routing');
  const { data: wcs } = useWorkCenters(true);
  return (
    <Select value={value || NONE_VALUE} onValueChange={(v) => onChange(v === NONE_VALUE ? '' : v)}>
      <SelectTrigger aria-label={t('common.workCenter')}><SelectValue /></SelectTrigger>
      <SelectContent>
        <SelectItem value={NONE_VALUE}>{t('common.allWorkCenters')}</SelectItem>
        {(wcs ?? []).map((w) => <SelectItem key={w.id} value={w.id}>{w.code} · {w.name}</SelectItem>)}
      </SelectContent>
    </Select>
  );
}

export default function CapacityTab({ onOpenOrder }: { onOpenOrder: (orderId: string) => void }) {
  const { t } = useTranslation('routing');
  const [from, setFrom] = useState(todayIso());
  const [to, setTo] = useState(addDays(todayIso(), 13));
  const [workCenterId, setWorkCenterId] = useState('');
  const [includeDraft, setIncludeDraft] = useState(false);
  const params = { from, to, workCenterId: workCenterId || undefined, includeDraft: includeDraft || undefined };
  const query = useQuery({
    queryKey: ['routing', 'capacity', params],
    queryFn: async () => (await api.get<CapacityResult>(`${RT_BASE}/capacity`, { params })).data,
    placeholderData: keepPreviousData,
    enabled: !!from && !!to,
  });
  const cap = query.data;
  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">{t('capacity.hint')}</p>
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('capacity.from')} className="w-40"><DateInput value={from} onChange={setFrom} /></Field>
        <Field label={t('capacity.to')} className="w-40"><DateInput value={to} onChange={setTo} /></Field>
        <div className="w-full sm:w-64"><WorkCenterSelect value={workCenterId} onChange={setWorkCenterId} /></div>
        <label className="flex items-center gap-2 pb-2 text-sm">
          <Checkbox checked={includeDraft} onCheckedChange={(v) => setIncludeDraft(v === true)} />
          {t('capacity.includeDraft')}
        </label>
      </div>
      {query.error && <p role="alert" className="text-sm text-danger-text">{(query.error as { response?: { data?: { error?: string } } }).response?.data?.error ?? t('common.failed')}</p>}
      {cap && (
        <>
          <ScrollRegion label={t('capacity.tableLabel')} className="relative rounded-md border border-border">
            <table className="w-full text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} sticky left-0 z-10 min-w-40 bg-muted text-left`}>{t('common.workCenter')}</th>
                  {cap.days.map((d) => (
                    <th key={d} className={`${th} min-w-14 text-center`}>
                      {t(`weekdays.${WEEKDAYS[(new Date(`${d}T00:00:00`).getDay() + 6) % 7]}`)}
                      <span className="block font-normal">{d.slice(8)}/{d.slice(5, 7)}</span>
                    </th>
                  ))}
                  <th className={`${th} min-w-24 text-right`}>{t('capacity.total')}</th>
                </tr>
              </thead>
              <tbody>
                {cap.workCenters.map((w) => (
                  <tr key={w.id} className="border-t border-border">
                    <td className="sticky left-0 z-10 bg-card px-2 py-1.5">
                      <p className="font-medium">{w.code}</p>
                      <p className="text-xs text-muted-foreground">{t('capacity.perDay', { hours: hours(w.dailyCapacity) })}</p>
                    </td>
                    {w.days.map((c) => {
                      const tone = loadTone(c.load, c.available);
                      return (
                        <td key={c.date} className="px-0.5 py-1">
                          <div className={cn('rounded px-1 py-1 text-center text-xs tabular-nums', TONE[tone])}
                            title={t('capacity.cellTitle', { date: formatDate(c.date), load: hours(c.load), available: hours(c.available) })}>
                            {tone === 'closed' ? t('capacity.closed') : hours(c.load)}
                            {tone !== 'closed' && <span className="block opacity-70">/{hours(c.available)}</span>}
                          </div>
                        </td>
                      );
                    })}
                    <td className="num px-2 py-1.5 text-right">
                      <span className={cn(num(w.utilizationPct) > 100 && 'font-medium text-danger-text')}>
                        {w.utilizationPct == null ? '—' : `${formatNumber(w.utilizationPct, { maxDecimals: 1 })}%`}
                      </span>
                      {w.overloadDays > 0 && <span className="block text-xs text-danger-text">{t('capacity.overloadDays', { count: w.overloadDays })}</span>}
                      {num(w.loadAfterRange) > 0 && <span className="block text-xs text-muted-foreground">{t('capacity.after', { hours: hours(w.loadAfterRange) })}</span>}
                    </td>
                  </tr>
                ))}
                {cap.workCenters.length === 0 && (
                  <tr><td colSpan={cap.days.length + 2} className="px-2 py-8 text-center text-muted-foreground">{t('capacity.noCenters')}</td></tr>
                )}
              </tbody>
            </table>
          </ScrollRegion>
          <section aria-labelledby="cap-ops" className="space-y-2">
            <h2 id="cap-ops" className="text-base font-semibold">{t('capacity.opsTitle')}</h2>
            <OpsTable rows={cap.operations} onOpenOrder={onOpenOrder} showLoad />
          </section>
        </>
      )}
    </div>
  );
}

function OpsTable({ rows, onOpenOrder, showLoad, onReport }: { rows: Operation[]; onOpenOrder: (id: string) => void; showLoad?: boolean;
  onReport?: (op: Operation) => void }) {
  const { t } = useTranslation('routing');
  return (
    <ScrollRegion label={t('capacity.opsTitle')} className="relative rounded-md border border-border">
      <table className="w-full min-w-[760px] text-sm">
        <thead className="bg-muted/50">
          <tr>
            <th className={`${th} text-left`}>{t('queue.cols.order')}</th>
            <th className={`${th} text-left`}>{t('queue.cols.op')}</th>
            <th className={`${th} text-left`}>{showLoad ? t('queue.cols.load') : t('queue.cols.schedule')}</th>
            <th className={`${th} text-right`}>{showLoad ? t('queue.cols.remaining') : t('queue.cols.hours')}</th>
            <th className={`${th} text-left`}>{t('queue.cols.status')}</th>
            {onReport && <th className={th}><span className="sr-only">{t('common.actions')}</span></th>}
          </tr>
        </thead>
        <tbody>
          {rows.map((op) => {
            const late = showLoad ? op.lateVsOrder : op.isLate;
            return (
              <tr key={op.id} className="border-t border-border align-top">
                <td className="px-2 py-1.5">
                  <DocumentLink onClick={() => onOpenOrder(op.productionOrderId)}>{op.orderNumber}</DocumentLink>
                  <span className="block text-xs text-muted-foreground">{op.itemName} · {formatNumber(op.plannedQty, { maxDecimals: 3 })} {op.unit}</span>
                </td>
                <td className="px-2 py-1.5"><span className="font-mono text-xs text-muted-foreground">{op.opNo}</span> {op.name}
                  <span className="block text-xs text-muted-foreground">{op.workCenterCode}</span></td>
                <td className={cn('whitespace-nowrap px-2 py-1.5', late && 'text-danger-text')}>
                  {showLoad ? `${formatDate(op.loadStart)} – ${formatDate(op.loadEnd)}` : op.plannedStart ? `${formatDate(op.plannedStart)} – ${formatDate(op.plannedEnd)}` : '—'}
                  {late && <span className="block text-xs">{t(showLoad ? 'queue.lateOrder' : 'queue.late')}</span>}
                </td>
                <td className="num px-2 py-1.5 text-right">{showLoad ? hours(op.remainingHours) : `${hours(op.actualHours)} / ${hours(op.plannedHours)}`}</td>
                <td className="px-2 py-1.5"><OpStatusBadge status={op.status} /></td>
                {onReport && (
                  <td className="px-2 py-1.5 text-right">
                    <Button size="sm" variant="outline" onClick={() => onReport(op)}><ClipboardCheck aria-hidden />{t('ops.report')}</Button>
                  </td>
                )}
              </tr>
            );
          })}
          {rows.length === 0 && <tr><td colSpan={onReport ? 6 : 5} className="px-2 py-8 text-center text-muted-foreground">{t('queue.empty')}</td></tr>}
        </tbody>
      </table>
    </ScrollRegion>
  );
}

export function QueueTab({ canEdit, onOpenOrder }: { canEdit: boolean; onOpenOrder: (orderId: string) => void }) {
  const { t } = useTranslation('routing');
  const [workCenterId, setWorkCenterId] = useState('');
  const [reporting, setReporting] = useState<Operation | null>(null);
  const query = useQuery({
    queryKey: ['routing', 'queue', workCenterId],
    queryFn: async () => (await api.get<Operation[]>(`${RT_BASE}/queue`, { params: { workCenterId: workCenterId || undefined } })).data,
    placeholderData: keepPreviousData,
  });
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('queue.hint')}</p>
      <div className="w-full sm:w-64"><WorkCenterSelect value={workCenterId} onChange={setWorkCenterId} /></div>
      <OpsTable rows={query.data ?? []} onOpenOrder={onOpenOrder} onReport={canEdit ? setReporting : undefined} />
      {reporting && <ReportDialog op={reporting} unit={reporting.unit} onClose={() => setReporting(null)} onDone={() => query.refetch()} />}
    </div>
  );
}
