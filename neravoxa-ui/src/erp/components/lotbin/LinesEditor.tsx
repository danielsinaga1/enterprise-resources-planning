/**
 * Editor baris alokasi Lot & Rak.
 * - mode "in" (penyimpanan / saldo awal): rak + lot (pilih lot yang ada atau isi lot baru beserta tanggalnya) + kuantitas.
 * - mode "out" (pengambilan): sumber = saldo rak/lot yang tersedia + kuantitas.
 */
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { newLine, num, qty, type Bin, type LineForm, type Num } from './common';

export interface SourceOption {
  key: string;
  binId: string | null;
  lotId: string | null;
  label: string;
  max: number;
}

export const sourceKey = (binId: string | null | undefined, lotId: string | null | undefined) => `${binId || '-'}|${lotId || '-'}`;

interface Rules {
  mode: 'in' | 'out';
  hasBins: boolean;
  trackLots: boolean;
  trackExpiry: boolean;
  /** Batas total kuantitas (sisa gerakan / saldo awal tersedia). */
  max: number;
  sources?: SourceOption[];
}

/** Kunci i18n masalah pertama pada baris, atau null bila siap disimpan. */
export function linesProblem(lines: LineForm[], r: Rules): string | null {
  let total = 0;
  for (const l of lines) {
    const q = Number(l.quantity);
    if (!(q > 0)) return 'lines.problems.quantity';
    total += q;
    if (r.mode === 'out') {
      const src = r.sources?.find((s) => s.key === sourceKey(l.binId, l.lotId));
      if (!src) return 'lines.problems.source';
      if (q > src.max + 0.0005) return 'lines.problems.sourceMax';
      continue;
    }
    if (r.hasBins && !l.binId) return 'lines.problems.bin';
    if (r.trackLots && !l.lotId && !l.lotNumber.trim()) return 'lines.problems.lot';
    if (r.trackLots && r.trackExpiry && !l.lotId && !l.expiryDate && !l.mfgDate) return 'lines.problems.expiry';
  }
  if (total > r.max + 0.0005) return 'lines.problems.total';
  return null;
}

export const linesTotal = (lines: LineForm[]) => lines.reduce((s, l) => s + (Number(l.quantity) || 0), 0);

