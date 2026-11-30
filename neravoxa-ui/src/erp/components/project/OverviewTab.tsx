/**
 * Ringkasan proyek: angka utama (nilai kontrak, anggaran, biaya, terikat, perkiraan akhir, margin, progres, penagihan),
 * anggaran vs realisasi per aktivitas, per kategori biaya, subkontrak tertaut, dan info proyek.
 */
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime, formatNumber, formatRupiah } from '@/lib/format';
import { Link } from '@/lib/router';
import { StatusBadge } from '@/components/shared';
import { ScrollRegion } from '@/components/sales/dialog-parts-b';
import BudgetBars, { type BudgetBarRow } from './BudgetBars';
import { n, type ProjectDetail } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

function Tile({ label, value, sub, tone }: { label: string; value: ReactNode; sub?: ReactNode; tone?: 'danger' | 'warning' | 'success' }) {
  return (
    <div className="min-w-0 rounded-md border border-border p-3">
      <span className="block text-xs text-muted-foreground">{label}</span>
      <span className={cn('num block truncate text-lg font-semibold', tone === 'danger' && 'text-danger-text', tone === 'warning' && 'text-warning-text',
        tone === 'success' && 'text-success-text')}>{value}</span>
      {sub && <span className="block text-xs text-muted-foreground">{sub}</span>}
    </div>
  );
}

