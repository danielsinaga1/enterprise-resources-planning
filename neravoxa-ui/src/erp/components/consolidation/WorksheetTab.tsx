/**
 * Lembar kerja konsolidasi per periode: status (terbuka/final), masalah yang menghalangi final, laporan konsolidasi (laba rugi
 * dengan atribusi KNP, neraca), lembar kerja per entitas (kolom entitas + eliminasi + penyesuaian + konsolidasi), rincian eliminasi.
 */
import { Fragment, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, CircleAlert } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { exportToExcel } from '@/lib/exportExcel';
import { formatDate, formatDateTime, formatNumber } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { ConfirmDialog, LoadingState, StatusBadge } from '@/components/shared';
import { ScrollRegion } from '../sales/dialog-parts-b';
import PeriodField from './PeriodField';
import RatesDialog from './RatesDialog';
import {
  KON_BASE, SECTIONS, amt, errorMessage, num, rowLabel,
  type Elimination, type Issue, type Num, type StatementLine, type Worksheet, type WsLine,
} from './common';

type GoTab = 'balances' | 'adjustments' | 'entities';
const VIEWS = ['statements', 'worksheet', 'eliminations'] as const;
type View = (typeof VIEWS)[number];

export default function WorksheetTab({ period, onPeriod, canEdit, onGo }: {
  period: string; onPeriod: (p: string) => void; canEdit: boolean; onGo: (tab: GoTab) => void;
}) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const [view, setView] = useState<View>('statements');
  const [rates, setRates] = useState(false);
  const [finalizing, setFinalizing] = useState(false);
  const [reopening, setReopening] = useState(false);
  const key = ['consolidation', 'worksheet', period];
  const query = useQuery({
    queryKey: key,
    queryFn: async () => (await api.get<Worksheet>(`${KON_BASE}/worksheet`, { params: { period } })).data,
  });
  const done = (data: Worksheet, message: string) => {
    queryClient.setQueryData(key, data);
    queryClient.invalidateQueries({ queryKey: ['consolidation'], predicate: (q) => q.queryKey[1] !== 'worksheet' });
    toast.success(message);
  };
  const finalize = useMutation({
    mutationFn: async () => (await api.post<Worksheet>(`${KON_BASE}/periods/${period}/finalize`, {})).data,
    onSuccess: (data) => { setFinalizing(false); done(data, t('ws.finalized', { period })); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const reopen = useMutation({
    mutationFn: async (reason: string) => (await api.post<Worksheet>(`${KON_BASE}/periods/${period}/reopen`, { reason })).data,
    onSuccess: (data) => { setReopening(false); done(data, t('ws.reopenedDone', { period })); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const d = query.data;
  const special = (k: string) => t(`special.${k}`);

  const exportExcel = () => {
    if (!d) return;
    const cols = d.entities.filter((e) => e.included);
    const rows = d.rows.map((r) => {
      const o: Record<string, string | number> = {
        [t('ws.cols.section')]: t(`section.${r.section}`),
        [t('ws.cols.number')]: r.accountNumber ?? '',
        [t('ws.cols.account')]: r.key.startsWith('@') ? special(r.key.slice(1)) : r.name,
      };
      cols.forEach((e) => { o[e.code] = num(r.amounts[e.id]); });
      o[t('ws.cols.elimination')] = num(r.elimination);
      o[t('ws.cols.adjustment')] = num(r.adjustment);
      o[t('ws.cols.consolidated')] = num(r.consolidated);
      return o;
    });
    void exportToExcel(rows, `konsolidasi-${d.period}`);
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        <PeriodField period={period} onChange={onPeriod} />
        {d && <StatusBadge status={d.status} label={t(`status.${d.status}`)} tone={d.status === 'Final' ? 'success' : 'info'} />}
        <div className="flex flex-wrap gap-2 sm:ml-auto">
          <Button variant="outline" onClick={() => setRates(true)}>{t('ws.rates')}</Button>
          <Button variant="outline" onClick={exportExcel} disabled={!d}>{t('ws.export')}</Button>
          {canEdit && d?.status === 'Open' && (
            <Button onClick={() => setFinalizing(true)} disabled={!d.canFinalize || finalize.isPending}>{t('ws.finalize')}</Button>
          )}
          {canEdit && d?.status === 'Final' && <Button variant="outline" onClick={() => setReopening(true)}>{t('ws.reopen')}</Button>}
        </div>
      </div>
      {query.isLoading && <LoadingState size="sm" />}
      {query.error && <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-sm text-danger-text">{errorMessage(query.error, t('common.failed'))}</p>}
      {d && (
        <>
          <p className="text-sm text-muted-foreground">
            {t('ws.fyStart', { start: formatDate(d.fiscalYearStart), end: formatDate(d.periodEnd) })}{' '}
            {d.status === 'Open' && <span>{t('ws.computedAt', { date: formatDateTime(d.computedAt) })}</span>}
          </p>
          {d.status === 'Final' && (
            <p role="status" className="rounded-md bg-success-subtle px-3 py-2 text-sm text-success-text">
              {t('ws.statusFinal', { date: formatDateTime(d.finalizedAt), name: d.finalizedByName ?? '—' })}
            </p>
          )}
          {d.status === 'Open' && d.reopenReason && (
            <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">
              {t('ws.reopenedNote', { date: formatDateTime(d.reopenedAt), name: d.reopenedByName ?? '—', reason: d.reopenReason })}
            </p>
          )}
          {d.status === 'Open' && <IssuesPanel issues={d.issues} onGo={onGo} onRates={() => setRates(true)} />}
          <div className="flex flex-wrap gap-1 rounded-md border border-border p-0.5 sm:w-fit" role="group" aria-label={t('ws.viewsLabel')}>
            {VIEWS.map((v) => (
              <button key={v} type="button" aria-pressed={view === v} onClick={() => setView(v)}
                className={cn('flex-1 rounded-sm px-3 py-1.5 text-sm sm:flex-none', view === v ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
                {t(`ws.views.${v}`)}
              </button>
            ))}
          </div>
          {view === 'statements' && <Statements d={d} special={special} />}
          {view === 'worksheet' && <WorksheetTable d={d} special={special} />}
          {view === 'eliminations' && <Eliminations d={d} special={special} />}
        </>
      )}
      {rates && <RatesDialog period={period} canEdit={canEdit && d?.status !== 'Final'} onClose={() => setRates(false)} />}
      <ConfirmDialog open={finalizing} onOpenChange={setFinalizing} title={t('ws.finalizeTitle', { period })} description={t('ws.finalizeDescription')}
        confirmLabel={t('ws.finalize')} loading={finalize.isPending} onConfirm={() => finalize.mutate()} />
      <ConfirmDialog open={reopening} onOpenChange={setReopening} title={t('ws.reopenTitle', { period })} description={t('ws.reopenDescription')}
        confirmLabel={t('ws.reopen')} tone="danger" requireReason={{ label: t('ws.reopenReason') }} loading={reopen.isPending}
        onConfirm={(reason) => reopen.mutateAsync(reason ?? '')} />
    </div>
  );
}

function IssuesPanel({ issues, onGo, onRates }: { issues: Issue[]; onGo: (tab: GoTab) => void; onRates: () => void }) {
  const { t } = useTranslation('consolidation');
  const errors = issues.filter((i) => i.severity === 'error');
  const warnings = issues.filter((i) => i.severity === 'warning');
  if (issues.length === 0) {
    return <p role="status" className="rounded-md bg-success-subtle px-3 py-2 text-sm text-success-text">{t('ws.noIssues')}</p>;
  }
  const action = (i: Issue): { label: string; run: () => void } | null => {
    switch (i.code) {
      case 'IMPORT_MISSING':
      case 'UNMAPPED':
        return { label: t('ws.goBalances'), run: () => onGo('balances') };
      case 'RATE_MISSING':
        return { label: t('ws.goRates'), run: onRates };
      case 'ACQUISITION_MISSING':
      case 'INVESTMENT_MISMATCH':
      case 'NO_MEMBERS':
        return { label: t('ws.goEntities'), run: () => onGo('entities') };
      case 'IC_DIFFERENCE':
        return { label: t('ws.goAdjustments'), run: () => onGo('adjustments') };
      default:
        return null;
    }
  };
  return (
    <section aria-labelledby="kon-issues" className="rounded-md border border-border">
      <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1 border-b border-border px-3 py-2">
        <h2 id="kon-issues" className="text-sm font-semibold">{t('ws.issuesTitle')}</h2>
        {errors.length > 0 && <span className="text-sm font-medium text-danger-text">{t('ws.errors', { count: errors.length })}</span>}
        {warnings.length > 0 && <span className="text-sm text-warning-text">{t('ws.warnings', { count: warnings.length })}</span>}
      </div>
      <ul className="divide-y divide-border">
        {[...errors, ...warnings].map((i, idx) => {
          const a = action(i);
          return (
            <li key={`${i.code}-${idx}`} className="flex flex-col gap-1 px-3 py-2 text-sm sm:flex-row sm:items-start sm:justify-between sm:gap-3">
              <span className="flex min-w-0 gap-2">
                {i.severity === 'error'
                  ? <CircleAlert className="mt-0.5 size-4 shrink-0 text-danger-text" aria-hidden />
                  : <AlertTriangle className="mt-0.5 size-4 shrink-0 text-warning-text" aria-hidden />}
                <span className="min-w-0 break-words"><span className="sr-only">{t(`ws.severity.${i.severity}`)}: </span>{i.message}</span>
              </span>
              {a && <Button variant="link" size="sm" className="h-auto shrink-0 self-start p-0 pl-6 sm:pl-0" onClick={a.run}>{a.label}</Button>}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

function Statements({ d, special }: { d: Worksheet; special: (k: string) => string }) {
  const { t } = useTranslation('consolidation');
  const pl = d.statements.profitLoss;
  const bs = d.statements.balanceSheet;
  const line = (l: StatementLine) => (
    <tr key={l.key}>
      <td className="break-words py-1 pr-3">{rowLabel(l, special)}</td>
      <td className="num whitespace-nowrap py-1 text-right">{amt(l.amount)}</td>
    </tr>
  );
  const total = (label: string, v: Num, strong = false) => (
    <tr className={cn('border-t border-border', strong ? 'font-semibold' : 'font-medium')}>
      <td className="py-1.5 pr-3">{label}</td>
      <td className="num whitespace-nowrap py-1.5 text-right">{amt(v)}</td>
    </tr>
  );
  const head = (label: string) => (
    <tr><th colSpan={2} scope="colgroup" className="pb-1 pt-3 text-left text-xs font-semibold uppercase tracking-wide text-muted-foreground">{label}</th></tr>
  );
  const difference = num(bs.difference);
  return (
    <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
      <section aria-labelledby="kon-pl" className="min-w-0 rounded-md border border-border p-3">
        <h2 id="kon-pl" className="text-base font-semibold">{t('ws.pl.title')}</h2>
        <p className="text-xs text-muted-foreground">{formatDate(d.fiscalYearStart)} – {formatDate(d.periodEnd)}</p>
        <table className="mt-1 w-full table-fixed text-sm" aria-label={t('ws.pl.tableLabel', { period: d.period })}>
          <colgroup><col /><col className="w-36" /></colgroup>
          <tbody>
            {head(t('ws.pl.revenue'))}
            {pl.revenue.map(line)}
            {total(t('ws.pl.totalRevenue'), pl.totalRevenue)}
            {head(t('ws.pl.expense'))}
            {pl.expense.map(line)}
            {total(t('ws.pl.totalExpense'), pl.totalExpense)}
            {total(t('ws.pl.netProfit'), pl.netProfit, true)}
            <tr><td colSpan={2} className="pt-3 text-xs text-muted-foreground">{t('ws.pl.attribution')}</td></tr>
            <tr><td className="py-1 pl-3 pr-3">{t('ws.pl.owners')}</td><td className="num py-1 text-right">{amt(pl.ownersProfit)}</td></tr>
            <tr><td className="py-1 pl-3 pr-3">{t('ws.pl.nci')}</td><td className="num py-1 text-right">{amt(pl.nciProfit)}</td></tr>
          </tbody>
        </table>
      </section>
      <section aria-labelledby="kon-bs" className="min-w-0 rounded-md border border-border p-3">
        <h2 id="kon-bs" className="text-base font-semibold">{t('ws.bs.title')}</h2>
        <p className="text-xs text-muted-foreground">{formatDate(d.periodEnd)}</p>
        <table className="mt-1 w-full table-fixed text-sm" aria-label={t('ws.bs.tableLabel', { date: formatDate(d.periodEnd) })}>
          <colgroup><col /><col className="w-36" /></colgroup>
          <tbody>
            {head(t('ws.bs.assets'))}
            {bs.assets.map(line)}
            {total(t('ws.bs.totalAssets'), bs.totalAssets, true)}
            {head(t('ws.bs.liabilities'))}
            {bs.liabilities.map(line)}
            {total(t('ws.bs.totalLiabilities'), bs.totalLiabilities)}
            {head(t('ws.bs.equity'))}
            {bs.equity.map(line)}
            {total(t('ws.bs.totalEquity'), bs.totalEquity)}
            {total(t('ws.bs.totalLe'), num(bs.totalLiabilities) + num(bs.totalEquity), true)}
          </tbody>
        </table>
        <p className={cn('mt-2 text-sm', difference === 0 ? 'text-success-text' : 'font-medium text-danger-text')}>
          {difference === 0 ? t('ws.bs.balanced') : t('ws.bs.difference', { amount: amt(difference) })}
        </p>
      </section>
    </div>
  );
}

function WorksheetTable({ d, special }: { d: Worksheet; special: (k: string) => string }) {
  const { t } = useTranslation('consolidation');
  const cols = d.entities.filter((e) => e.included);
  const groups = useMemo(() => SECTIONS.map((s) => ({ s, rows: d.rows.filter((r) => r.section === s) })).filter((g) => g.rows.length > 0), [d]);
  const cell = (v: Num) => (num(v) === 0 ? <span className="text-muted-foreground">–</span> : amt(v));
  const th = 'px-2 py-2 text-right text-xs font-medium align-bottom';
  if (groups.length === 0) return <p className="text-sm text-muted-foreground">{t('ws.empty')}</p>;
  return (
    <ScrollRegion label={t('ws.tableLabel', { period: d.period })} className="relative rounded-md border border-border">
      <table className="w-full min-w-max text-sm">
        <thead className="bg-muted">
          <tr>
            <th scope="col" className="sticky left-0 z-10 min-w-[9rem] bg-muted px-2 py-2 text-left align-bottom text-xs font-medium text-muted-foreground sm:min-w-[14rem]">
              {t('ws.cols.account')}
            </th>
            {cols.map((e) => (
              <th key={e.id} scope="col" className={th}>
                <span className="block text-foreground">{e.code}</span>
                <span className="block font-normal text-muted-foreground">
                  {t('ws.entityMeta', { currency: e.currencyCode, pct: formatNumber(e.ownershipPct, { maxDecimals: 2 }), method: t(`method.${e.method}`) })}
                </span>
              </th>
            ))}
            <th scope="col" className={th}>{t('ws.cols.elimination')}</th>
            <th scope="col" className={th}>{t('ws.cols.adjustment')}</th>
            <th scope="col" className={cn(th, 'font-semibold text-foreground')}>{t('ws.cols.consolidated')}</th>
          </tr>
        </thead>
        <tbody>
          {groups.map(({ s, rows }) => (
            <Fragment key={s}>
              <tr className="border-t border-border bg-muted/40">
                <th scope="colgroup" colSpan={cols.length + 4} className="px-2 py-1.5 text-left text-xs font-semibold uppercase tracking-wide">
                  {t(`section.${s}`)}
                </th>
              </tr>
              {rows.map((r) => (
                <tr key={r.key} className="border-t border-border">
                  <th scope="row" className="sticky left-0 z-10 max-w-[10rem] bg-background px-2 py-1.5 text-left font-normal sm:max-w-[18rem]">
                    <span className={cn('block truncate', r.special && 'italic')} title={rowLabel(r, special)}>{rowLabel(r, special)}</span>
                  </th>
                  {cols.map((e) => <td key={e.id} className="num whitespace-nowrap px-2 py-1.5 text-right">{cell(r.amounts[e.id])}</td>)}
                  <td className="num whitespace-nowrap px-2 py-1.5 text-right">{cell(r.elimination)}</td>
                  <td className="num whitespace-nowrap px-2 py-1.5 text-right">{cell(r.adjustment)}</td>
                  <td className="num whitespace-nowrap px-2 py-1.5 text-right font-medium">{cell(r.consolidated)}</td>
                </tr>
              ))}
              <tr className="border-t border-border font-medium">
                <th scope="row" className="sticky left-0 z-10 bg-background px-2 py-1.5 text-left">{t('ws.total', { section: t(`section.${s}`) })}</th>
                {cols.map((e) => <td key={e.id} className="num whitespace-nowrap px-2 py-1.5 text-right">{amt(d.totals[s]?.[e.id] ?? 0)}</td>)}
                <td className="num whitespace-nowrap px-2 py-1.5 text-right">{amt(d.totals[s]?.elimination ?? 0)}</td>
                <td className="num whitespace-nowrap px-2 py-1.5 text-right">{amt(d.totals[s]?.adjustment ?? 0)}</td>
                <td className="num whitespace-nowrap px-2 py-1.5 text-right">{amt(d.totals[s]?.consolidated ?? 0)}</td>
              </tr>
            </Fragment>
          ))}
        </tbody>
      </table>
    </ScrollRegion>
  );
}

export function LinesTable({ lines, label, special }: { lines: WsLine[]; label: string; special: (k: string) => string }) {
  const { t } = useTranslation('consolidation');
  const debit = lines.reduce((s, l) => s + num(l.debit), 0);
  const credit = lines.reduce((s, l) => s + num(l.credit), 0);
  return (
    <ScrollRegion label={label} className="relative mt-2 rounded-md border border-border">
      <table className="w-full min-w-[30rem] text-sm">
        <thead className="bg-muted/50">
          <tr>
            <th scope="col" className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('ws.cols.account')}</th>
            <th scope="col" className="w-32 px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('ws.elim.debit')}</th>
            <th scope="col" className="w-32 px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('ws.elim.credit')}</th>
          </tr>
        </thead>
        <tbody>
          {lines.map((l, i) => (
            <tr key={`${l.key}-${i}`} className="border-t border-border">
              <td className="px-2 py-1.5">
                <span className={cn(l.key.startsWith('@') && 'italic')}>{rowLabel(l, special)}</span>
                {l.description && <span className="block text-xs text-muted-foreground">{l.description}</span>}
              </td>
              <td className="num px-2 py-1.5 text-right">{num(l.debit) ? amt(l.debit) : ''}</td>
              <td className="num px-2 py-1.5 text-right">{num(l.credit) ? amt(l.credit) : ''}</td>
            </tr>
          ))}
          <tr className="border-t border-border font-medium">
            <td className="px-2 py-1.5" />
            <td className="num px-2 py-1.5 text-right">{amt(debit)}</td>
            <td className="num px-2 py-1.5 text-right">{amt(credit)}</td>
          </tr>
        </tbody>
      </table>
    </ScrollRegion>
  );
}

function Fact({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex justify-between gap-3 sm:block">
      <dt className="text-xs text-muted-foreground">{label}</dt>
      <dd className="num text-sm">{value}</dd>
    </div>
  );
}

function ElimFacts({ e }: { e: Elimination }) {
  const { t } = useTranslation('consolidation');
  if (e.kind === 'Intercompany') {
    const diff = (v: Num) => (num(v) === 0 ? `0 (${t('ws.elim.matched')})` : amt(v));
    return (
      <div className="mt-2 space-y-1">
        <dl className="grid grid-cols-1 gap-2 sm:grid-cols-2">
          <Fact label={t('ws.elim.balanceDiff')} value={diff(e.balanceDifference)} />
          <Fact label={t('ws.elim.transactionDiff')} value={diff(e.transactionDifference)} />
        </dl>
        <ul className="text-xs text-muted-foreground">
          {(e.sides ?? []).map((s) => (
            <li key={s.entityId}>{t('ws.elim.side', { code: s.code, balance: amt(s.balance), transaction: amt(s.transaction) })}</li>
          ))}
        </ul>
      </div>
    );
  }
  if (e.kind === 'Investment') {
    return (
      <dl className="mt-2 grid grid-cols-1 gap-2 sm:grid-cols-3">
        <Fact label={t('ws.elim.cost')} value={amt(e.investmentCost)} />
        <Fact label={t('ws.elim.acquisition')} value={amt(e.acquisitionEquity)} />
        <Fact label={t('ws.elim.equityEnd')} value={amt(e.equityAtPeriodEnd)} />
        <Fact label={t('ws.elim.goodwill')} value={amt(e.goodwill)} />
        <Fact label={t('ws.elim.postAcquisition')} value={amt(e.postAcquisitionShare)} />
        <Fact label={t('ws.elim.nciEquity')} value={amt(e.nciEquity)} />
      </dl>
    );
  }
  if (e.kind === 'NciProfit') {
    return (
      <dl className="mt-2 grid grid-cols-1 gap-2 sm:grid-cols-3">
        <Fact label={t('ws.elim.profit')} value={amt(e.profit)} />
        <Fact label={t('ws.elim.nciPct')} value={`${formatNumber(e.nciPct, { maxDecimals: 2 })}%`} />
      </dl>
    );
  }
  return null;
}

function Eliminations({ d, special }: { d: Worksheet; special: (k: string) => string }) {
  const { t } = useTranslation('consolidation');
  return (
    <div className="space-y-3">
      {d.eliminations.length === 0 && <p className="text-sm text-muted-foreground">{t('ws.elim.empty')}</p>}
      {d.eliminations.map((e) => (
        <section key={e.id} aria-labelledby={`kon-elim-${e.id}`} className="rounded-md border border-border p-3">
          <div className="flex flex-wrap items-center gap-2">
            <h3 id={`kon-elim-${e.id}`} className="text-sm font-semibold">{e.title}</h3>
            <StatusBadge status={e.kind} label={t(`elimKind.${e.kind}`)} tone="neutral" />
          </div>
          <ElimFacts e={e} />
          <LinesTable lines={e.lines} label={t('ws.elim.linesLabel', { title: e.title })} special={special} />
        </section>
      ))}
      <section aria-labelledby="kon-manual" className="space-y-2">
        <h3 id="kon-manual" className="text-sm font-semibold">{t('ws.elim.manualTitle')}</h3>
        {d.adjustments.length === 0 && <p className="text-sm text-muted-foreground">{t('ws.elim.manualEmpty')}</p>}
        {d.adjustments.map((a) => (
          <div key={a.id} className="rounded-md border border-border p-3">
            <p className="text-sm"><span className="font-medium">{a.number}</span> · {t(`kind.${a.kind}`)} · {a.description}</p>
            <LinesTable lines={a.lines} label={t('ws.elim.linesLabel', { title: a.number })} special={special} />
          </div>
        ))}
      </section>
    </div>
  );
}
