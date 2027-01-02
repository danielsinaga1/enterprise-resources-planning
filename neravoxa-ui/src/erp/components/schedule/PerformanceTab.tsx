/**
 * Ketepatan kirim (on-time delivery): jadwal bertanggal rencana dalam periode, tepat waktu bila terkirim penuh paling lambat
 * tanggal rencana + toleransi. Ringkasan, per bulan, per pelanggan, dan daftar jadwal terlambat.
 */
import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { LOCALE, formatDate, formatNumber } from '@/lib/format';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { ComboboxFilter, DateInput, DocumentLink, Field } from '@/components/shared';
import { ScrollRegion } from '../sales/dialog-parts-b';
import { addMonths, DS_BASE, DS_KEY, num, qty, type Num, type PerfTally, type Performance } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const TOLERANCES = [0, 1, 2, 3, 5, 7];

function today(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

function pct(v: Num): string {
  return v === null || v === undefined ? '—' : `${formatNumber(v, { maxDecimals: 1 })}%`;
}

function PctBar({ value }: { value: Num }) {
  const n = value === null || value === undefined ? null : Math.max(0, Math.min(100, num(value)));
  return (
    <div className="flex items-center justify-end gap-2">
      <span className="num w-14 text-right">{pct(value)}</span>
      <span aria-hidden className="hidden h-1.5 w-24 overflow-hidden rounded-full bg-muted sm:block">
        {n !== null && <span className={cn('block h-full rounded-full', n >= 90 ? 'bg-success' : n >= 70 ? 'bg-warning' : 'bg-danger')} style={{ width: `${n}%` }} />}
      </span>
    </div>
  );
}

/** "2026-11" → "November 2026" sesuai bahasa antarmuka. */
function monthLabel(month: string): string {
  const [y, m] = month.split('-').map(Number);
  return new Intl.DateTimeFormat(LOCALE, { month: 'long', year: 'numeric' }).format(new Date(y, m - 1, 1));
}

function TallyHead() {
  const { t } = useTranslation('schedule');
  return (
    <>
      <th scope="col" className={`${th} text-right`}>{t('perf.cols.onTime')}</th>
      <th scope="col" className={`${th} text-right`}>{t('perf.cols.late')}</th>
      <th scope="col" className={`${th} text-right`}>{t('perf.cols.openLate')}</th>
      <th scope="col" className={`${th} text-right`}>{t('perf.cols.notDue')}</th>
      <th scope="col" className={`${th} text-right`}>{t('perf.cols.onTimePct')}</th>
    </>
  );
}

function TallyCells({ v }: { v: PerfTally }) {
  return (
    <>
      <td className="num px-2 py-1.5 text-right">{v.onTime}</td>
      <td className="num px-2 py-1.5 text-right">{v.late}</td>
      <td className={cn('num px-2 py-1.5 text-right', v.openLate > 0 && 'text-danger-text')}>{v.openLate}</td>
      <td className="num px-2 py-1.5 text-right">{v.notDue}</td>
      <td className="px-2 py-1.5"><PctBar value={v.onTimePct} /></td>
    </>
  );
}

export default function PerformanceTab({ onOpenOrder }: { onOpenOrder: (soId: string) => void }) {
  const { t } = useTranslation('schedule');
  const end = today();
  const [from, setFrom] = useState(`${addMonths(end, -2).slice(0, 8)}01`);
  const [to, setTo] = useState(end);
  const [partyId, setPartyId] = useState('');
  const [tolerance, setTolerance] = useState('0');
  const partyPicker = usePartyPicker({ type: 'Customer', selectedId: partyId || null });
  const query = useQuery({
    queryKey: [DS_KEY, 'performance', from, to, partyId, tolerance],
    queryFn: async () => (await api.get<Performance>(`${DS_BASE}/performance`, {
      params: { from: from || undefined, to: to || undefined, partyId: partyId || undefined, toleranceDays: tolerance },
    })).data,
    placeholderData: keepPreviousData,
  });
  const p = query.data;
  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">{t('perf.hint')}</p>
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('perf.from')} className="w-40"><DateInput value={from} onChange={setFrom} /></Field>
        <Field label={t('perf.to')} className="w-40"><DateInput value={to} onChange={setTo} /></Field>
        <div className="w-full sm:w-60">
          <ComboboxFilter label={t('cols.customer')} allLabel={t('plan.allCustomers')} searchPlaceholder={t('plan.customerSearch')}
            value={partyId} onChange={setPartyId} {...partyPicker.pickerProps} className="w-full" />
        </div>
        <Field label={t('perf.tolerance')} className="w-44">
          {(control) => (
            <Select value={tolerance} onValueChange={setTolerance}>
              <SelectTrigger {...control}><SelectValue /></SelectTrigger>
              <SelectContent>
                {TOLERANCES.map((d) => <SelectItem key={d} value={String(d)}>{t('perf.toleranceDays', { count: d })}</SelectItem>)}
              </SelectContent>
            </Select>
          )}
        </Field>
      </div>
      {query.error && <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-sm text-danger-text">{(query.error as { response?: { data?: { error?: string } } }).response?.data?.error ?? t('common.failed')}</p>}

      {p && (
        <>
          <div className="grid grid-cols-2 gap-3 lg:grid-cols-5">
            <div className="col-span-2 rounded-md border border-border p-3 lg:col-span-1">
              <p className="text-xs text-muted-foreground">{t('perf.cards.onTimePct')}</p>
              <p className="num text-2xl font-semibold">{pct(p.totals.onTimePct)}</p>
              <p className="text-xs text-muted-foreground">{t('perf.cards.measured', { count: p.totals.onTime + p.totals.late + p.totals.openLate })}</p>
            </div>
            <Card label={t('perf.cards.onTime')} value={p.totals.onTime} />
            <Card label={t('perf.cards.late')} value={p.totals.late} />
            <Card label={t('perf.cards.openLate')} value={p.totals.openLate} danger={p.totals.openLate > 0} />
            <Card label={t('perf.cards.avgDaysLate')} value={p.totals.avgDaysLate === null ? '—' : t('perf.days', { count: num(p.totals.avgDaysLate), days: formatNumber(p.totals.avgDaysLate, { maxDecimals: 1 }) })} />
          </div>

          {p.totals.rows === 0 ? (
            <p className="text-sm text-muted-foreground">{t('perf.empty')}</p>
          ) : (
            <>
              <ScrollRegion label={t('perf.byMonth')} className="border border-border">
                <table className="w-full min-w-[36rem] text-sm">
                  <thead className="bg-muted/50">
                    <tr><th scope="col" className={`${th} text-left`}>{t('perf.cols.month')}</th><TallyHead /></tr>
                  </thead>
                  <tbody>
                    {p.byMonth.map((m) => (
                      <tr key={m.month} className="border-t border-border">
                        <th scope="row" className="px-2 py-1.5 text-left font-normal">{monthLabel(m.month)}</th>
                        <TallyCells v={m} />
                      </tr>
                    ))}
                  </tbody>
                </table>
              </ScrollRegion>

              <ScrollRegion label={t('perf.byCustomer')} className="border border-border">
                <table className="w-full min-w-[40rem] text-sm">
                  <thead className="bg-muted/50">
                    <tr><th scope="col" className={`${th} text-left`}>{t('cols.customer')}</th><TallyHead /></tr>
                  </thead>
                  <tbody>
                    {p.byCustomer.map((c) => (
                      <tr key={c.partyId} className="border-t border-border">
                        <th scope="row" className="px-2 py-1.5 text-left font-normal">
                          <span className="block">{c.partyName}</span>
                          {c.avgDaysLate !== null && <span className="block text-xs text-muted-foreground">{t('perf.avgLate', { days: formatNumber(c.avgDaysLate, { maxDecimals: 1 }) })}</span>}
                        </th>
                        <TallyCells v={c} />
                      </tr>
                    ))}
                  </tbody>
                </table>
              </ScrollRegion>

              <div className="space-y-2">
                <p className="text-sm font-medium">{t('perf.lateTitle', { count: p.lateRowCount })}</p>
                {p.lateRows.length === 0 ? (
                  <p className="text-sm text-muted-foreground">{t('perf.noLate')}</p>
                ) : (
                  <ScrollRegion label={t('perf.lateTitle', { count: p.lateRowCount })} className="border border-border">
                    <table className="w-full min-w-[44rem] text-sm">
                      <thead className="bg-muted/50">
                        <tr>
                          <th scope="col" className={`${th} text-left`}>{t('cols.order')}</th>
                          <th scope="col" className={`${th} text-left`}>{t('cols.item')}</th>
                          <th scope="col" className={`${th} text-left`}>{t('cols.plannedDate')}</th>
                          <th scope="col" className={`${th} text-left`}>{t('perf.cols.completed')}</th>
                          <th scope="col" className={`${th} text-right`}>{t('perf.cols.daysLate')}</th>
                        </tr>
                      </thead>
                      <tbody>
                        {p.lateRows.map((r) => (
                          <tr key={r.key} className="border-t border-border align-top">
                            <th scope="row" className="px-2 py-1.5 text-left font-normal">
                              <DocumentLink onClick={() => onOpenOrder(r.salesOrderId)}>{r.soNumber}</DocumentLink>
                              <span className="block text-xs text-muted-foreground">{r.partyName}</span>
                            </th>
                            <td className="px-2 py-1.5">
                              <span className="block">{r.itemName}</span>
                              <span className="block text-xs text-muted-foreground">{qty(r.quantity)} {r.unit}</span>
                            </td>
                            <td className="px-2 py-1.5">{formatDate(r.plannedDate)}</td>
                            <td className="px-2 py-1.5">
                              {r.completedOn ? (
                                <>
                                  <span className="block">{formatDate(r.completedOn)}</span>
                                  <span className="block font-mono text-xs text-muted-foreground">{r.completedBy}</span>
                                </>
                              ) : (
                                <span className="text-danger-text">{t('perf.notDelivered', { delivered: qty(r.delivered), unit: r.unit })}</span>
                              )}
                            </td>
                            <td className="num px-2 py-1.5 text-right font-medium">{r.daysLate}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </ScrollRegion>
                )}
              </div>
            </>
          )}
        </>
      )}
    </div>
  );
}

function Card({ label, value, danger }: { label: string; value: number | string; danger?: boolean }) {
  return (
    <div className="rounded-md border border-border p-3">
      <p className="text-xs text-muted-foreground">{label}</p>
      <p className={cn('num text-lg font-semibold', danger && 'text-danger-text')}>{value}</p>
    </div>
  );
}
