/**
 * Simpan: barang masuk yang belum punya rak/lot. Pindai barang (atau pilih dari daftar) → pindai rak dan lot → simpan.
 * Alokasi ditambahkan, tidak mengganti yang ada, sehingga satu penerimaan bisa disimpan bertahap ke beberapa rak.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ArrowLeft } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DateInput, EmptyState, Field } from '@/components/shared';
import { FormError } from '../sales/dialog-parts-b';
import { LB_BASE, type MovementDetail, type PendingMovement, type PendingResult } from '../lotbin/common';
import ScanBar from './ScanBar';
import { errorMessage, num, qty, type ScanMatch } from './common';

export default function PutawayTab({ warehouseId, canEdit }: { warehouseId: string; canEdit: boolean }) {
  const { t } = useTranslation('barcode');
  const [openId, setOpenId] = useState<string | null>(null);
  const [filter, setFilter] = useState<ScanMatch | null>(null);
  const query = useQuery({
    queryKey: ['lotbin', 'pending', 'scan', warehouseId],
    queryFn: async () => (await api.get<PendingResult>(`${LB_BASE}/pending`, { params: { direction: 'In', warehouseId: warehouseId || undefined } })).data,
  });
  const rows = query.data?.data ?? [];
  if (openId) return <PutawayForm key={openId} id={openId} canEdit={canEdit} onBack={() => { setOpenId(null); setFilter(null); }} />;

  const onMatch = (m: ScanMatch) => {
    const own = rows.filter((r) => r.itemId === m.itemId);
    if (own.length === 0) return { ok: false, message: t('putaway.nothingFor', { name: m.itemName }) };
    if (own.length === 1) setOpenId(own[0].id);
    else setFilter(m);
    return { ok: true, message: own.length === 1 ? own[0].itemName : t('putaway.several', { name: m.itemName, count: own.length }) };
  };
  const shown = filter ? rows.filter((r) => r.itemId === filter.itemId) : rows;
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <ScanBar label={t('putaway.scanItem')} hint={t('putaway.hint')} accept={(m) => !!m.itemId} onMatch={onMatch} />
      {filter && <Button variant="outline" size="sm" onClick={() => setFilter(null)}>{t('putaway.showAll')}</Button>}
      <FormError message={query.error ? errorMessage(query.error, t('common.failed')) : ''} />
      {query.isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
      {query.data && shown.length === 0 && (
        <EmptyState compact title={t(query.data.enabled ? 'putaway.empty' : 'putaway.disabled')} description={t(query.data.enabled ? 'putaway.emptyHint' : 'putaway.disabledHint')} />
      )}
      {shown.length > 0 && (
        <ul className="divide-y divide-border rounded-lg border border-border bg-card" aria-label={t('putaway.list')}>
          {shown.map((r) => <PendingRow key={r.id} row={r} onOpen={() => setOpenId(r.id)} />)}
        </ul>
      )}
    </div>
  );
}

function PendingRow({ row, onOpen }: { row: PendingMovement; onOpen: () => void }) {
  return (
    <li>
      <button type="button" onClick={onOpen} className="flex min-h-11 w-full items-start justify-between gap-3 px-4 py-3 text-left text-sm hover:bg-muted/50">
        <span className="min-w-0">
          <span className="block break-words font-medium">{row.itemName}</span>
          <span className="block text-xs text-muted-foreground">
            {[row.itemCode, row.referenceNumber ?? row.movementNumber, row.warehouseName, formatDate(row.date)].filter(Boolean).join(' · ')}
          </span>
        </span>
        <span className="num shrink-0 font-medium">{qty(row.remaining)} {row.unit}</span>
      </button>
    </li>
  );
}

function PutawayForm({ id, canEdit, onBack }: { id: string; canEdit: boolean; onBack: () => void }) {
  const { t } = useTranslation('barcode');
  const queryClient = useQueryClient();
  const key = ['lotbin', 'movement', id];
  const query = useQuery({ queryKey: key, queryFn: async () => (await api.get<MovementDetail>(`${LB_BASE}/movements/${id}`)).data });
  const d = query.data;
  const [binId, setBinId] = useState('');
  const [lotNumber, setLotNumber] = useState('');
  const [expiryDate, setExpiryDate] = useState('');
  const [quantity, setQuantity] = useState<string | null>(null);
  const [error, setError] = useState('');
  const amount = quantity ?? (d ? String(num(d.remaining)) : '');
  const knownLot = d?.lots.find((l) => l.lotNumber.toUpperCase() === lotNumber.trim().toUpperCase());
  const save = useMutation({
    mutationFn: async () => (await api.post<MovementDetail>(`${LB_BASE}/movements/${id}/allocations`, { lines: [{
      binId: binId || null,
      lotNumber: d?.trackLots ? lotNumber.trim() : null,
      expiryDate: d?.trackLots && !knownLot && expiryDate ? expiryDate : null,
      quantity: Number(amount),
    }] })).data,
    onSuccess: (next) => {
      toast.success(t('putaway.saved', { qty: qty(amount), unit: next.unit }));
      queryClient.setQueryData(key, next);
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      queryClient.invalidateQueries({ queryKey: ['barcodes', 'stock'] });
      setBinId('');
      setQuantity(null);
      setError('');
      if (num(next.remaining) <= 0) onBack();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const back = <Button variant="ghost" size="sm" onClick={onBack} disabled={save.isPending}><ArrowLeft aria-hidden />{t('common.back')}</Button>;
  if (!d) {
    return (
      <div className="mx-auto max-w-2xl space-y-4">
        {back}
        {query.error ? <FormError message={errorMessage(query.error, t('common.failed'))} /> : <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
      </div>
    );
  }
  const onMatch = (m: ScanMatch) => {
    if (m.type === 'bin') {
      if (m.warehouseId !== d.warehouseId) return { ok: false, message: t('scan.otherWarehouse', { code: m.code, warehouse: m.warehouseName }) };
      if (!d.bins.some((b) => b.id === m.id)) return { ok: false, message: t('scan.inactiveBin', { code: m.code }) };
      setBinId(m.id);
      return { ok: true, message: `${t('types.bin')} ${m.code}` };
    }
    if (m.itemId !== d.itemId) return { ok: false, message: t('scan.otherItem', { name: m.itemName }) };
    if (m.type === 'lot' && d.trackLots) setLotNumber(m.lotNumber ?? '');
    return { ok: true, message: `${t(`types.${m.type}`)} ${m.code}` };
  };
  const onUnknown = (code: string) => {
    if (!d.trackLots) return null;
    setLotNumber(code);
    return { ok: true, message: t('putaway.newLot', { lot: code }) };
  };
  const q = Number(amount);
  const needsExpiry = d.trackLots && d.trackExpiry && !!lotNumber.trim() && !knownLot;
  const valid = canEdit && q > 0 && q <= num(d.remaining) + 0.0005 && (!d.hasBins || !!binId) && (!d.trackLots || !!lotNumber.trim()) && (!needsExpiry || !!expiryDate);
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      {back}
      <div className="rounded-lg border border-border bg-card p-4">
        <h2 className="break-words text-lg font-semibold">{d.itemName}</h2>
        <p className="text-sm text-muted-foreground">{[d.itemCode, d.referenceNumber ?? d.movementNumber, d.warehouseName].filter(Boolean).join(' · ')}</p>
        <p className="num mt-1 text-sm font-medium">{t('putaway.remaining', { remaining: qty(d.remaining), total: qty(d.quantity), unit: d.unit })}</p>
      </div>
      {!canEdit && <p className="text-sm text-muted-foreground">{t('common.readOnly')}</p>}
      {canEdit && (
        <>
          <ScanBar label={t(d.hasBins ? (d.trackLots ? 'putaway.scanBinLot' : 'putaway.scanBin') : 'putaway.scanLot')} warehouseId={d.warehouseId}
            accept={(m) => m.type === 'bin' || !!m.itemId} onMatch={onMatch} onUnknown={onUnknown} disabled={save.isPending} />
          <div className="grid gap-3 sm:grid-cols-2">
            {d.hasBins && (
              <Field label={t('fields.bin')} required>
                {(control) => (
                  <Select value={binId} onValueChange={setBinId}>
                    <SelectTrigger {...control} className="h-11"><SelectValue placeholder={t('fields.binPlaceholder')} /></SelectTrigger>
                    <SelectContent>{d.bins.map((b) => <SelectItem key={b.id} value={b.id}>{b.code}{b.name ? ` · ${b.name}` : ''}</SelectItem>)}</SelectContent>
                  </Select>
                )}
              </Field>
            )}
            {d.trackLots && (
              <Field label={t('fields.lot')} required hint={lotNumber.trim() && !knownLot ? t('putaway.lotWillBeCreated') : undefined}>
                <Input className="h-11 font-mono" value={lotNumber} onChange={(e) => setLotNumber(e.target.value)} />
              </Field>
            )}
            {needsExpiry && <Field label={t('fields.expiryDate')} required><DateInput value={expiryDate} onChange={setExpiryDate} /></Field>}
            <Field label={t('fields.quantity', { unit: d.unit })} required error={q > num(d.remaining) + 0.0005 ? t('putaway.over', { qty: qty(d.remaining), unit: d.unit }) : undefined}>
              <NumberInput className="num h-11 text-right" min={0} step="any" inputMode="decimal" value={amount} onChange={(e) => setQuantity(e.target.value)} />
            </Field>
          </div>
          <FormError message={error} />
          <Button className="h-11 w-full sm:w-auto" disabled={!valid || save.isPending} onClick={() => save.mutate()}>{t(save.isPending ? 'common.saving' : 'putaway.save')}</Button>
        </>
      )}
    </div>
  );
}
