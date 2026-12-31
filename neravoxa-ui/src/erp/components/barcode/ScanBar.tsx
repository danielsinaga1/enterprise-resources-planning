/**
 * Kotak pindai: pemindai USB/Bluetooth (mengetik lalu Enter), ketik manual, atau kamera. Kode dikenali lewat
 * /barcodes/resolve satu per satu sesuai urutan pindai, lalu diteruskan ke onMatch. Bila satu kode cocok dengan beberapa
 * data yang relevan (mis. kode rak yang sama di dua gudang), petugas memilih.
 */
import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { useTranslation } from 'react-i18next';
import { Camera, CameraOff, CheckCircle2, ScanLine, XCircle } from 'lucide-react';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import CameraScanner from './CameraScanner';
import { BC_BASE, errorMessage, type ResolveResult, type ScanMatch } from './common';
import { scanFeedback } from './feedback';

/** Hasil pemrosesan satu pindaian untuk ditampilkan dan dibunyikan. */
export interface ScanOutcome {
  ok: boolean;
  message: string;
}

export interface ScanBarProps {
  label: string;
  hint?: string;
  /** Saring hasil yang relevan untuk langkah ini; hasil lain dianggap tidak cocok. */
  accept?: (m: ScanMatch) => boolean;
  onMatch: (m: ScanMatch) => ScanOutcome;
  /** Kode yang tidak dikenal (mis. nomor lot baru). Kembalikan null untuk memakai pesan bawaan. */
  onUnknown?: (code: string) => ScanOutcome | null;
  /** Dahulukan rak di gudang ini. */
  warehouseId?: string;
  disabled?: boolean;
  autoFocus?: boolean;
}

