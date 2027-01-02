/**
 * Masa PPN: ringkasan PPN Keluaran vs PPN Masukan yang dikreditkan, peringatan sebelum tutup masa, posting /
 * pembatalan jurnal penyelesaian PPN, rekap dokumen untuk SPT Masa (unduh CSV), dan riwayat penyelesaian.
 */
import { useState, type ReactNode } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, ArrowDownCircle, ArrowUpCircle, CheckCircle2, Download, Landmark, Scale, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { ConfirmDialog, DateInput, Field, StatCard, StatusBadge } from '@/components/shared';
import {
  STATUS_TONE,
  TAX_BASE,
  currentPeriod,
  downloadText,
  errorMessage,
  money,
  num,
  previousPeriod,
  toCsv,
  type Num,
} from './common';

interface Settlement {
  id: string;
  period: string;
  outputVat: Num;
  inputVat: Num;
  net: Num;
  carriedOverpayment: Num;
  payable: Num;
  journalNumber: string;
  journalDate: string;
  status: string;
  notes: string | null;
}

interface Preview {
  period: string;
  periodLabel: string;
  outputVat: Num;
  outputCount: number;
  outputDpp: Num;
  inputVat: Num;
  inputCount: number;
  inputDpp: Num;
  net: Num;
  carriedOverpayment: Num;
  payable: Num;
  missingFakturCount: number;
  missingFakturVat: Num;
  unapprovedCount: number;
  pendingInputCount: number;
  pendingInputVat: Num;
  glOutput: Num;
  glInput: Num;
  glSettlement: Num;
  settlement: Settlement | null;
  warnings: string[];
}

interface Recap {
  period: string;
  periodLabel: string;
  outputs: Array<{ fakturNumber: string | null; fakturDate: string; trxCode: string; partyName: string; partyTaxId: string | null; documentNumber: string; dpp: Num; otherTaxBase: Num; vat: Num; status: string }>;
  inputs: Array<{ fakturNumber: string; fakturDate: string; partyName: string; partyTaxId: string | null; documentNumber: string | null; dpp: Num; vat: Num }>;
  withholdings: Array<{ direction: string; article: string; taxObjectCode: string | null; partyName: string; partyTaxId: string | null; documentNumber: string | null; withholdingDate: string; slipNumber: string | null; taxBase: Num; rate: Num; amount: Num; status: string }>;
  withholdingByArticle: Array<{ direction: string; article: string; count: number; taxBase: Num; amount: Num }>;
}

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const td = 'num px-2 py-1.5 text-right';

