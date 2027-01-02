/** Laporan mutu: per pemasok (penerimaan) & per item (penerimaan/produksi), serta riwayat nilai satu parameter. */
import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Download } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { exportToExcel } from '@/lib/exportExcel';
import { Button } from '@/components/ui/button';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DateInput, Field, StatusBadge } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { useInventoryItemOptions } from '../toll/common';
import { QC_BASE, num, qty, specLabel, val, type Num, type Stage } from './common';

interface SummaryRow {
  inspections: number;
  passed: number;
  failed: number;
  conditional: number;
  quantity: Num;
  rejected: Num;
  passRate: Num;
  acceptRate: Num;
}

interface Summary {
  suppliers: Array<SummaryRow & { partyId: string; partyName: string }>;
  items: Array<SummaryRow & { itemId: string; itemCode: string; itemName: string; unit: string; stage: Stage }>;
}

interface Trend {
  data: Array<{ inspectionNumber: string; inspectedAt: string; stage: Stage; value: Num; minValue: Num; maxValue: Num; unit: string | null; passed: boolean | null }>;
  params: string[];
}

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const td = 'num px-2 py-1.5 text-right';

export default function ReportsTab() {
  const { t } = useTranslation('quality');
  const [startDate, setStartDate] = useState('');
  const [endDate, setEndDate] = useState('');
  const { data: summary, isLoading } = useQuery({
    queryKey: ['quality', 'summary', startDate, endDate],
    queryFn: async () => (await api.get<Summary>(`${QC_BASE}/reports/summary`, { params: { startDate: startDate || undefined, endDate: endDate || undefined } })).data,
  });
  const rate = (r: SummaryRow) => (r.passRate == null ? '—' : `${qty(r.passRate)}%`);
  const exportSuppliers = () => {
    void exportToExcel((summary?.suppliers ?? []).map((r) => ({
      [t('reports.cols.supplier')]: r.partyName,
      [t('reports.cols.inspections')]: r.inspections,
      [t('results.Passed')]: r.passed,
      [t('results.Conditional')]: r.conditional,
      [t('results.Failed')]: r.failed,
      [t('reports.cols.passRate')]: r.passRate == null ? '' : num(r.passRate),
      [t('reports.cols.rejected')]: num(r.rejected),
    })), `Mutu-Pemasok_${startDate || 'awal'}_${endDate || 'kini'}`);
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('reports.start')} className="w-44"><DateInput value={startDate} onChange={setStartDate} /></Field>
        <Field label={t('reports.end')} className="w-44"><DateInput value={endDate} onChange={setEndDate} /></Field>
        <Button variant="outline" className="ml-auto" disabled={!summary?.suppliers.length} onClick={exportSuppliers}>
          <Download aria-hidden />{t('reports.exportSuppliers')}
        </Button>
      </div>

      <section>
        <h3 className="mb-1.5 text-sm font-medium">{t('reports.suppliers')}</h3>
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th className={`${th} text-left`}>{t('reports.cols.supplier')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.inspections')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.breakdown')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.passRate')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.rejected')}</th>
              </tr>
            </thead>
            <tbody>
              {(summary?.suppliers ?? []).map((r) => (
                <tr key={r.partyId} className="border-t border-border">
                  <td className="px-2 py-1.5">{r.partyName}</td>
                  <td className={td}>{r.inspections}</td>
                  <td className={td}>{t('reports.breakdown', { passed: r.passed, conditional: r.conditional, failed: r.failed })}</td>
                  <td className={`${td} font-medium`}>{rate(r)}</td>
                  <td className={td}>{qty(r.rejected)}</td>
                </tr>
              ))}
              {!isLoading && (summary?.suppliers.length ?? 0) === 0 && (
                <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('reports.empty')}</td></tr>
              )}
            </tbody>
          </table>
        </div>
      </section>

      <section>
        <h3 className="mb-1.5 text-sm font-medium">{t('reports.items')}</h3>
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th className={`${th} text-left`}>{t('reports.cols.item')}</th>
                <th className={`${th} text-left`}>{t('reports.cols.stage')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.inspections')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.passRate')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.rejected')}</th>
              </tr>
            </thead>
            <tbody>
              {(summary?.items ?? []).map((r) => (
                <tr key={`${r.itemId}-${r.stage}`} className="border-t border-border">
                  <td className="px-2 py-1.5">{r.itemName} <span className="text-xs text-muted-foreground">{r.itemCode}</span></td>
                  <td className="px-2 py-1.5">{t(`stages.${r.stage}`)}</td>
                  <td className={td}>{r.inspections}</td>
                  <td className={`${td} font-medium`}>{rate(r)}</td>
                  <td className={td}>{qty(r.rejected)} {r.unit}</td>
                </tr>
              ))}
              {!isLoading && (summary?.items.length ?? 0) === 0 && (
                <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('reports.empty')}</td></tr>
              )}
            </tbody>
          </table>
        </div>
      </section>

      <TrendSection />
    </div>
  );
}