export default function ScanBar(props: ScanBarProps) {
  const { label, hint, disabled, autoFocus = true } = props;
  const { t } = useTranslation('barcode');
  const [value, setValue] = useState('');
  const [camera, setCamera] = useState(false);
  const [outcome, setOutcome] = useState<ScanOutcome | null>(null);
  const [choices, setChoices] = useState<ScanMatch[]>([]);
  const inputRef = useRef<HTMLInputElement>(null);
  const propsRef = useRef(props);
  const queue = useRef<Promise<void>>(Promise.resolve());
  const generation = useRef(0);
  const choose = useRef<((match: ScanMatch | null) => void) | null>(null);
  // Layout effect: pindaian berikutnya harus melihat hasil pindaian sebelumnya, bukan props lama.
  useLayoutEffect(() => {
    propsRef.current = props;
  });
  useLayoutEffect(() => {
    if (disabled) {
      setChoices([]);
      setOutcome(null);
    }
    return () => {
      generation.current++;
      choose.current?.(null);
      choose.current = null;
      queue.current = Promise.resolve();
    };
  }, [disabled]);

  const finish = useCallback((result: ScanOutcome) => {
    setOutcome(result);
    scanFeedback(result.ok);
  }, []);

  const process = useCallback(async (code: string, batch: number) => {
    if (batch !== generation.current || propsRef.current.disabled) return;
    try {
      const { data } = await api.get<ResolveResult>(`${BC_BASE}/resolve`, { params: { code, warehouseId: propsRef.current.warehouseId || undefined } });
      if (batch !== generation.current) return;
      const { accept, onUnknown } = propsRef.current;
      const usable = accept ? data.matches.filter(accept) : data.matches;
      if (usable.length) {
        let match: ScanMatch | null = usable[0];
        if (usable.length > 1) {
          setChoices(usable);
          finish({ ok: false, message: t('scan.ambiguous', { code }) });
          match = await new Promise<ScanMatch | null>((resolve) => { choose.current = resolve; });
          if (batch !== generation.current) return;
          choose.current = null;
          setChoices([]);
          inputRef.current?.focus();
          if (!match) return setOutcome(null);
        }
        // Komit hitungan sebelum antrean memproses kode berikutnya, termasuk saat API langsung menjawab.
        const selected = match;
        flushSync(() => finish(propsRef.current.onMatch(selected)));
        return;
      }
      if (data.matches.length > 0) {
        return finish({ ok: false, message: t('scan.wrongType', { type: t(`types.${data.matches[0].type}`), code: data.matches[0].code }) });
      }
      // Label ERP yang datanya sudah dihapus bukan kode baru.
      flushSync(() => {
        const custom = data.isLabel ? null : onUnknown?.(data.code);
        finish(custom ?? { ok: false, message: t('scan.unknown', { code }) });
      });
    } catch (err) {
      if (batch === generation.current) finish({ ok: false, message: errorMessage(err, t('scan.failed')) });
    }
  }, [finish, t]);

  const submit = useCallback((raw: string) => {
    const code = raw.trim();
    if (!code) return;
    const batch = generation.current;
    queue.current = queue.current.then(() => process(code, batch));
  }, [process]);

  // Pertahankan kamera dan penanda kode terakhir selama petugas memilih hasil.
  const cameraScan = useCallback((code: string) => {
    if (!choose.current) submit(code);
  }, [submit]);

  return (
    <div className="space-y-2">
      <div className="flex items-end gap-2">
        <label className="min-w-0 flex-1 space-y-1.5">
          <span className="text-sm font-medium">{label}</span>
          <span className="relative block">
            <ScanLine className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-muted-foreground" aria-hidden />
            <Input ref={inputRef} value={value} disabled={disabled} autoFocus={autoFocus} autoComplete="off" autoCapitalize="off" spellCheck={false}
              enterKeyHint="done" className="h-11 pl-9 font-mono" placeholder={t('scan.placeholder')}
              onChange={(e) => setValue(e.target.value)}
              onKeyDown={(e) => {
                if (e.key !== 'Enter') return;
                // Enter dari pemindai tidak boleh ikut mengirim form di sekitarnya.
                e.preventDefault();
                submit(e.currentTarget.value);
                setValue('');
              }} />
          </span>
        </label>
        <Button type="button" variant="outline" size="icon-touch" disabled={disabled} aria-pressed={camera}
          aria-label={t(camera ? 'camera.close' : 'camera.open')} onClick={() => setCamera((v) => !v)}>
          {camera ? <CameraOff aria-hidden /> : <Camera aria-hidden />}
        </Button>
      </div>
      {hint && <p className="text-xs text-muted-foreground">{hint}</p>}
      {camera && !disabled && <CameraScanner onScan={cameraScan} />}
      <div role="status" aria-live="polite">
        {outcome && (
          <p className={cn('flex items-start gap-2 rounded-md px-3 py-2 text-sm', outcome.ok ? 'bg-success-subtle text-success-text' : 'bg-danger-subtle text-danger-text')}>
            {outcome.ok ? <CheckCircle2 className="mt-0.5 size-4 shrink-0" aria-hidden /> : <XCircle className="mt-0.5 size-4 shrink-0" aria-hidden />}
            <span className="min-w-0 break-words">{outcome.message}</span>
          </p>
        )}
      </div>
      {choices.length > 0 && (
        <ul className="divide-y divide-border rounded-md border border-border" aria-label={t('scan.choose')}>
          {choices.map((m) => (
            <li key={`${m.type}-${m.id}`}>
              <button type="button" className="flex min-h-11 w-full flex-col items-start px-3 py-2 text-left text-sm hover:bg-muted/50"
                onClick={() => choose.current?.(m)}>
                <span className="font-medium">{t(`types.${m.type}`)} {m.code}</span>
                <span className="text-xs text-muted-foreground">{m.type === 'bin' ? m.warehouseName : m.name}</span>
              </button>
            </li>
          ))}
          <li><Button type="button" variant="ghost" onClick={() => choose.current?.(null)}>{t('common.cancel')}</Button></li>
        </ul>
      )}
    </div>
  );
}
