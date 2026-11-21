/**
 * Grafik tren pembacaan satu titik pemantauan: garis 2px (warna seri), penanda per pembacaan berwarna status (dengan cincin
 * permukaan 2px), garis batas waspada/alarm berlabel, grid hairline. Crosshair mengikuti penunjuk dan memilih pembacaan
 * terdekat; panah kiri/kanan melakukan hal yang sama lewat keyboard. Tabel pembacaan di bawahnya adalah tampilan tabelnya.
 */
import { useEffect, useMemo, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { formatDate, formatDateTime, formatNumber } from '@/lib/format';
import { READING_COLOR, toNum, type Num, type Reading } from './common';

const H = 240;

function niceStep(raw: number): number {
  if (!(raw > 0)) return 1;
  const p = 10 ** Math.floor(Math.log10(raw));
  const f = raw / p;
  return (f <= 1 ? 1 : f <= 2 ? 2 : f <= 2.5 ? 2.5 : f <= 5 ? 5 : 10) * p;
}

interface Limits {
  warningLow: Num;
  warningHigh: Num;
  alarmLow: Num;
  alarmHigh: Num;
}

export default function ConditionTrendChart({ readings, unit, limits, label }: { readings: Reading[]; unit: string; limits: Limits; label: string }) {
  const { t } = useTranslation('condition');
  const wrap = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(640);
  const [active, setActive] = useState<number | null>(null);
  // Fokus keyboard: pointer yang keluar dari plot tidak menghapus pembacaan yang sedang dipilih lewat panah.
  const [focused, setFocused] = useState(false);

  useEffect(() => {
    const el = wrap.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver((entries) => setWidth(Math.max(280, Math.floor(entries[0].contentRect.width))));
    ro.observe(el);
    return () => ro.disconnect();
  }, [readings.length > 0]);

  const data = useMemo(() => [...readings]
    .map((r) => ({ ...r, v: toNum(r.value), t: new Date(r.readingAt).getTime() }))
    .filter((r): r is typeof r & { v: number } => r.v !== null)
    .sort((a, b) => a.t - b.t), [readings]);

  const lines = useMemo(() => ([
    { key: 'alarmHigh', v: toNum(limits.alarmHigh), color: 'var(--chart-alarm)', label: t('chart.alarm') },
    { key: 'warningHigh', v: toNum(limits.warningHigh), color: 'var(--chart-warning)', label: t('chart.warning') },
    { key: 'warningLow', v: toNum(limits.warningLow), color: 'var(--chart-warning)', label: t('chart.warning') },
    { key: 'alarmLow', v: toNum(limits.alarmLow), color: 'var(--chart-alarm)', label: t('chart.alarm') },
  ].filter((l): l is typeof l & { v: number } => l.v !== null)), [limits, t]);

  if (data.length === 0) return <p className="text-sm text-muted-foreground">{t('chart.empty')}</p>;

  // Layar sempit: label batas pindah ke dalam area plot (di atas garisnya) agar plot tidak terlalu sempit.
  const compact = width < 440;
  const M = { top: 14, right: compact ? 12 : 112, bottom: 30, left: 52 };
  const iw = width - M.left - M.right;
  const ih = H - M.top - M.bottom;
  const all = [...data.map((d) => d.v), ...lines.map((l) => l.v)];
  let lo = Math.min(...all);
  let hi = Math.max(...all);
  const pad = (hi - lo || Math.abs(hi) || 1) * 0.1;
  lo -= pad;
  hi += pad;
  const step = niceStep((hi - lo) / 4);
  lo = Math.floor(lo / step) * step;
  hi = Math.ceil(hi / step) * step;
  const ticks: number[] = [];
  for (let v = lo; v <= hi + step / 2; v += step) ticks.push(Number(v.toFixed(6)));
  const y = (v: number) => M.top + ih - ((v - lo) / (hi - lo || 1)) * ih;
  const t0 = data[0].t;
  const t1 = data[data.length - 1].t;
  const x = (tm: number) => (t1 === t0 ? M.left + iw / 2 : M.left + ((tm - t0) / (t1 - t0)) * iw);
  const xTicks = data.length === 1 ? [data[0]] : [0, 1, 2, 3].map((k) => t0 + ((t1 - t0) * k) / 3).map((tm) => ({ t: tm }));

  // Label batas di kanan; label yang berdempetan (< 13px) digeser ke bawah agar tidak bertumpuk.
  const labelY: number[] = [];
  lines.map((l) => y(l.v)).forEach((ly, i) => {
    let pos = ly;
    if (i > 0 && pos - labelY[i - 1] < 13) pos = labelY[i - 1] + 13;
    labelY.push(pos);
  });

  const nearest = (px: number) => {
    let best = 0;
    let dist = Infinity;
    data.forEach((d, i) => {
      const dx = Math.abs(x(d.t) - px);
      if (dx < dist) {
        dist = dx;
        best = i;
      }
    });
    return best;
  };
  const onMove = (e: PointerEvent<SVGRectElement>) => {
    const svg = e.currentTarget.ownerSVGElement;
    if (!svg) return;
    const rect = svg.getBoundingClientRect();
    setActive(nearest(((e.clientX - rect.left) / rect.width) * width));
  };
  const onKey = (e: KeyboardEvent<HTMLDivElement>) => {
    if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      e.preventDefault();
      setActive((cur) => {
        const base = cur ?? data.length - 1;
        return Math.max(0, Math.min(data.length - 1, base + (e.key === 'ArrowLeft' ? -1 : 1)));
      });
    } else if (e.key === 'Home') {
      e.preventDefault();
      setActive(0);
    } else if (e.key === 'End') {
      e.preventDefault();
      setActive(data.length - 1);
    } else if (e.key === 'Escape' && active !== null) {
      // Escape pertama hanya menutup tooltip; berikutnya menutup dialog seperti biasa.
      e.stopPropagation();
      setActive(null);
    }
  };
  const a = active === null ? null : data[active];
  const value = (v: number) => `${formatNumber(v, { maxDecimals: 4 })} ${unit}`.trim();
  const tipLeft = a ? Math.min(Math.max(x(a.t), 90), width - 90) : 0;

  return (
    <div ref={wrap} className="relative w-full">
      <div
        role="group"
        aria-label={t('chart.label', { name: label })}
        aria-describedby="condition-chart-help"
        tabIndex={0}
        onKeyDown={onKey}
        onFocus={() => { setFocused(true); setActive((cur) => cur ?? data.length - 1); }}
        onBlur={() => { setFocused(false); setActive(null); }}
        className="rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
      >
        <svg width={width} height={H} viewBox={`0 0 ${width} ${H}`} className="block" aria-hidden>
          {ticks.map((v) => (
            <g key={v}>
              <line x1={M.left} x2={M.left + iw} y1={y(v)} y2={y(v)} stroke="var(--border)" strokeWidth={1} />
              <text x={M.left - 8} y={y(v)} dy="0.32em" textAnchor="end" fontSize={11} fill="var(--muted-foreground)" className="tabular-nums">
                {formatNumber(v, { maxDecimals: 3 })}
              </text>
            </g>
          ))}
          {xTicks.map((d, i) => (
            <text key={i} x={x(d.t)} y={H - 8} fontSize={11} fill="var(--muted-foreground)"
              textAnchor={data.length === 1 ? 'middle' : i === 0 ? 'start' : i === xTicks.length - 1 ? 'end' : 'middle'}>
              {formatDate(new Date(d.t), 'short')}
            </text>
          ))}
          {lines.map((l, i) => (
            <g key={l.key}>
              <line x1={M.left} x2={M.left + iw} y1={y(l.v)} y2={y(l.v)} stroke={l.color} strokeWidth={1} />
              {compact ? (
                <text x={M.left + iw - 2} y={y(l.v) - 4} textAnchor="end" fontSize={10} fill="var(--muted-foreground)">
                  {l.label} {formatNumber(l.v, { maxDecimals: 3 })}
                </text>
              ) : (
                <>
                  <line x1={M.left + iw + 8} x2={M.left + iw + 20} y1={labelY[i]} y2={labelY[i]} stroke={l.color} strokeWidth={2} strokeLinecap="round" />
                  <text x={M.left + iw + 24} y={labelY[i]} dy="0.32em" fontSize={11} fill="var(--muted-foreground)">
                    {l.label} {formatNumber(l.v, { maxDecimals: 3 })}
                  </text>
                </>
              )}
            </g>
          ))}
          {data.length > 1 && (
            <polyline points={data.map((d) => `${x(d.t)},${y(d.v)}`).join(' ')} fill="none" stroke="var(--chart-series)" strokeWidth={2}
              strokeLinejoin="round" strokeLinecap="round" />
          )}
          {a && <line x1={x(a.t)} x2={x(a.t)} y1={M.top} y2={M.top + ih} stroke="var(--border-strong)" strokeWidth={1} />}
          {data.map((d, i) => (
            <circle key={d.id} cx={x(d.t)} cy={y(d.v)} r={active === i ? 6 : 4} fill={READING_COLOR[d.status]} stroke="var(--card)" strokeWidth={2} />
          ))}
          <rect x={M.left} y={M.top} width={iw} height={ih} fill="transparent" onPointerMove={onMove} onPointerLeave={() => { if (!focused) setActive(null); }} />
        </svg>
      </div>
      <p id="condition-chart-help" className="sr-only">{t('chart.help')}</p>
      <p className="sr-only" aria-live="polite">
        {a ? `${formatDateTime(a.readingAt)}: ${value(a.v)}, ${t(`status.${a.status}`)}` : ''}
      </p>
      {a && (
        <div aria-hidden className="pointer-events-none absolute z-10 -translate-x-1/2 rounded-md border border-border bg-popover px-2.5 py-1.5 text-xs shadow-md"
          style={{ left: tipLeft, top: y(a.v) - 80 >= 0 ? y(a.v) - 80 : y(a.v) + 14 }}>
          <p className="text-sm font-semibold text-foreground">{value(a.v)}</p>
          <p className="flex items-center gap-1.5 text-muted-foreground">
            <span className="inline-block h-0.5 w-3 rounded-full" style={{ background: READING_COLOR[a.status] }} />
            {t(`status.${a.status}`)}
          </p>
          <p className="text-muted-foreground">{formatDateTime(a.readingAt)}</p>
        </div>
      )}
    </div>
  );
}