export default function PeriodTab({ canSettle }: { canSettle: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const [period, setPeriod] = useState(previousPeriod(currentPeriod()));
  const [journalDate, setJournalDate] = useState('');
  const [confirm, setConfirm] = useState<'post' | 'cancel' | null>(null);

  const preview = useQuery({
    queryKey: ['tax', 'period', 'preview', period],
    queryFn: async () => (await api.get<Preview>(`${TAX_BASE}/vat-settlements/preview`, { params: { period } })).data,
    enabled: /^\d{4}-\d{2}$/.test(period),
  });
  const recap = useQuery({
    queryKey: ['tax', 'period', 'recap', period],
    queryFn: async () => (await api.get<Recap>(`${TAX_BASE}/recap`, { params: { period } })).data,
    enabled: /^\d{4}-\d{2}$/.test(period),
  });
  const history = useQuery({
    queryKey: ['tax', 'period', 'history'],
    queryFn: async () => (await api.get<Settlement[]>(`${TAX_BASE}/vat-settlements`)).data,
  });

  const post = useMutation({
    mutationFn: () => api.post(`${TAX_BASE}/vat-settlements`, { period, journalDate: journalDate || undefined }),
    onSuccess: () => {
      toast.success(t('period.posted'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const cancel = useMutation({
    mutationFn: (id: string) => api.post(`${TAX_BASE}/vat-settlements/${id}/cancel`),
    onSuccess: () => {
      toast.success(t('period.cancelled'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });

  const p = preview.data;
  const settled = p?.settlement ?? null;
  const net = num(p?.net);
  const r = recap.data;

  const exportCsv = () => {
    if (!r) return;
    const rows: Array<Array<string | number | null | undefined>> = [];
    rows.push([t('period.recap.outputs')]);
    rows.push([t('period.csv.fakturNumber'), t('common.date'), t('period.csv.trx'), t('period.csv.party'), t('period.csv.taxId'),
      t('period.csv.document'), t('common.dpp'), t('period.csv.otherTaxBase'), t('common.vat'), t('common.status')]);
    r.outputs.forEach((o) => rows.push([o.fakturNumber, o.fakturDate, o.trxCode, o.partyName, o.partyTaxId, o.documentNumber,
      num(o.dpp), num(o.otherTaxBase), num(o.vat), t(`status.${o.status}`)]));
    rows.push([]);
    rows.push([t('period.recap.inputs')]);
    rows.push([t('period.csv.fakturNumber'), t('common.date'), t('period.csv.party'), t('period.csv.taxId'), t('period.csv.document'),
      t('common.dpp'), t('common.vat')]);
    r.inputs.forEach((i) => rows.push([i.fakturNumber, i.fakturDate, i.partyName, i.partyTaxId, i.documentNumber, num(i.dpp), num(i.vat)]));
    rows.push([]);
    rows.push([t('period.recap.withholdings')]);
    rows.push([t('period.csv.direction'), t('withholding.form.article'), t('withholding.columns.code'), t('period.csv.party'),
      t('period.csv.taxId'), t('period.csv.document'), t('withholding.columns.date'), t('period.csv.slip'), t('common.dpp'),
      t('withholding.columns.rate'), t('withholding.columns.amount'), t('common.status')]);
    r.withholdings.forEach((w) => rows.push([t(`withholding.direction.${w.direction}`), w.article, w.taxObjectCode, w.partyName,
      w.partyTaxId, w.documentNumber, w.withholdingDate, w.slipNumber, num(w.taxBase), num(w.rate), num(w.amount), t(`status.${w.status}`)]));
    downloadText(`RekapPajak_${period}.csv`, toCsv(rows), 'text/csv');
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('common.period')} className="w-44">
          <Input type="month" value={period} onChange={(e) => setPeriod(e.target.value)} />
        </Field>
        <Button variant="outline" onClick={exportCsv} disabled={!r}><Download aria-hidden />{t('period.downloadCsv')}</Button>
      </div>

      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <StatCard label={t('period.cards.output')} icon={ArrowUpCircle} loading={!p} value={p ? money(p.outputVat) : '—'}
          hint={p ? t('period.cards.outputHint', { count: p.outputCount, dpp: money(p.outputDpp) }) : undefined} />
        <StatCard label={t('period.cards.input')} icon={ArrowDownCircle} loading={!p} value={p ? money(p.inputVat) : '—'}
          hint={p ? t('period.cards.inputHint', { count: p.inputCount, dpp: money(p.inputDpp) }) : undefined} />
        <StatCard label={t(net >= 0 ? 'period.cards.netPayable' : 'period.cards.netOver')} icon={Scale} loading={!p} value={p ? money(Math.abs(net)) : '—'}
          hint={p && num(p.carriedOverpayment) > 0 ? t('period.cards.carried', { amount: money(p.carriedOverpayment) }) : undefined} />
        <StatCard label={t('period.cards.payable')} icon={Landmark} loading={!p} value={p ? money(p.payable) : '—'} hint={t('period.cards.payableHint')} />
      </section>

      {p && p.warnings.length > 0 && !settled && (
        <div className="rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <p className="mb-1 flex items-center gap-1.5 font-medium"><AlertTriangle className="size-4" aria-hidden />{t('period.warningsTitle')}</p>
          <ul className="list-disc space-y-0.5 pl-5">{p.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
        </div>
      )}

      <Card>
        <CardHeader><CardTitle className="text-base">{t('period.settlementTitle', { period: p?.periodLabel ?? period })}</CardTitle></CardHeader>
        <CardContent className="space-y-3 text-sm">
          {settled ? (
            <>
              <p className="flex flex-wrap items-center gap-2">
                <CheckCircle2 className="size-4 text-success-text" aria-hidden />
                {t('period.settledInfo', { journal: settled.journalNumber, date: formatDate(settled.journalDate) })}
                <StatusBadge status={settled.status} label={t(`status.${settled.status}`)} tone={STATUS_TONE[settled.status]} />
              </p>
              {canSettle && (
                <Button variant="outline" onClick={() => setConfirm('cancel')} disabled={cancel.isPending}>
                  <XCircle aria-hidden />{t('period.cancel')}
                </Button>
              )}
            </>
          ) : (
            <>
              <p className="text-muted-foreground">{t('period.settlementHint')}</p>
              <div className="overflow-x-auto rounded-md border border-border">
                <table className="w-full text-sm">
                  <thead className="bg-muted/50"><tr><th className={`${th} text-left`}>{t('period.journal.account')}</th><th className={`${th} text-right`}>{t('period.journal.debit')}</th><th className={`${th} text-right`}>{t('period.journal.credit')}</th></tr></thead>
                  <tbody>
                    <tr className="border-t border-border"><td className="px-2 py-1.5">{t('period.journal.output')}</td><td className={td}>{money(p?.outputVat)}</td><td className={td} /></tr>
                    <tr className="border-t border-border"><td className="px-2 py-1.5">{t('period.journal.input')}</td><td className={td} /><td className={td}>{money(p?.inputVat)}</td></tr>
                    <tr className="border-t border-border"><td className="px-2 py-1.5">{t('period.journal.settlement')}</td>
                      <td className={td}>{net < 0 ? money(-net) : ''}</td><td className={td}>{net > 0 ? money(net) : ''}</td></tr>
                  </tbody>
                </table>
              </div>
              {canSettle && (
                <div className="flex flex-wrap items-end gap-3">
                  <Field label={t('period.journalDate')} hint={t('period.journalDateHint')} className="w-52">
                    <DateInput value={journalDate} onChange={setJournalDate} />
                  </Field>
                  <Button onClick={() => setConfirm('post')} disabled={!p || post.isPending || (num(p.outputVat) === 0 && num(p.inputVat) === 0)}>
                    <CheckCircle2 aria-hidden />{t('period.post')}
                  </Button>
                </div>
              )}
            </>
          )}
          {p && (
            <p className="text-xs text-muted-foreground">
              {t('period.glBalances', { output: money(p.glOutput), input: money(p.glInput), settlement: money(p.glSettlement) })}
            </p>
          )}
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle className="text-base">{t('period.recap.title', { period: r?.periodLabel ?? period })}</CardTitle></CardHeader>
        <CardContent className="space-y-4">
          <RecapTable
            title={t('period.recap.outputs')}
            head={[t('period.csv.fakturNumber'), t('period.csv.party'), t('common.dpp'), t('common.vat')]}
            rows={(r?.outputs ?? []).map((o, i) => ({
              key: `${o.documentNumber}-${i}`,
              cells: [
                <span key="n"><span className="num">{o.fakturNumber ?? '—'}</span><span className="block text-xs text-muted-foreground">{o.documentNumber} · {formatDate(o.fakturDate)} · {o.trxCode}</span></span>,
                o.partyName,
                money(o.dpp),
                money(o.vat),
              ],
            }))}
            total={[money((r?.outputs ?? []).reduce((s, o) => s + num(o.dpp), 0)), money((r?.outputs ?? []).reduce((s, o) => s + num(o.vat), 0))]}
            empty={t('period.recap.empty')}
          />
          <RecapTable
            title={t('period.recap.inputs')}
            head={[t('period.csv.fakturNumber'), t('period.csv.party'), t('common.dpp'), t('common.vat')]}
            rows={(r?.inputs ?? []).map((i, idx) => ({
              key: `${i.fakturNumber}-${idx}`,
              cells: [
                <span key="n"><span className="num">{i.fakturNumber}</span><span className="block text-xs text-muted-foreground">{i.documentNumber ?? '—'} · {formatDate(i.fakturDate)}</span></span>,
                i.partyName,
                money(i.dpp),
                money(i.vat),
              ],
            }))}
            total={[money((r?.inputs ?? []).reduce((s, o) => s + num(o.dpp), 0)), money((r?.inputs ?? []).reduce((s, o) => s + num(o.vat), 0))]}
            empty={t('period.recap.empty')}
          />
          <RecapTable
            title={t('period.recap.withholdings')}
            head={[t('withholding.form.article'), t('period.csv.direction'), t('common.dpp'), t('withholding.columns.amount')]}
            rows={(r?.withholdingByArticle ?? []).map((a) => ({
              key: `${a.direction}-${a.article}`,
              cells: [
                <span key="a">{a.article} <span className="text-xs text-muted-foreground">({formatNumber(a.count)})</span></span>,
                t(`withholding.direction.${a.direction}`),
                money(a.taxBase),
                money(a.amount),
              ],
            }))}
            empty={t('period.recap.empty')}
          />
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle className="text-base">{t('period.history')}</CardTitle></CardHeader>
        <CardContent>
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} text-left`}>{t('common.period')}</th>
                  <th className={`${th} text-left`}>{t('period.journal.number')}</th>
                  <th className={`${th} text-right`}>{t('period.cards.output')}</th>
                  <th className={`${th} text-right`}>{t('period.cards.input')}</th>
                  <th className={`${th} text-right`}>{t('period.cards.payable')}</th>
                  <th className={`${th} text-left`}>{t('common.status')}</th>
                </tr>
              </thead>
              <tbody>
                {(history.data ?? []).map((h) => (
                  <tr key={h.id} className="cursor-pointer border-t border-border hover:bg-muted/30" onClick={() => setPeriod(h.period)}>
                    <td className="num px-2 py-1.5">{h.period}</td>
                    <td className="num px-2 py-1.5">{h.journalNumber}</td>
                    <td className={td}>{money(h.outputVat)}</td>
                    <td className={td}>{money(h.inputVat)}</td>
                    <td className={td}>{money(h.payable)}</td>
                    <td className="px-2 py-1.5"><StatusBadge status={h.status} label={t(`status.${h.status}`)} tone={STATUS_TONE[h.status]} /></td>
                  </tr>
                ))}
                {!history.isLoading && (history.data ?? []).length === 0 && (
                  <tr><td colSpan={6} className="px-2 py-6 text-center text-muted-foreground">{t('period.noHistory')}</td></tr>
                )}
              </tbody>
            </table>
          </div>
        </CardContent>
      </Card>

      <ConfirmDialog
        open={confirm !== null}
        onOpenChange={(o) => !o && setConfirm(null)}
        title={confirm === 'cancel' ? t('period.cancelDialog.title') : t('period.postDialog.title')}
        description={confirm === 'cancel'
          ? t('period.cancelDialog.description', { period: p?.periodLabel ?? period, journal: settled?.journalNumber ?? '' })
          : t('period.postDialog.description', { period: p?.periodLabel ?? period, output: money(p?.outputVat), input: money(p?.inputVat),
            net: money(Math.abs(net)), kind: t(net >= 0 ? 'period.cards.netPayable' : 'period.cards.netOver') })}
        confirmLabel={confirm === 'cancel' ? t('period.cancel') : t('period.post')}
        tone={confirm === 'cancel' ? 'danger' : undefined}
        loading={post.isPending || cancel.isPending}
        onConfirm={async () => {
          if (confirm === 'post') await post.mutateAsync();
          else if (confirm === 'cancel' && settled) await cancel.mutateAsync(settled.id);
          setConfirm(null);
        }}
      />
    </div>
  );
}

function RecapTable({ title, head, rows, total, empty }: {
  title: string;
  head: string[];
  rows: Array<{ key: string; cells: ReactNode[] }>;
  total?: ReactNode[];
  empty: string;
}) {
  const { t } = useTranslation('tax');
  return (
    <div>
      <p className="mb-1.5 text-sm font-medium">{title}</p>
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full text-sm">
          <thead className="bg-muted/50">
            <tr>{head.map((h, i) => <th key={h} className={`${th} ${i >= 2 ? 'text-right' : 'text-left'}`}>{h}</th>)}</tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.key} className="border-t border-border">
                {r.cells.map((c, i) => <td key={i} className={i >= 2 ? td : 'px-2 py-1.5'}>{c}</td>)}
              </tr>
            ))}
            {rows.length === 0 && <tr><td colSpan={head.length} className="px-2 py-4 text-center text-muted-foreground">{empty}</td></tr>}
            {total && rows.length > 0 && (
              <tr className="border-t border-border bg-muted/40 font-semibold">
                <td className="px-2 py-1.5" colSpan={head.length - total.length}>{t('common.total')}</td>
                {total.map((c, i) => <td key={i} className={td}>{c}</td>)}
              </tr>
            )}
          </tbody>
        </table>
      </div>
    </div>
  );
}
