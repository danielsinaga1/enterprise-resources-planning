/**
 * Bagian "Jadwal kirim" di detail Sales Order: jadwal per baris barang dengan alokasi terkirim (FIFO), status per hari ini,
 * tombol atur jadwal, dan riwayat perubahan.
 */
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { CalendarClock, ChevronDown } from 'lucide-react';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { ScrollRegion } from '../sales/dialog-parts-b';
import ScheduleDialog from './ScheduleDialog';
import SlotStatusBadge from './SlotStatusBadge';
import { qty, useOrderSchedule, type ScheduleEntry } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function OrderScheduleSection({ soId, canEdit }: { soId: string; canEdit: boolean }) {
  const { t } = useTranslation('schedule');
  const { data: schedule, isLoading } = useOrderSchedule(soId);
  const [editing, setEditing] = useState(false);
  const [showLogs, setShowLogs] = useState(false);
  if (isLoading || !schedule || schedule.lines.length === 0) return null;

  const entries = (list: ScheduleEntry[] | null, unit: string) => (list
    ? list.map((e) => `${e.date ? formatDate(e.date, 'short') : t('dialog.noDate')} ${qty(e.quantity)} ${unit}`).join(', ')
    : t('section.logDefault'));

  return (
    <section aria-labelledby={`schedule-${soId}`} className="space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 id={`schedule-${soId}`} className="flex items-center gap-2 text-sm font-semibold">
          <CalendarClock size={14} aria-hidden /> {t('section.title')}
        </h3>
        {schedule.editable && canEdit && (
          <Button variant="outline" size="sm" className="max-sm:h-11" onClick={() => setEditing(true)}>{t('section.edit')}</Button>
        )}
      </div>
      <ScrollRegion label={t('section.tableLabel')} className="border border-border">
        <table className="w-full min-w-[36rem] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th scope="col" className={`${th} text-left`}>{t('cols.plannedDate')}</th>
              <th scope="col" className={`${th} text-right`}>{t('cols.quantity')}</th>
              <th scope="col" className={`${th} text-right`}>{t('cols.delivered')}</th>
              <th scope="col" className={`${th} text-left`}>{t('cols.status')}</th>
            </tr>
          </thead>
          {schedule.lines.map((line) => (
            <tbody key={line.salesOrderItemId} className="border-t border-border">
              <tr className="bg-muted/20">
                <th scope="rowgroup" colSpan={4} className="px-2 py-1.5 text-left font-normal">
                  <span className="font-medium">{line.itemName}</span>
                  <span className="ml-2 text-xs text-muted-foreground">
                    {line.explicit ? t('section.explicit', { count: line.slots.filter((s) => s.id).length }) : t('section.followsOrder')}
                  </span>
                </th>
              </tr>
              {line.slots.map((s, i) => (
                <tr key={s.id ?? `${line.salesOrderItemId}-${i}`} className="border-t border-border/60 align-top">
                  <td className="px-2 py-1.5">
                    {s.date ? formatDate(s.date) : <span className="text-muted-foreground">{t('dialog.noDate')}</span>}
                    {s.notes && <span className="block text-xs text-muted-foreground">{s.notes}</span>}
                  </td>
                  <td className="num px-2 py-1.5 text-right">{qty(s.quantity)} {line.unit}</td>
                  <td className="num px-2 py-1.5 text-right">{qty(s.delivered)}</td>
                  <td className="px-2 py-1.5">
                    <SlotStatusBadge slot={s} />
                    {s.completedOn && (
                      <span className="block text-xs text-muted-foreground">
                        {t('section.completed', { date: formatDate(s.completedOn), number: s.completedBy ?? '—' })}
                      </span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          ))}
        </table>
      </ScrollRegion>
      {schedule.logs.length > 0 && (
        <div>
          <Button variant="ghost" size="sm" className="max-sm:h-11" aria-expanded={showLogs} onClick={() => setShowLogs(!showLogs)}>
            <ChevronDown aria-hidden className={cn('transition-transform', showLogs && 'rotate-180')} />
            {t('section.history', { count: schedule.logs.length })}
          </Button>
          {showLogs && (
            <ol className="mt-1 space-y-2 text-xs">
              {schedule.logs.map((log) => (
                <li key={log.id} className="rounded-md border border-border px-3 py-2">
                  <p className="text-muted-foreground">{formatDateTime(log.createdAt)} · {log.changedBy ?? '—'}</p>
                  {log.reason && <p className="mt-0.5">{t('section.reason', { reason: log.reason })}</p>}
                  <ul className="mt-1 space-y-0.5">
                    {log.changes.map((c) => (
                      <li key={c.salesOrderItemId}>
                        <span className="font-medium">{c.itemName}</span>: {entries(c.before, c.unit)} → {entries(c.after, c.unit)}
                      </li>
                    ))}
                  </ul>
                </li>
              ))}
            </ol>
          )}
        </div>
      )}
      {editing && <ScheduleDialog schedule={schedule} onClose={() => setEditing(false)} />}
    </section>
  );
}
