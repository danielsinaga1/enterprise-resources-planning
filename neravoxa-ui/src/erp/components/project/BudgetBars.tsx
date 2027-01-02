/**
 * Bullet bar anggaran vs realisasi per baris (aktivitas): lintasan = anggaran, isi = biaya aktual, arsiran = biaya terikat,
 * bagian merah = biaya aktual di atas anggaran (selalu disertai teks "Lewat anggaran"). Angka ditampilkan sebagai teks,
 * batang hanya penegas visual (aria-hidden).
 */
import { useTranslation } from 'react-i18next';
import { AlertTriangle } from 'lucide-react';
import { cn } from '@/lib/utils';
import { formatNumber, formatRupiah } from '@/lib/format';

export interface BudgetBarRow {
  key: string;
  label: string;
  sublabel?: string | null;
  budget: number;
  actual: number;
  committed: number;
}

const HATCH = 'repeating-linear-gradient(45deg, var(--chart-series) 0 2px, transparent 2px 6px)';

export default function BudgetBars({ rows, label }: { rows: BudgetBarRow[]; label: string }) {
  const { t } = useTranslation('project');
  const max = Math.max(1, ...rows.map((r) => Math.max(r.budget, r.actual + r.committed)));
  const pct = (v: number) => `${Math.max(0, (v / max) * 100)}%`;
  return (
    <figure className="space-y-3" aria-label={label}>
      <figcaption className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-muted-foreground">
        <span className="inline-flex items-center gap-1.5"><span className="h-2.5 w-4 rounded-sm bg-[var(--chart-series)]" aria-hidden />{t('bars.actual')}</span>
        <span className="inline-flex items-center gap-1.5">
          <span className="h-2.5 w-4 rounded-sm ring-1 ring-inset ring-[var(--chart-series)]" style={{ backgroundImage: HATCH }} aria-hidden />{t('bars.committed')}
        </span>
        <span className="inline-flex items-center gap-1.5"><span className="h-2.5 w-4 rounded-sm bg-muted ring-1 ring-inset ring-border" aria-hidden />{t('bars.budget')}</span>
        <span className="inline-flex items-center gap-1.5"><span className="h-2.5 w-4 rounded-sm bg-[var(--chart-alarm)]" aria-hidden />{t('bars.over')}</span>
      </figcaption>
      <ul className="space-y-3">
        {rows.map((r) => {
          const within = Math.min(r.actual, r.budget > 0 ? r.budget : r.actual);
          const over = r.budget > 0 ? Math.max(0, r.actual - r.budget) : 0;
          const usedPct = r.budget > 0 ? (r.actual / r.budget) * 100 : null;
          return (
            <li key={r.key} className="grid min-w-0 grid-cols-1 gap-1 sm:grid-cols-[minmax(0,14rem)_minmax(0,1fr)_minmax(0,13rem)] sm:items-center sm:gap-3">
              <div className="min-w-0 text-sm">
                <span className="block truncate font-medium" title={r.label}>{r.label}</span>
                {r.sublabel && <span className="block truncate text-xs text-muted-foreground">{r.sublabel}</span>}
              </div>
              <div className="relative h-3" aria-hidden>
                <div className="absolute inset-y-0 left-0 rounded-sm bg-muted ring-1 ring-inset ring-border" style={{ width: pct(r.budget) }} />
                {within > 0 && (
                  <div className={cn('absolute inset-y-0 left-0 bg-[var(--chart-series)]', over > 0 || r.committed > 0 ? 'rounded-l-sm' : 'rounded-sm')}
                    style={{ width: pct(within), minWidth: 2 }} />
                )}
                {over > 0 && (
                  <div className="absolute inset-y-0 rounded-r-sm bg-[var(--chart-alarm)]" style={{ left: pct(r.budget), width: pct(over) }} />
                )}
                {r.committed > 0 && (
                  <div className="absolute inset-y-0 rounded-r-sm ring-1 ring-inset ring-[var(--chart-series)]"
                    style={{ left: pct(r.actual), width: pct(r.committed), backgroundImage: HATCH }} />
                )}
                {r.budget > 0 && <div className="absolute -inset-y-1 w-0.5 bg-foreground" style={{ left: `calc(${pct(r.budget)} - 1px)` }} />}
              </div>
              <div className="text-xs sm:text-right">
                <span className="num block font-medium text-foreground">{formatRupiah(r.actual)}</span>
                <span className="block text-muted-foreground">
                  {r.budget > 0 ? t('bars.ofBudget', { amount: formatRupiah(r.budget) }) : t('bars.noBudget')}
                  {usedPct != null && <span className={cn('num', over > 0 && 'font-medium text-danger-text')}> · {formatNumber(usedPct, { maxDecimals: 0 })}%</span>}
                </span>
                {r.committed > 0 && <span className="block text-muted-foreground">{t('bars.committedValue', { amount: formatRupiah(r.committed) })}</span>}
                {over > 0 && (
                  <span className="inline-flex items-center gap-1 font-medium text-danger-text">
                    <AlertTriangle className="size-3.5" aria-hidden />{t('bars.overBy', { amount: formatRupiah(over) })}
                  </span>
                )}
              </div>
            </li>
          );
        })}
      </ul>
    </figure>
  );
}