/** Riwayat nilai satu parameter angka untuk satu item, dengan ringkasan min/rata-rata/maks dan jumlah di luar batas. */
function TrendSection() {
  const { t } = useTranslation('quality');
  const { data: items } = useInventoryItemOptions();
  const [itemId, setItemId] = useState('');
  const [param, setParam] = useState('');
  const { data } = useQuery({
    queryKey: ['quality', 'trend', itemId, param],
    queryFn: async () => (await api.get<Trend>(`${QC_BASE}/reports/trend`, { params: { itemId, param: param || '-' } })).data,
    enabled: !!itemId,
  });
  const stats = useMemo(() => {
    const values = (data?.data ?? []).map((d) => num(d.value));
    if (values.length === 0) return null;
    const sum = values.reduce((s, v) => s + v, 0);
    return { min: Math.min(...values), max: Math.max(...values), avg: sum / values.length, out: (data?.data ?? []).filter((d) => d.passed === false).length };
  }, [data]);
  return (
    <section className="space-y-2">
      <h3 className="text-sm font-medium">{t('reports.trend')}</h3>
      <div className="flex flex-wrap items-end gap-3">
        <div className="w-72">
          <ComboboxField label={t('reports.cols.item')} value={itemId} options={items ?? []} onChange={(v) => { setItemId(v); setParam(''); }}
            placeholder={t('reports.itemPlaceholder')} />
        </div>
        <Field label={t('reports.param')} className="w-56">
          {(control) => (
            <Select value={param} onValueChange={setParam} disabled={!data?.params.length}>
              <SelectTrigger {...control}><SelectValue placeholder={t('reports.paramPlaceholder')} /></SelectTrigger>
              <SelectContent>{(data?.params ?? []).map((p) => <SelectItem key={p} value={p}>{p}</SelectItem>)}</SelectContent>
            </Select>
          )}
        </Field>
      </div>
      {param && stats && (
        <p className="text-sm">{t('reports.stats', { min: val(stats.min), avg: val(stats.avg), max: val(stats.max), count: data?.data.length ?? 0, out: stats.out })}</p>
      )}
      {param && (data?.data.length ?? 0) > 0 && (
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th className={`${th} text-left`}>{t('reports.cols.date')}</th>
                <th className={`${th} text-left`}>{t('reports.cols.inspection')}</th>
                <th className={`${th} text-left`}>{t('reports.cols.spec')}</th>
                <th className={`${th} text-right`}>{t('reports.cols.value')}</th>
              </tr>
            </thead>
            <tbody>
              {(data?.data ?? []).map((d) => (
                <tr key={d.inspectionNumber} className="border-t border-border">
                  <td className="num px-2 py-1.5 text-muted-foreground">{formatDate(d.inspectedAt)}</td>
                  <td className="px-2 py-1.5">{d.inspectionNumber} <span className="text-xs text-muted-foreground">{t(`stages.${d.stage}`)}</span></td>
                  <td className="px-2 py-1.5 text-muted-foreground">{specLabel(d) || '—'}</td>
                  <td className={td}>
                    <span className="inline-flex items-center gap-1.5">
                      {val(d.value)}{d.unit ? ` ${d.unit}` : ''}
                      {d.passed === false && <StatusBadge status="out" label={t('inspect.outOfSpec')} tone="danger" />}
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {param && data && data.data.length === 0 && <p className="text-sm text-muted-foreground">{t('reports.noTrend')}</p>}
    </section>
  );
}
