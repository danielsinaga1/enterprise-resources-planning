/** Laba rugi per pusat biaya, dan baris jurnal pendapatan/beban yang belum dialokasi (penandaan massal). */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatRupiah } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DateInput, Field } from '@/components/shared';
import { FormError, ScrollRegion } from '../sales/dialog-parts-b';
import { CA_BASE, errorMessage, monthStartIso, num, todayIso, useCostCenters, type CostLine, type Num, type ProfitLossByCc } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const UNTAGGED = '';

function useRange() {
  const [startDate, setStartDate] = useState(monthStartIso());
  const [endDate, setEndDate] = useState(todayIso());
  return { startDate, endDate, setStartDate, setEndDate };
}

function RangeFields({ r }: { r: ReturnType<typeof useRange> }) {
  const { t } = useTranslation('costing');
  return (
    <div className="flex flex-wrap items-end gap-3">
      <Field label={t('range.start')} className="w-44"><DateInput value={r.startDate} onChange={r.setStartDate} /></Field>
      <Field label={t('range.end')} className="w-44"><DateInput value={r.endDate} onChange={r.setEndDate} /></Field>
    </div>
  );
}

export function ProfitLossTab({ onOpenUntagged }: { onOpenUntagged: () => void }) {
  const { t } = useTranslation('costing');
  const r = useRange();
  const { data, isLoading, error } = useQuery({
    queryKey: ['cost-accounting', 'pl', r.startDate, r.endDate],
    queryFn: async () => (await api.get<ProfitLossByCc>(`${CA_BASE}/reports/profit-loss`, { params: { startDate: r.startDate, endDate: r.endDate } })).data,
    enabled: !!r.startDate && !!r.endDate,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo(() => [...(data?.costCenters ?? []).map((c) => ({ key: c.id, label: c.code, title: c.name })),
    { key: UNTAGGED, label: t('pl.untagged'), title: t('pl.untagged') }], [data, t]);
  const sections = (['REVENUE', 'EXPENSE'] as const).map((rt) => ({ rt, rows: (data?.rows ?? []).filter((x) => x.rootType === rt) }));
  const sumCol = (rt: string, key: string) => (data?.rows ?? []).filter((x) => x.rootType === rt).reduce((s, x) => s + num(x.byCostCenter[key]), 0);
  return (
    <div className="space-y-3">
      <RangeFields r={r} />
      {error && <FormError message={errorMessage(error, t('common.failed'))} />}
      {data && num(data.untaggedAbs) > 0 && (
        <div className="flex flex-wrap items-center gap-2 rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text" role="status">
          <span className="flex-1">{t('pl.untaggedNote', { amount: formatRupiah(data.untaggedAbs) })}</span>
          <Button size="sm" variant="outline" onClick={onOpenUntagged}>{t('pl.openUntagged')}</Button>
        </div>
      )}
      <ScrollRegion label={t('pl.tableLabel')} className="border border-border">
        <table className="w-full min-w-[640px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} sticky left-0 bg-muted text-left`}>{t('pl.account')}</th>
              {columns.map((c) => <th key={c.key || 'none'} className={`${th} text-right`} title={c.title}>{c.label}</th>)}
              <th className={`${th} text-right`}>{t('pl.total')}</th>
            </tr>
          </thead>
          {sections.map(({ rt, rows }) => (
            <tbody key={rt}>
              <tr className="border-t border-border bg-muted/30"><td colSpan={columns.length + 2} className="px-2 py-1.5 text-xs font-semibold uppercase">{t(`pl.section.${rt}`)}</td></tr>
              {rows.map((x) => (
                <tr key={x.accountId} className="border-t border-border">
                  <td className="sticky left-0 bg-card px-2 py-1.5"><span className="font-mono text-xs text-muted-foreground">{x.accountNumber}</span> {x.accountName}</td>
                  {columns.map((c) => (
                    <td key={c.key || 'none'} className={cn('num px-2 py-1.5 text-right', c.key === UNTAGGED && num(x.byCostCenter[c.key]) !== 0 && 'text-warning-text')}>
                      {num(x.byCostCenter[c.key]) ? formatRupiah(x.byCostCenter[c.key]) : '—'}
                    </td>
                  ))}
                  <td className="num px-2 py-1.5 text-right font-medium">{formatRupiah(x.total)}</td>
                </tr>
              ))}
              <tr className="border-t border-border font-medium">
                <td className="sticky left-0 bg-card px-2 py-1.5">{t(`pl.subtotal.${rt}`)}</td>
                {columns.map((c) => <td key={c.key || 'none'} className="num px-2 py-1.5 text-right">{formatRupiah(sumCol(rt, c.key))}</td>)}
                <td className="num px-2 py-1.5 text-right">{formatRupiah(rt === 'REVENUE' ? data?.totalRevenue : data?.totalExpense)}</td>
              </tr>
            </tbody>
          ))}
          <tfoot>
            <tr className="border-t-2 border-border font-semibold">
              <td className="sticky left-0 bg-card px-2 py-2">{t('pl.net')}</td>
              {columns.map((c) => (
                <td key={c.key || 'none'} className={cn('num px-2 py-2 text-right', num(data?.netByCostCenter[c.key]) < 0 && 'text-danger-text')}>
                  {formatRupiah(data?.netByCostCenter[c.key] ?? 0)}
                </td>
              ))}
              <td className={cn('num px-2 py-2 text-right', num(data?.netIncome) < 0 && 'text-danger-text')}>{formatRupiah(data?.netIncome ?? 0)}</td>
            </tr>
          </tfoot>
        </table>
      </ScrollRegion>
      {!isLoading && data && data.rows.length === 0 && <p className="text-sm text-muted-foreground">{t('pl.empty')}</p>}
      <p className="text-xs text-muted-foreground">{t('pl.hint')}</p>
    </div>
  );
}

export function LinesTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('costing');
  const queryClient = useQueryClient();
  const r = useRange();
  const [status, setStatus] = useState<'untagged' | 'tagged' | 'all'>('untagged');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [target, setTarget] = useState('');
  const [error, setError] = useState('');
  const { data: centers } = useCostCenters(true);
  const { data, isLoading } = useQuery({
    queryKey: ['cost-accounting', 'lines', r.startDate, r.endDate, status],
    queryFn: async () => (await api.get<{ data: CostLine[]; total: number; totalAmount: Num }>(`${CA_BASE}/lines`,
      { params: { startDate: r.startDate, endDate: r.endDate, status, limit: 500 } })).data,
    enabled: !!r.startDate && !!r.endDate,
    placeholderData: keepPreviousData,
  });
  const rows = data?.data ?? [];
  const assign = useMutation({
    mutationFn: async () => (await api.post<{ updated: number }>(`${CA_BASE}/lines/assign`, { lineIds: [...selected], costCenterId: target || null })).data,
    onSuccess: (res) => {
      toast.success(t('lines.assigned', { count: res.updated }));
      setSelected(new Set());
      setError('');
      queryClient.invalidateQueries({ queryKey: ['cost-accounting'] });
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const toggle = (id: string, on: boolean) => setSelected((s) => { const n = new Set(s); if (on) n.add(id); else n.delete(id); return n; });
  const allOn = rows.length > 0 && rows.every((x) => selected.has(x.id));
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-end gap-3">
        <RangeFields r={r} />
        <Field label={t('lines.show')} className="w-56">
          {(control) => (
            <Select value={status} onValueChange={(v) => { setStatus(v as typeof status); setSelected(new Set()); }}>
              <SelectTrigger {...control}><SelectValue /></SelectTrigger>
              <SelectContent>{(['untagged', 'tagged', 'all'] as const).map((s) => <SelectItem key={s} value={s}>{t(`lines.status.${s}`)}</SelectItem>)}</SelectContent>
            </Select>
          )}
        </Field>
      </div>
      <p className="text-sm text-muted-foreground">{t('lines.hint')}</p>
      {canEdit && (
        <div className="flex flex-wrap items-end gap-2 rounded-md border border-border bg-muted/30 p-3">
          <Field label={t('lines.target')} className="w-64">
            {(control) => (
              <Select value={target || '__none__'} onValueChange={(v) => setTarget(v === '__none__' ? '' : v)}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value="__none__">{t('lines.clear')}</SelectItem>
                  {(centers ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name}</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          <Button onClick={() => assign.mutate()} disabled={selected.size === 0 || assign.isPending}>
            {t('lines.apply', { count: selected.size })}
          </Button>
        </div>
      )}
      <FormError message={error} />
      <ScrollRegion label={t('lines.tableLabel')} className="border border-border">
        <table className="w-full min-w-[720px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              {canEdit && <th className={`${th} w-10`}><Checkbox aria-label={t('lines.selectAll')} checked={allOn} onCheckedChange={(v) => setSelected(v === true ? new Set(rows.map((x) => x.id)) : new Set())} /></th>}
              <th className={`${th} text-left`}>{t('lines.cols.journal')}</th>
              <th className={`${th} text-left`}>{t('lines.cols.account')}</th>
              <th className={`${th} text-right`}>{t('lines.cols.amount')}</th>
              <th className={`${th} text-left`}>{t('lines.cols.costCenter')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((x) => (
              <tr key={x.id} className="border-t border-border align-top">
                {canEdit && <td className="px-2 py-1.5"><Checkbox aria-label={t('lines.select', { number: x.entryNumber })} checked={selected.has(x.id)} onCheckedChange={(v) => toggle(x.id, v === true)} /></td>}
                <td className="px-2 py-1.5">
                  <span className="font-mono text-xs">{x.entryNumber}</span> <span className="text-xs text-muted-foreground">{formatDate(x.date)}</span>
                  <span className="block max-w-80 truncate text-xs text-muted-foreground" title={x.description ?? x.narration ?? ''}>{x.description || x.narration}</span>
                </td>
                <td className="px-2 py-1.5"><span className="font-mono text-xs text-muted-foreground">{x.accountNumber}</span> {x.accountName}</td>
                <td className="num px-2 py-1.5 text-right">{formatRupiah(x.amount)}</td>
                <td className="px-2 py-1.5 text-xs">
                  {x.costCenterId ? <>{x.costCenterCode} · {x.costCenterName}<span className="block text-muted-foreground">{t(`lines.source.${x.source}`)}</span></>
                    : <span className="text-warning-text">{t('lines.none')}</span>}
                </td>
              </tr>
            ))}
            {!isLoading && rows.length === 0 && <tr><td colSpan={5} className="px-2 py-8 text-center text-muted-foreground">{t(`lines.empty.${status}`)}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
      {data && <p className="text-xs text-muted-foreground">{t('lines.summary', { count: data.total, amount: formatRupiah(data.totalAmount) })}</p>}
    </div>
  );
}