export default function LinesEditor({ rules, lines, onChange, bins, lots, unit, disabled }: {
  rules: Rules;
  lines: LineForm[];
  onChange: (lines: LineForm[]) => void;
  bins: Bin[];
  lots: Array<{ id: string; lotNumber: string; expiryDate: string | null }>;
  unit: string;
  disabled?: boolean;
}) {
  const { t } = useTranslation('lotbin');
  const set = (key: string, patch: Partial<LineForm>) => onChange(lines.map((l) => (l.key === key ? { ...l, ...patch } : l)));
  const remove = (key: string) => onChange(lines.filter((l) => l.key !== key));
  const used = linesTotal(lines);
  const rest = Math.max(0, rules.max - used);
  const lotOptions = [
    { value: NONE_VALUE, label: t('lines.newLot') },
    ...lots.map((l) => ({ value: l.id, label: l.lotNumber, hint: l.expiryDate ? t('lines.expShort', { date: formatDate(l.expiryDate) }) : undefined })),
  ];

  return (
    <div className="space-y-2">
      {lines.length === 0 && <p className="text-sm text-muted-foreground">{t('lines.none')}</p>}
      {lines.map((l, idx) => (
        <div key={l.key} className="rounded-md border border-border p-3">
          <div className="mb-2 flex items-center justify-between">
            <span className="text-xs font-medium text-muted-foreground">{t('lines.line', { n: idx + 1 })}</span>
            {!disabled && (
              <Button variant="ghost" size="icon" aria-label={t('lines.remove', { n: idx + 1 })} onClick={() => remove(l.key)}><Trash2 aria-hidden /></Button>
            )}
          </div>
          {rules.mode === 'out' ? (
            <div className="grid gap-3 sm:grid-cols-4">
              <Field label={t('lines.source')} required className="sm:col-span-3">
                {(control) => (
                  <Select value={l.binId || l.lotId ? sourceKey(l.binId, l.lotId) : ''} disabled={disabled}
                    onValueChange={(v) => {
                      const src = rules.sources?.find((s) => s.key === v);
                      if (src) set(l.key, { binId: src.binId ?? '', lotId: src.lotId ?? '' });
                    }}>
                    <SelectTrigger {...control}><SelectValue placeholder={t('lines.sourcePlaceholder')} /></SelectTrigger>
                    <SelectContent>
                      {(rules.sources ?? []).map((s) => <SelectItem key={s.key} value={s.key}>{s.label}</SelectItem>)}
                    </SelectContent>
                  </Select>
                )}
              </Field>
              <Field label={t('lines.quantity', { unit })} required>
                <NumberInput min={0} step="any" value={l.quantity} disabled={disabled} onChange={(e) => set(l.key, { quantity: e.target.value })} />
              </Field>
            </div>
          ) : (
            <div className="grid gap-3 sm:grid-cols-6">
              {rules.hasBins && (
                <Field label={t('lines.bin')} required className="sm:col-span-2">
                  {(control) => (
                    <Select value={l.binId} disabled={disabled} onValueChange={(v) => set(l.key, { binId: v ?? '' })}>
                      <SelectTrigger {...control}><SelectValue placeholder={t('lines.binPlaceholder')} /></SelectTrigger>
                      <SelectContent>
                        {bins.map((b) => (
                          <SelectItem key={b.id} value={b.id}>{b.code}{b.name ? ` · ${b.name}` : ''}{b.zone ? ` (${b.zone})` : ''}</SelectItem>
                        ))}
                      </SelectContent>
                    </Select>
                  )}
                </Field>
              )}
              {rules.trackLots && (
                <div className="sm:col-span-2">
                  <ComboboxField label={t('lines.lot')} required value={l.lotId || NONE_VALUE} options={lotOptions} disabled={disabled}
                    onChange={(v) => set(l.key, { lotId: !v || v === NONE_VALUE ? '' : v })} placeholder={t('lines.lotPlaceholder')} />
                </div>
              )}
              <Field label={t('lines.quantity', { unit })} required className="sm:col-span-2">
                <NumberInput min={0} step="any" value={l.quantity} disabled={disabled} onChange={(e) => set(l.key, { quantity: e.target.value })} />
              </Field>
              {rules.trackLots && !l.lotId && (
                <>
                  <Field label={t('lines.lotNumber')} required className="sm:col-span-2">
                    <Input value={l.lotNumber} disabled={disabled} onChange={(e) => set(l.key, { lotNumber: e.target.value })} placeholder={t('lines.lotNumberPlaceholder')} />
                  </Field>
                  <Field label={t('lines.mfgDate')} className="sm:col-span-2">
                    <DateInput value={l.mfgDate} onChange={(v) => set(l.key, { mfgDate: v })} />
                  </Field>
                  <Field label={t('lines.expiryDate')} required={rules.trackExpiry} hint={rules.trackExpiry ? t('lines.expiryHint') : undefined} className="sm:col-span-2">
                    <DateInput value={l.expiryDate} onChange={(v) => set(l.key, { expiryDate: v })} />
                  </Field>
                </>
              )}
            </div>
          )}
        </div>
      ))}
      <div className="flex flex-wrap items-center justify-between gap-2">
        {!disabled ? (
          <Button variant="outline" size="sm" disabled={rest <= 0.0005}
            onClick={() => onChange([...lines, newLine({ quantity: rest > 0 ? String(Number(rest.toFixed(3))) : '' })])}>
            <Plus aria-hidden />{t('lines.add')}
          </Button>
        ) : <span />}
        <p className="text-sm">
          {t('lines.total')}: <span className="num font-semibold">{qty(used)}</span> / <span className="num">{qty(rules.max)}</span> {unit}
        </p>
      </div>
    </div>
  );
}

/** Label sumber saldo: "A-01 · LOT-7 · kdl 25 Nov 2026 — 40 kg". */
export function sourceLabel(t: TFunction<'lotbin'>, s:{ binCode: string | null; lotNumber: string | null; expiryDate: string | null }, available: Num, unit: string) {
  const parts = [s.binCode ?? t('lines.noBin')];
  if (s.lotNumber) parts.push(s.lotNumber);
  if (s.expiryDate) parts.push(t('lines.expShort', { date: formatDate(s.expiryDate) }));
  return `${parts.join(' · ')} — ${qty(num(available))} ${unit}`;
}
