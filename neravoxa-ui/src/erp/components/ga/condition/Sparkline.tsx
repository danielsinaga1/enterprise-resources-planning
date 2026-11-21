/**
 * Sparkline 12 pembacaan terakhir untuk baris daftar: garis tipis warna peredam (de-emphasis), titik terakhir berwarna
 * status. Hanya pelengkap visual (aria-hidden) — nilai & status terakhir tertulis di kolom lain.
 */
import { READING_COLOR, toNum, type TrendPoint } from './common';

const W = 96;
const H = 28;
const PAD = 5;

export default function Sparkline({ points }: { points: TrendPoint[] }) {
  const values = points.map((p) => toNum(p.value)).filter((v): v is number => v !== null);
  if (values.length === 0) return null;
  const min = Math.min(...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  const x = (i: number) => (values.length === 1 ? W / 2 : PAD + (i * (W - PAD * 2)) / (values.length - 1));
  const y = (v: number) => H - PAD - ((v - min) / span) * (H - PAD * 2);
  const last = points[points.length - 1];
  const lx = x(values.length - 1);
  const ly = y(values[values.length - 1]);
  return (
    <svg width={W} height={H} viewBox={`0 0 ${W} ${H}`} aria-hidden className="block overflow-visible">
      {values.length > 1 && (
        <polyline points={values.map((v, i) => `${x(i)},${y(v)}`).join(' ')} fill="none" stroke="var(--muted-foreground)"
          strokeWidth={1.5} strokeLinejoin="round" strokeLinecap="round" opacity={0.7} />
      )}
      <circle cx={lx} cy={ly} r={4} fill={READING_COLOR[last.status]} stroke="var(--card)" strokeWidth={2} />
    </svg>
  );
}
