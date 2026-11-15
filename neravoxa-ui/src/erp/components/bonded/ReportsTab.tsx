/**
 * Laporan IT Inventory Kawasan Berikat: pemasukan & pengeluaran per dokumen pabean, pertanggungjawaban mutasi per
 * kelompok barang, dan konversi produksi. Setiap laporan bisa diunduh sebagai Excel.
 */
import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Download } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { exportToExcel } from '@/lib/exportExcel';
import { Button } from '@/components/ui/button';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DateInput, Field } from '@/components/shared';
import { GROUPS, KB_BASE, amount, money, num, qty, monthStartIso, todayIso, type Num } from './common';

const REPORTS = ['inbound', 'outbound', ...GROUPS.map((g) => `mutation-${g}`), 'production'] as const;
type Report = (typeof REPORTS)[number];

interface DocLineRow {
  documentId: string;
  docTypeCode: string;
  registrationNumber: string;
  registrationDate: string;
  ajuNumber: string | null;
  sourceNumber: string;
  sourceDate: string;
  partyName: string | null;
  countryCode: string | null;
  itemCode: string;
  itemName: string;
  unit: string;
  hsCode: string | null;
  warehouseName: string | null;
  quantity: Num;
  currency: string;
  value: Num;
  valueIdr: Num;
}

interface DocReport {
  data: DocLineRow[];
  totals: { documents: number; lines: number; valueIdr: Num; quantityByUnit: Array<{ unit: string; quantity: Num }> };
}

interface MutationRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  kbCategory: string;
  hsCode: string | null;
  opening: Num;
  inbound: Num;
  outbound: Num;
  adjustment: Num;
  closing: Num;
  opnameQty: Num;
  difference: Num;
  note: string | null;
}

interface MutationReport {
  data: MutationRow[];
  allWarehousesBonded: boolean;
  totals: { items: number; withDifference: number };
}

interface ProductionReport {
  data: Array<{ id: string; runNumber: string; date: string; yieldPct: Num; lines: Array<{ lineType: string; isByProduct: boolean; itemCode: string; itemName: string; unit: string; kbCategory: string | null; quantity: Num }> }>;
  totals: Array<{ lineType: string; isByProduct: boolean; itemCode: string; itemName: string; unit: string; quantity: Num }>;
}

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const td = 'num px-2 py-1.5 text-right';