export default function OverviewTab({ project: p }: { project: ProjectDetail }) {
  const { t } = useTranslation('project');
  const oub = n(p.overUnderBilling);
  const rows: BudgetBarRow[] = p.activities.map((a) => ({
    key: a.id, label: `${a.code}. ${a.name}`, sublabel: t('overview.progressShort', { pct: formatNumber(a.progressPct ?? 0, { maxDecimals: 1 }) }),
    budget: n(a.budgetTotal), actual: n(a.actualTotal), committed: n(a.committed),
  }));
  if (n(p.unassignedActualTotal) !== 0 || n(p.unassignedCommitted) > 0) {
    rows.push({ key: 'none', label: t('overview.unassigned'), sublabel: t('overview.unassignedHint'), budget: 0,
      actual: n(p.unassignedActualTotal), committed: n(p.unassignedCommitted) });
  }
  return (
    <div className="space-y-6">
      <section aria-label={t('overview.kpiLabel')} className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-4">
        <Tile label={t('overview.contractValue')} value={formatRupiah(p.contractValue, { compact: true })} sub={formatRupiah(p.contractValue)} />
        <Tile label={t('overview.budget')} value={formatRupiah(p.budgetCost, { compact: true })} sub={formatRupiah(p.budgetCost)} />
        <Tile label={t('overview.actual')} value={formatRupiah(p.actualCost, { compact: true })} tone={p.overBudget ? 'danger' : undefined}
          sub={p.costPct != null ? t('overview.ofBudget', { pct: formatNumber(p.costPct, { maxDecimals: 1 }) }) : t('overview.noBudget')} />
        <Tile label={t('overview.committed')} value={formatRupiah(p.committedCost, { compact: true })} sub={t('overview.committedHint')} />
        <Tile label={t('overview.eac')} value={formatRupiah(p.eac, { compact: true })} tone={p.forecastOverrun ? 'danger' : undefined}
          sub={p.forecastOverrun ? t('overview.forecastOverrun', { amount: formatRupiah(n(p.eac) - n(p.budgetCost)) }) : t('overview.eacHint')} />
        <Tile label={t('overview.forecastMargin')} value={formatRupiah(p.forecastMargin, { compact: true })} tone={n(p.forecastMargin) < 0 ? 'danger' : undefined}
          sub={p.forecastMarginPct != null ? t('overview.marginPct', { pct: formatNumber(p.forecastMarginPct, { maxDecimals: 1 }) }) : undefined} />
        <Tile label={t('overview.progress')} value={`${formatNumber(p.progressPct ?? 0, { maxDecimals: 1 })}%`}
          sub={t('overview.progressVsCost', { cost: p.costPct != null ? `${formatNumber(p.costPct, { maxDecimals: 1 })}%` : '—', cpi: p.cpi != null ? formatNumber(p.cpi, { maxDecimals: 2 }) : '—' })} />
        <Tile label={t('overview.billed')} value={formatRupiah(p.billed, { compact: true })} tone={oub < 0 ? 'warning' : undefined}
          sub={oub < 0 ? t('overview.underBilled', { amount: formatRupiah(-oub) }) : oub > 0 ? t('overview.overBilled', { amount: formatRupiah(oub) })
            : t('overview.billedEven')} />
      </section>
      <p className="-mt-3 text-xs text-muted-foreground">{t('overview.metricsNote', { poc: formatNumber(p.pocPct ?? 0, { maxDecimals: 1 }), earned: formatRupiah(p.earnedRevenue) })}</p>

      <section aria-labelledby="prj-bars" className="space-y-3">
        <div>
          <h2 id="prj-bars" className="text-base font-semibold">{t('overview.byActivity')}</h2>
          <p className="text-sm text-muted-foreground">{t('overview.byActivityHint')}</p>
        </div>
        {rows.length === 0 ? <p className="text-sm text-muted-foreground">{t('overview.noActivities')}</p> : <BudgetBars rows={rows} label={t('overview.byActivity')} />}
      </section>

      <div className="grid min-w-0 gap-6 lg:grid-cols-2">
        <section aria-labelledby="prj-cat" className="min-w-0 space-y-2">
          <h2 id="prj-cat" className="text-base font-semibold">{t('overview.byCategory')}</h2>
          <ScrollRegion label={t('overview.byCategory')} className="relative border border-border">
            <table className="w-full min-w-[26rem] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th scope="col" className={`${th} text-left`}>{t('overview.category')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('overview.budget')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('overview.actual')}</th>
                  <th scope="col" className={`${th} text-right`}>%</th>
                </tr>
              </thead>
              <tbody>
                {p.categories.map((c) => {
                  const over = n(c.budget) > 0 && n(c.actual) > n(c.budget);
                  return (
                    <tr key={c.category} className="border-t border-border">
                      <th scope="row" className="px-2 py-1.5 text-left font-normal">{t(`category.${c.category}`)}</th>
                      <td className="num px-2 py-1.5 text-right">{formatRupiah(c.budget)}</td>
                      <td className={cn('num px-2 py-1.5 text-right', over && 'font-medium text-danger-text')}>{formatRupiah(c.actual)}</td>
                      <td className="num px-2 py-1.5 text-right text-muted-foreground">
                        {n(c.budget) > 0 ? `${formatNumber((n(c.actual) / n(c.budget)) * 100, { maxDecimals: 0 })}%` : '—'}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </ScrollRegion>
        </section>

        <section aria-labelledby="prj-info" className="min-w-0 space-y-2">
          <h2 id="prj-info" className="text-base font-semibold">{t('overview.info')}</h2>
          <dl className="grid grid-cols-1 gap-x-4 gap-y-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-2">
            <div><dt className="text-xs text-muted-foreground">{t('overview.period')}</dt>
              <dd className={cn(p.late && 'font-medium text-danger-text')}>{formatDate(p.startDate)} – {formatDate(p.endDate)}{p.late ? ` · ${t('list.late')}` : ''}</dd></div>
            <div><dt className="text-xs text-muted-foreground">{t('form.customer')}</dt><dd>{p.customerName ?? '—'}</dd></div>
            <div><dt className="text-xs text-muted-foreground">{t('form.manager')}</dt><dd>{p.managerName ?? '—'}</dd></div>
            <div><dt className="text-xs text-muted-foreground">{t('overview.billingSettings')}</dt>
              <dd>{[p.revenueAccountNumber ? `${p.revenueAccountNumber} · ${p.revenueAccountName}` : t('form.defaultRevenueAccount'),
                t('overview.tax', { ppn: formatNumber(p.taxPct ?? 0, { maxDecimals: 2 }), pph: formatNumber(p.pphPct ?? 0, { maxDecimals: 2 }) }),
                p.paymentTermDays != null ? t('overview.term', { count: p.paymentTermDays }) : null].filter(Boolean).join(' · ')}</dd></div>
            <div className="sm:col-span-2"><dt className="text-xs text-muted-foreground">{t('overview.history')}</dt>
              <dd className="text-xs">
                <span className="block">{t('overview.createdBy', { name: p.createdByName ?? '—', at: formatDateTime(p.createdAt) })}</span>
                {p.activatedAt && <span className="block">{t('overview.activatedBy', { name: p.activatedByName ?? '—', at: formatDateTime(p.activatedAt) })}</span>}
                {p.completedAt && <span className="block">{t('overview.completedBy', { name: p.completedByName ?? '—', at: formatDateTime(p.completedAt) })}</span>}
                {p.closedAt && <span className="block">{t('overview.closedBy', { name: p.closedByName ?? '—', at: formatDateTime(p.closedAt) })}</span>}
                {p.cancelledAt && <span className="block">{t('overview.cancelledBy', { name: p.cancelledByName ?? '—', at: formatDateTime(p.cancelledAt), reason: p.cancelReason ?? '—' })}</span>}
              </dd></div>
            {p.description && <div className="sm:col-span-2"><dt className="text-xs text-muted-foreground">{t('form.notes')}</dt><dd className="whitespace-pre-wrap">{p.description}</dd></div>}
          </dl>
        </section>
      </div>

      <section aria-labelledby="prj-contracts" className="space-y-2">
        <div>
          <h2 id="prj-contracts" className="text-base font-semibold">{t('overview.contracts', { count: p.contracts.length })}</h2>
          <p className="text-sm text-muted-foreground">{t('overview.contractsHint')}</p>
        </div>
        {p.contracts.length === 0 ? <p className="text-sm text-muted-foreground">{t('overview.noContracts')}</p> : (
          <ScrollRegion label={t('overview.contracts', { count: p.contracts.length })} className="relative border border-border">
            <table className="w-full min-w-[40rem] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th scope="col" className={`${th} text-left`}>{t('overview.contract')}</th>
                  <th scope="col" className={`${th} text-left`}>{t('overview.activity')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('overview.contractValue')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('overview.certified')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('overview.committed')}</th>
                </tr>
              </thead>
              <tbody>
                {p.contracts.map((k) => (
                  <tr key={k.id} className="border-t border-border align-top">
                    <th scope="row" className="px-2 py-1.5 text-left font-normal">
                      <Link to={`/purchase-contracts?contract=${k.id}`} className="font-mono text-primary underline-offset-2 hover:underline">{k.contractNumber}</Link>
                      <span className="block text-xs text-muted-foreground">{k.title} · {k.partyName}</span>
                      <StatusBadge status={k.status} label={t(`contractStatus.${k.status}`, { defaultValue: k.status })} tone={k.status === 'Active' ? 'success' : 'neutral'} />
                    </th>
                    <td className="px-2 py-1.5">{k.activityCode ?? '—'}</td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(k.contractValue)}</td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(k.certifiedGross)}</td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(k.committed)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </ScrollRegion>
        )}
      </section>
    </div>
  );
}
