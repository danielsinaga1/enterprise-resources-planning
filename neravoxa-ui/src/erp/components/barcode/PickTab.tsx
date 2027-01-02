/** Ambil: kerjakan pick list dengan pindai barang; kuantitas bertambah per pindai dan dijaga tidak melebihi daftar. */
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
import { ConfirmDialog, EmptyState, type Paginated } from '@/components/shared';
import { FormError } from '../sales/dialog-parts-b';
import { PL_BASE, type PickListDetail, type PickListRow } from '../reservation/common';
import MultiplierField from './MultiplierField';
import ScanBar from './ScanBar';
import { applyPick, errorMessage, forgetSerials, num, qty, scanQuantity, type ScanMatch } from './common';
import { useScanDraft } from './useScanDraft';

export default function PickTab({ warehouseId, openId, onOpen, canEdit }: { warehouseId: string; openId: string | null; onOpen: (id: string | null) => void; canEdit: boolean }) {
  const { t } = useTranslation('barcode');
  const query = useQuery({
    queryKey: ['stock-reservations', 'pick-lists', 'scan', warehouseId],
    queryFn: async () => (await api.get<Paginated<PickListRow>>(PL_BASE, { params: { status: 'Open', warehouseId: warehouseId || undefined, limit: 100 } })).data.data,
    enabled: !openId,
  });
  if (openId) return <PickWork key={openId} id={openId} canEdit={canEdit} onBack={() => onOpen(null)} />;
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <ScanBar label={t('pick.scanList')} hint={t('pick.hint')} accept={(m) => m.type === 'pick'}
        onMatch={(m) => { onOpen(m.id); return { ok: true, message: m.code }; }} />
      <FormError message={query.error ? errorMessage(query.error, t('common.failed')) : ''} />
      {query.isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
      {query.data?.length === 0 && <EmptyState compact title={t('pick.empty')} description={t('pick.emptyHint')} />}
      {!!query.data?.length && (
        <ul className="divide-y divide-border rounded-lg border border-border bg-card" aria-label={t('pick.list')}>
          {query.data.map((p) => (
            <li key={p.id}>
              <button type="button" onClick={() => onOpen(p.id)} className="flex min-h-11 w-full items-start justify-between gap-3 px-4 py-3 text-left text-sm hover:bg-muted/50">
                <span className="min-w-0">
                  <span className="block font-medium">{p.pickNumber}</span>
                  <span className="block text-xs text-muted-foreground">{[p.customerName, p.soNumber, p.warehouseName, formatDate(p.date)].join(' · ')}</span>
                </span>
                <span className="shrink-0 text-muted-foreground">{t('pick.lineCount', { count: p.lineCount })}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

interface PickDraft {
  picked: Record<string, number>;
  /** Nomor seri yang sudah dipindai → barisnya, supaya unit yang sama tidak terhitung dua kali. */
  serials: Record<string, string>;
}
const EMPTY: PickDraft = { picked: {}, serials: {} };

function PickWork({ id, canEdit, onBack }: { id: string; canEdit: boolean; onBack: () => void }) {
  const { t } = useTranslation('barcode');
  const queryClient = useQueryClient();
  const { data: pl, error: loadError } = useQuery({
    queryKey: ['stock-reservations', 'pick-list', id],
    queryFn: async () => (await api.get<PickListDetail>(`${PL_BASE}/${id}`)).data,
  });
  const draft = useScanDraft<PickDraft>(`pick_${id}`, EMPTY);
  const [multiplier, setMultiplier] = useState(1);
  const [lastLine, setLastLine] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState('');
  const editable = canEdit && pl?.status === 'Open';
  const { picked, serials } = editable ? draft.value : EMPTY;
  const save = useMutation({
    mutationFn: () => api.put(`${PL_BASE}/${id}/picked`, { lines: pl!.lines.map((l) => ({ id: l.id, pickedQty: picked[l.id] ?? 0 })) }),
    onSuccess: () => {
      toast.success(t('pick.saved', { number: pl!.pickNumber }));
      draft.clear(EMPTY);
      queryClient.invalidateQueries({ queryKey: ['stock-reservations'] });
      setConfirming(false);
      onBack();
    },
    onError: (err) => {
      setConfirming(false);
      setError(errorMessage(err, t('common.failed')));
    },
  });
  const back = <Button variant="ghost" size="sm" onClick={onBack} disabled={save.isPending}><ArrowLeft aria-hidden />{t('common.back')}</Button>;
  if (!pl) {
    return (
      <div className="mx-auto max-w-2xl space-y-4">
        {back}
        {loadError ? <FormError message={errorMessage(loadError, t('common.failed'))} /> : <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
      </div>
    );
  }
  const onMatch = (m: ScanMatch) => {
    if (m.serialId && m.serialId in serials) return { ok: false, message: t('scan.serialTwice', { serial: m.serialNo }) };
    const r = applyPick(pl.lines, picked, m.itemId!, scanQuantity(m, multiplier));
    if (!r.ok) return { ok: false, message: t(r.reason === 'over' ? 'pick.over' : 'pick.notOnList', { name: m.itemName }) };
    draft.save({ picked: r.value, serials: m.serialId ? { ...serials, [m.serialId]: r.lineId } : serials });
    setLastLine(r.lineId);
    const line = pl.lines.find((l) => l.id === r.lineId)!;
    return { ok: true, message: t('pick.progress', { name: line.itemName, done: qty(r.value[r.lineId]), total: qty(line.quantity), unit: line.unit }) };
  };
  const isDone = (l: PickListDetail['lines'][number]) => (editable ? picked[l.id] ?? 0 : num(l.pickedQty)) >= num(l.quantity) - 0.0005;
  const over = pl.lines.some((l) => (picked[l.id] ?? 0) > num(l.quantity) + 0.0005);
  const doneCount = pl.lines.filter(isDone).length;
  const any = pl.lines.some((l) => (picked[l.id] ?? 0) > 0);
  // Urut lokasi supaya petugas tidak bolak-balik; baris yang sudah lengkap turun ke bawah.
  const lines = [...pl.lines].sort((a, b) => Number(isDone(a)) - Number(isDone(b)) || (a.locationHint ?? '~').localeCompare(b.locationHint ?? '~') || a.lineNo - b.lineNo);
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      {back}
      <div className="rounded-lg border border-border bg-card p-4">
        <h2 className="text-lg font-semibold">{pl.pickNumber}</h2>
        <p className="text-sm text-muted-foreground">{[pl.customerName, pl.soNumber, pl.warehouseName].join(' · ')}</p>
        {editable && <p className="mt-1 text-sm font-medium">{t('pick.doneCount', { done: doneCount, total: pl.lines.length })}</p>}
      </div>
      {!editable && (
        <p role="status" className="rounded-md bg-muted px-3 py-2 text-sm">
          {t(pl.status === 'Open' ? 'common.readOnly' : 'pick.notOpen')}{' '}
          <Link className="text-primary underline-offset-4 hover:underline" to={`/stock-reservations?tab=pick-lists&pl=${pl.id}`}>{t('pick.openDetail')}</Link>
        </p>
      )}
      {editable && (
        <div className="space-y-3">
          <ScanBar label={t('pick.scanItem')} accept={(m) => !!m.itemId} onMatch={onMatch} disabled={save.isPending || confirming} />
          <MultiplierField value={multiplier} onChange={setMultiplier} />
        </div>
      )}
      <ul className="divide-y divide-border rounded-lg border border-border bg-card" aria-label={t('pick.lines')}>
        {lines.map((l) => (
          <li key={l.id} className={cn('flex items-start justify-between gap-3 px-4 py-3 text-sm', l.id === lastLine && 'bg-primary-subtle', isDone(l) && l.id !== lastLine && 'bg-success-subtle')}>
            <div className="min-w-0">
              <p className="break-words font-medium">{l.itemName}</p>
              <p className="text-xs text-muted-foreground">{l.itemCode}</p>
              {l.locationHint && <p className="mt-1 text-xs">{l.locationHint}</p>}
            </div>
            <div className="flex shrink-0 items-center gap-2">
              {editable
                ? <NumberInput className="num h-11 w-20 text-right" min={0} step="any" inputMode="decimal" aria-label={t('pick.pickedFor', { name: l.itemName })}
                    value={picked[l.id] ?? ''} placeholder="0" disabled={save.isPending}
                    onChange={(e) => {
                      const next = Math.max(0, Number(e.target.value) || 0);
                      draft.save({ serials: next === 0 ? forgetSerials(serials, l.id) : serials, picked: { ...picked, [l.id]: next } });
                    }} />
                : <span className="num">{l.pickedQty == null ? '—' : qty(l.pickedQty)}</span>}
              <span className="num whitespace-nowrap text-muted-foreground">/ {qty(l.quantity)} {l.unit}</span>
            </div>
          </li>
        ))}
      </ul>
      {over && <p role="alert" className="text-sm text-danger-text">{t('pick.overList')}</p>}
      <FormError message={error} />
      {editable && (
        <Button className="h-11 w-full sm:w-auto" disabled={!any || over || save.isPending}
          onClick={() => (doneCount < pl.lines.length ? setConfirming(true) : save.mutate())}>
          {t(save.isPending ? 'common.saving' : 'pick.finish')}
        </Button>
      )}
      <ConfirmDialog open={confirming} onOpenChange={setConfirming} title={t('pick.partialTitle')}
        description={t('pick.partialDescription', { count: pl.lines.length - doneCount })}
        confirmLabel={t('pick.finish')} loading={save.isPending} onConfirm={() => save.mutate()} />
    </div>
  );
}