export default function ReportsTab() {
  const { t } = useTranslation('bonded');
  const [report, setReport] = useState<Report>('mutation-material');
  const [startDate, setStartDate] = useState(monthStartIso());
  const [endDate, setEndDate] = useState(todayIso());
  const params = { startDate, endDate };
  const isDoc = report === 'inbound' || report === 'outbound';
  const isMutation = report.startsWith('mutation-');

  const query = useQuery({
    queryKey: ['bonded', 'report', report, startDate, endDate],
    queryFn: async () => {
      if (isDoc) return (await api.get<DocReport>(`${KB_BASE}/reports/${report}`, { params })).data;
      if (isMutation) return (await api.get<MutationReport>(`${KB_BASE}/reports/mutation`, { params: { ...params, group: report.slice(9) } })).data;
      return (await api.get<ProductionReport>(`${KB_BASE}/reports/production`, { params })).data;
    },
    enabled: !!startDate && !!endDate,
  });

  const title = t(`reports.types.${report}`);
  const fileName = `${title.replace(/[^A-Za-z0-9]+/g, '-')}_${startDate}_${endDate}`;
  const exportExcel = () => {
    if (!query.data) return;
    if (isDoc) {
      const d = query.data as DocReport;
      void exportToExcel(d.data.map((r, i) => ({
        [t('reports.cols.no')]: i + 1,
        [t('reports.cols.docType')]: r.docTypeCode,
        [t('reports.cols.regNumber')]: r.registrationNumber,
        [t('reports.cols.regDate')]: r.registrationDate,
        [t(`reports.cols.sourceNumber.${report}`)]: r.sourceNumber,
        [t(`reports.cols.sourceDate.${report}`)]: r.sourceDate.slice(0, 10),
        [t(`reports.cols.party.${report}`)]: r.partyName ?? '',
        [t('reports.cols.itemCode')]: r.itemCode,
        [t('reports.cols.item')]: r.itemName,
        [t('reports.cols.hs')]: r.hsCode ?? '',
        [t('reports.cols.unit')]: r.unit,
        [t('reports.cols.qty')]: num(r.quantity),
        [t('reports.cols.currency')]: r.currency,
        [t('reports.cols.value')]: num(r.value),
        [t('reports.cols.warehouse')]: r.warehouseName ?? '',
      })), fileName);
    } else if (isMutation) {
      const d = query.data as MutationReport;
      void exportToExcel(d.data.map((r, i) => ({
        [t('reports.cols.no')]: i + 1,
        [t('reports.cols.itemCode')]: r.itemCode,
        [t('reports.cols.item')]: r.itemName,
        [t('reports.cols.unit')]: r.unit,
        [t('reports.cols.opening')]: num(r.opening),
        [t('reports.cols.inbound')]: num(r.inbound),
        [t('reports.cols.outbound')]: num(r.outbound),
        [t('reports.cols.adjustment')]: num(r.adjustment),
        [t('reports.cols.closing')]: num(r.closing),
        [t('reports.cols.opname')]: r.opnameQty == null ? '' : num(r.opnameQty),
        [t('reports.cols.difference')]: r.difference == null ? '' : num(r.difference),
        [t('reports.cols.note')]: r.note ? t(`reports.notes.${r.note}`) : '',
      })), fileName);
    } else {
      const d = query.data as ProductionReport;
      void exportToExcel(d.data.flatMap((run) => run.lines.map((l) => ({
        [t('reports.cols.run')]: run.runNumber,
        [t('reports.cols.date')]: run.date.slice(0, 10),
        [t('reports.cols.lineType')]: t(`reports.lineTypes.${l.lineType === 'Input' ? 'Input' : l.isByProduct ? 'ByProduct' : 'Output'}`),
        [t('reports.cols.itemCode')]: l.itemCode,
        [t('reports.cols.item')]: l.itemName,
        [t('reports.cols.unit')]: l.unit,
        [t('reports.cols.qty')]: num(l.quantity),
      }))), fileName);
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('reports.type')} className="w-72">
          {(control) => (
            <Select value={report} onValueChange={(v) => setReport((v ?? report) as Report)}>
              <SelectTrigger {...control}><SelectValue /></SelectTrigger>
              <SelectContent>{REPORTS.map((r) => <SelectItem key={r} value={r}>{t(`reports.types.${r}`)}</SelectItem>)}</SelectContent>
            </Select>
          )}
        </Field>
        <Field label={t('reports.start')} className="w-44"><DateInput value={startDate} onChange={setStartDate} /></Field>
        <Field label={t('reports.end')} className="w-44"><DateInput value={endDate} onChange={setEndDate} /></Field>
        <Button variant="outline" onClick={exportExcel} disabled={!query.data}><Download aria-hidden />{t('reports.exportExcel')}</Button>
      </div>
      <p className="text-sm text-muted-foreground">{t(`reports.hints.${isDoc ? 'document' : isMutation ? 'mutation' : 'production'}`)}</p>

      {query.isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
      {query.error && <p className="text-sm text-danger-text">{(query.error as { response?: { data?: { error?: string } } }).response?.data?.error ?? t('common.failed')}</p>}

      {isDoc && query.data && <DocTable report={report} data={query.data as DocReport} />}
      {isMutation && query.data && <MutationTable data={query.data as MutationReport} />}
      {report === 'production' && query.data && <ProductionTable data={query.data as ProductionReport} />}
    </div>
  );
}

function DocTable({ report, data }: { report: Report; data: DocReport }) {
  const { t } = useTranslation('bonded');
  return (
    <div className="space-y-2">
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('reports.cols.document')}</th>
              <th className={`${th} text-left`}>{t(`reports.cols.sourceNumber.${report}`)}</th>
              <th className={`${th} text-left`}>{t(`reports.cols.party.${report}`)}</th>
              <th className={`${th} text-left`}>{t('reports.cols.item')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.qty')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.value')}</th>
            </tr>
          </thead>
          <tbody>
            {data.data.map((r, i) => (
              <tr key={`${r.documentId}-${i}`} className="border-t border-border align-top">
                <td className="px-2 py-1.5">
                  <span className="font-medium">{r.docTypeCode} {r.registrationNumber}</span>
                  <span className="block text-xs text-muted-foreground">{formatDate(r.registrationDate)}{r.ajuNumber ? ` · Aju ${r.ajuNumber}` : ''}</span>
                </td>
                <td className="px-2 py-1.5">{r.sourceNumber}<span className="block text-xs text-muted-foreground">{formatDate(r.sourceDate)}</span></td>
                <td className="px-2 py-1.5">{r.partyName ?? '—'}{r.countryCode ? <span className="text-xs text-muted-foreground"> · {r.countryCode}</span> : null}</td>
                <td className="px-2 py-1.5">{r.itemName}<span className="block text-xs text-muted-foreground">{r.itemCode}{r.hsCode ? ` · HS ${r.hsCode}` : ''}</span></td>
                <td className={td}>{qty(r.quantity)} {r.unit}</td>
                <td className={td}>{amount(r.value, r.currency)}</td>
              </tr>
            ))}
            {data.data.length === 0 && <tr><td colSpan={6} className="px-2 py-6 text-center text-muted-foreground">{t('reports.empty')}</td></tr>}
          </tbody>
        </table>
      </div>
      {data.data.length > 0 && (
        <p className="text-sm text-muted-foreground">
          {t('reports.docTotals', { documents: data.totals.documents, lines: data.totals.lines, value: money(data.totals.valueIdr) })}
          {' · '}{data.totals.quantityByUnit.map((q) => `${qty(q.quantity)} ${q.unit}`).join(', ')}
        </p>
      )}
    </div>
  );
}

