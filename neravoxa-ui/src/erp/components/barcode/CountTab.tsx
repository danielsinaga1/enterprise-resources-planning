/**
 * Hitung: isi lembar Hitung Siklus dengan pindai. Tetap hitung buta (stok sistem tidak ditampilkan); submit yang membuat
 * penyesuaian stok tetap dilakukan di menu Hitung Siklus.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ArrowLeft } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Link } from '@/lib/router';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { EmptyState, type Paginated } from '@/components/shared';
import { FormError } from '../sales/dialog-parts-b';
import { CC_BASE, previousCount, type CountDetail, type CountLine, type CountRow, type PreviousCount } from '../cyclecount/common';
import MultiplierField from './MultiplierField';
import ScanBar from './ScanBar';
import { errorMessage, forgetSerials, num, qty, round3, scanQuantity, type ScanMatch } from './common';
import { useScanDraft } from './useScanDraft';

export default function CountTab({ warehouseId, openId, onOpen, canEdit }: { warehouseId: string; openId: string | null; onOpen: (id: string | null) => void; canEdit: boolean }) {
  const { t } = useTranslation('barcode');
  const query = useQuery({
    queryKey: ['cycle-counts', 'scan', warehouseId],
    queryFn: async () => (await api.get<Paginated<CountRow>>(CC_BASE, { params: { status: 'Open', warehouseId: warehouseId || undefined, limit: 100 } })).data.data,
    enabled: !openId,
  });
  if (openId) return <CountWork key={openId} id={openId} canEdit={canEdit} onBack={() => onOpen(null)} />;
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <ScanBar label={t('count.scanSheet')} hint={t('count.hint')} accept={(m) => m.type === 'count'}
        onMatch={(m) => { onOpen(m.id); return { ok: true, message: m.code }; }} />
      <FormError message={query.error ? errorMessage(query.error, t('common.failed')) : ''} />
      {query.isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
      {query.data?.length === 0 && <EmptyState compact title={t('count.empty')} description={t('count.emptyHint')} />}
      {!!query.data?.length && (
        <ul className="divide-y divide-border rounded-lg border border-border bg-card" aria-label={t('count.list')}>
          {query.data.map((c) => (
            <li key={c.id}>
              <button type="button" onClick={() => onOpen(c.id)} className="flex min-h-11 w-full items-start justify-between gap-3 px-4 py-3 text-left text-sm hover:bg-muted/50">
                <span className="min-w-0">
                  <span className="block font-medium">{c.countNumber}</span>
                  <span className="block text-xs text-muted-foreground">{c.warehouseName} · {formatDate(c.date)}</span>
                </span>
                <span className="num shrink-0 text-muted-foreground">{c.countedCount}/{c.lineCount}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

interface CountDraft {
  /** Hanya baris yang disentuh di perangkat ini; '' = dikosongkan (belum dihitung). */
  counts: Record<string, { qty: number | ''; previous: PreviousCount }>;
  /** Nomor seri yang sudah dipindai → barisnya, supaya unit yang sama tidak terhitung dua kali. */
  serials: Record<string, string>;
}
const EMPTY: CountDraft = { counts: {}, serials: {} };