function MutationTable({ data }: { data: MutationReport }) {
  const { t } = useTranslation('bonded');
  return (
    <div className="space-y-2">
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('reports.cols.item')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.opening')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.inbound')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.outbound')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.adjustment')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.closing')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.opname')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.difference')}</th>
            </tr>
          </thead>
          <tbody>
            {data.data.map((r) => (
              <tr key={r.itemId} className="border-t border-border">
                <td className="px-2 py-1.5">
                  {r.itemName}
                  <span className="block text-xs text-muted-foreground">{r.itemCode} · {r.unit} · {t(`categories.${r.kbCategory}`)}</span>
                </td>
                <td className={td}>{qty(r.opening)}</td>
                <td className={td}>{qty(r.inbound)}</td>
                <td className={td}>{qty(r.outbound)}</td>
                <td className={td}>{qty(r.adjustment)}</td>
                <td className={`${td} font-semibold`}>{qty(r.closing)}</td>
                <td className={td}>{r.opnameQty == null ? '—' : qty(r.opnameQty)}</td>
                <td className={`${td} ${r.difference != null && num(r.difference) !== 0 ? 'text-danger-text font-medium' : ''}`}>
                  {r.difference == null ? '—' : qty(r.difference)}
                </td>
              </tr>
            ))}
            {data.data.length === 0 && <tr><td colSpan={8} className="px-2 py-6 text-center text-muted-foreground">{t('reports.empty')}</td></tr>}
          </tbody>
        </table>
      </div>
      <p className="text-sm text-muted-foreground">
        {t('reports.mutationTotals', { items: data.totals.items, diff: data.totals.withDifference })}
        {' · '}{t(data.allWarehousesBonded ? 'reports.scopeAll' : 'reports.scopeSome')}
      </p>
    </div>
  );
}

function ProductionTable({ data }: { data: ProductionReport }) {
  const { t } = useTranslation('bonded');
  const label = (l: { lineType: string; isByProduct: boolean }) =>
    t(`reports.lineTypes.${l.lineType === 'Input' ? 'Input' : l.isByProduct ? 'ByProduct' : 'Output'}`);
  return (
    <div className="space-y-4">
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('reports.cols.run')}</th>
              <th className={`${th} text-left`}>{t('reports.cols.lineType')}</th>
              <th className={`${th} text-left`}>{t('reports.cols.item')}</th>
              <th className={`${th} text-right`}>{t('reports.cols.qty')}</th>
            </tr>
          </thead>
          <tbody>
            {data.data.flatMap((run) => run.lines.map((l, i) => (
              <tr key={`${run.id}-${i}`} className={`border-t border-border ${i === 0 ? '' : 'border-dashed'}`}>
                <td className="px-2 py-1.5">{i === 0 ? <><span className="font-medium">{run.runNumber}</span><span className="block text-xs text-muted-foreground">{formatDate(run.date)}</span></> : null}</td>
                <td className="px-2 py-1.5 text-xs">{label(l)}</td>
                <td className="px-2 py-1.5">{l.itemName}<span className="block text-xs text-muted-foreground">{l.itemCode}{l.kbCategory ? ` · ${t(`categories.${l.kbCategory}`)}` : ''}</span></td>
                <td className={td}>{qty(l.quantity)} {l.unit}</td>
              </tr>
            )))}
            {data.data.length === 0 && <tr><td colSpan={4} className="px-2 py-6 text-center text-muted-foreground">{t('reports.empty')}</td></tr>}
          </tbody>
        </table>
      </div>
      {data.totals.length > 0 && (
        <div>
          <p className="mb-1.5 text-sm font-medium">{t('reports.productionTotals')}</p>
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <tbody>
                {data.totals.map((r) => (
                  <tr key={`${r.lineType}-${r.itemCode}-${r.isByProduct}`} className="border-t border-border first:border-t-0">
                    <td className="px-2 py-1.5 text-xs">{label(r)}</td>
                    <td className="px-2 py-1.5">{r.itemName} <span className="text-xs text-muted-foreground">{r.itemCode}</span></td>
                    <td className={td}>{qty(r.quantity)} {r.unit}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </div>
  );
}