function CountWork({ id, canEdit, onBack }: { id: string; canEdit: boolean; onBack: () => void }) {
  const { t } = useTranslation('barcode');
  const queryClient = useQueryClient();
  const { data: sheet, error: loadError, refetch } = useQuery({
    queryKey: ['cycle-counts', 'sheet', id],
    queryFn: async () => (await api.get<CountDetail>(`${CC_BASE}/${id}`)).data,
  });
  const draft = useScanDraft<CountDraft>(`count_${id}`, EMPTY);
  const [multiplier, setMultiplier] = useState(1);
  const [lastLine, setLastLine] = useState('');
  const [error, setError] = useState('');
  const editable = canEdit && sheet?.status === 'Open';
  const { counts, serials } = editable ? draft.value : EMPTY;
  const change = (line: CountLine, qty: number | '', nextSerials: CountDraft['serials']) => {
    const previous = counts[line.id]?.previous ?? previousCount(line);
    draft.save({ counts: { ...counts, [line.id]: { qty, previous } }, serials: nextSerials });
  };
  const save = useMutation({
    mutationFn: async () => (await api.put<CountDetail>(`${CC_BASE}/${id}/counts`, {
      // Hanya baris yang disentuh, supaya hasil petugas lain di lembar yang sama tidak tertimpa.
      lines: sheet!.lines.filter((l) => l.id in counts).map((l) => {
        const { qty, previous } = counts[l.id];
        return { id: l.id, countedQty: qty === '' ? null : qty, notes: previous.notes, previous };
      }),
    })).data,
    onSuccess: (next) => {
      queryClient.setQueryData(['cycle-counts', 'sheet', id], next);
      queryClient.invalidateQueries({ queryKey: ['cycle-counts'] });
      // Nomor seri yang sudah dihitung tetap diingat: pindaian ulang setelah simpan tidak boleh menambah lagi.
      if (Object.keys(serials).length) draft.save({ counts: {}, serials });
      else draft.clear(EMPTY);
      setError('');
      toast.success(t('count.saved'));
    },
    onError: (err) => {
      if ((err as { response?: { status?: number } }).response?.status === 409) void refetch();
      setError(errorMessage(err, t('common.failed')));
    },
  });
  const back = <Button variant="ghost" size="sm" onClick={onBack} disabled={save.isPending}><ArrowLeft aria-hidden />{t('common.back')}</Button>;
  if (!sheet) {
    return (
      <div className="mx-auto max-w-2xl space-y-4">
        {back}
        {loadError ? <FormError message={errorMessage(loadError, t('common.failed'))} /> : <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
      </div>
    );
  }
  const current = (line: CountLine) => counts[line.id]?.qty ?? previousCount(line).countedQty ?? '';
  const conflicts = sheet.lines.filter((line) => {
    const before = counts[line.id]?.previous;
    const now = previousCount(line);
    return before && (before.countedQty !== now.countedQty || before.notes !== now.notes);
  });
  const useServerCount = (lineId: string) => {
    const remaining = { ...counts };
    delete remaining[lineId];
    draft.save({ counts: remaining, serials: forgetSerials(serials, lineId) });
    setError('');
  };
  const onMatch = (m: ScanMatch) => {
    if (save.isPending) return { ok: false, message: t('common.saving') };
    if (m.serialId && m.serialId in serials) return { ok: false, message: t('scan.serialTwice', { serial: m.serialNo }) };
    const line = sheet.lines.find((l) => l.itemId === m.itemId);
    if (!line) return { ok: false, message: t('count.notOnSheet', { name: m.itemName }) };
    const next = round3((Number(current(line)) || 0) + scanQuantity(m, multiplier));
    change(line, next, m.serialId ? { ...serials, [m.serialId]: line.id } : serials);
    setLastLine(line.id);
    return { ok: true, message: t('count.progress', { name: line.itemName, qty: qty(next), unit: line.unit }) };
  };
  const unsaved = Object.keys(counts).length;
  const counted = sheet.lines.filter((l) => current(l) !== '').length;
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      {back}
      <div className="rounded-lg border border-border bg-card p-4">
        <h2 className="text-lg font-semibold">{sheet.countNumber}</h2>
        <p className="text-sm text-muted-foreground">{sheet.warehouseName} · {formatDate(sheet.date)}</p>
        <p className="mt-1 text-sm font-medium">{t('count.doneCount', { done: counted, total: sheet.lines.length })}</p>
      </div>
      {!editable && <p role="status" className="rounded-md bg-muted px-3 py-2 text-sm">{t(sheet.status === 'Open' ? 'common.readOnly' : 'count.notOpen')}</p>}
      {editable && (
        <div className="space-y-3">
          <ScanBar label={t('count.scanItem')} accept={(m) => !!m.itemId} onMatch={onMatch} disabled={save.isPending} />
          <MultiplierField value={multiplier} onChange={setMultiplier} />
        </div>
      )}
      <ul className="divide-y divide-border rounded-lg border border-border bg-card" aria-label={t('count.lines')}>
        {sheet.lines.map((l) => (
          <li key={l.id} className={cn('flex items-start justify-between gap-3 px-4 py-3 text-sm', l.id === lastLine && 'bg-primary-subtle')}>
            <div className="min-w-0">
              <p className="break-words font-medium">{l.itemName}</p>
              <p className="text-xs text-muted-foreground">{l.itemCode}{l.id in counts ? ` · ${t('count.unsaved')}` : ''}</p>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              {editable
                ? <NumberInput className="num h-11 w-24 text-right" min={0} step="any" inputMode="decimal" aria-label={t('count.countedFor', { name: l.itemName })}
                    value={current(l)} disabled={save.isPending}
                    onChange={(e) => {
                      const next = e.target.value === '' ? '' : Math.max(0, Number(e.target.value));
                      change(l, next, next ? serials : forgetSerials(serials, l.id));
                    }} />
                : <span className="num">{l.countedQty == null ? '—' : qty(l.countedQty)}</span>}
              <span className="text-muted-foreground">{l.unit}</span>
            </div>
          </li>
        ))}
      </ul>
      {conflicts.map((line) => (
        <div key={line.id} role="alert" className="space-y-2 rounded-md bg-warning-subtle p-3 text-sm">
          <p>{t('count.conflict', { name: line.itemName, value: line.countedQty == null ? '—' : qty(line.countedQty), unit: line.unit })}</p>
          {line.notes && <p>{line.notes}</p>}
          <Button variant="outline" size="sm" onClick={() => useServerCount(line.id)}>{t('count.useServer')}</Button>
        </div>
      ))}
      <FormError message={conflicts.length ? '' : error} />
      {editable && (
        <div className="flex flex-wrap items-center gap-3">
          <Button className="h-11 w-full sm:w-auto" disabled={unsaved === 0 || conflicts.length > 0 || save.isPending} onClick={() => save.mutate()}>
            {t(save.isPending ? 'common.saving' : 'count.save', { count: unsaved })}
          </Button>
          <Link className="text-sm text-primary underline-offset-4 hover:underline" to={`/cycle-counts?tab=sheets&sheet=${sheet.id}`}>{t('count.openSheet')}</Link>
        </div>
      )}
    </div>
  );
}
