/** Pindah rak: pindai rak asal → barang/lot → rak tujuan, isi jumlah, simpan (dokumen PRK-… di Lot & Rak). */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ArrowRight } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { Field } from '@/components/shared';
import { FormError } from '../sales/dialog-parts-b';
import { LB_BASE, type BinTransfer } from '../lotbin/common';
import ScanBar from './ScanBar';
import { BC_BASE, errorMessage, matchContents, num, qty, todayIso, type ScanMatch, type StockInfo, type StockLocation } from './common';

const rowKey = (r: StockLocation) => `${r.itemId}|${r.lotId ?? '-'}`;

export default function MoveTab({ warehouseId }: { warehouseId: string }) {
  const { t } = useTranslation('barcode');
  const queryClient = useQueryClient();
  const [from, setFrom] = useState<ScanMatch | null>(null);
  const [selected, setSelected] = useState('');
  const [to, setTo] = useState<ScanMatch | null>(null);
  const [quantity, setQuantity] = useState('');
  const [error, setError] = useState('');
  const contents = useQuery({
    queryKey: ['barcodes', 'stock', 'bin', from?.id],
    // Cache yang sama dengan tab Cek selalu menyimpan StockInfo lengkap.
    queryFn: async () => (await api.get<StockInfo>(`${BC_BASE}/stock`, { params: { type: 'bin', id: from!.id } })).data,
    select: (stock) => stock.locations,
    enabled: !!from,
  });
  const rows = (contents.data ?? []).filter((r) => num(r.quantity) > 0);
  const row = rows.find((r) => rowKey(r) === selected);
  const pick = (r: StockLocation) => {
    setSelected(rowKey(r));
    setQuantity(String(num(r.quantity)));
    setError('');
  };
  const reset = () => {
    setFrom(null);
    setSelected('');
    setTo(null);
    setQuantity('');
    setError('');
  };
  const save = useMutation({
    mutationFn: async () => (await api.post<BinTransfer>(`${LB_BASE}/bin-transfers`, {
      date: todayIso(), itemId: row!.itemId, warehouseId: row!.warehouseId, fromBinId: from!.id, toBinId: to!.id, lotId: row!.lotId, quantity: Number(quantity), notes: null,
    })).data,
    onSuccess: (d) => {
      toast.success(t('move.saved', { number: d.transferNumber }));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      queryClient.invalidateQueries({ queryKey: ['barcodes', 'stock'] });
      reset();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const onMatch = (m: ScanMatch) => {
    if (m.type === 'bin') {
      if (!from || !row) {
        setFrom(m);
        setSelected('');
        setTo(null);
        return { ok: true, message: t('move.fromSet', { code: m.code, warehouse: m.warehouseName }) };
      }
      if (m.id === from.id) return { ok: false, message: t('move.sameBin') };
      if (m.warehouseId !== from.warehouseId) return { ok: false, message: t('scan.otherWarehouse', { code: m.code, warehouse: m.warehouseName }) };
      if (m.isActive === false) return { ok: false, message: t('scan.inactiveBin', { code: m.code }) };
      setTo(m);
      return { ok: true, message: t('move.toSet', { code: m.code }) };
    }
    if (!from) return { ok: false, message: t('move.scanFromFirst') };
    if (!contents.data) return { ok: false, message: t('move.loadingContents') };
    const own = matchContents(rows, m);
    if (own.length === 0) return { ok: false, message: t('move.notInBin', { name: m.itemName, code: from.code }) };
    if (own.length > 1) return { ok: false, message: t('move.chooseLot', { name: m.itemName }) };
    pick(own[0]);
    return { ok: true, message: `${own[0].itemName}${own[0].lotNumber ? ` · ${own[0].lotNumber}` : ''}` };
  };
  const q = Number(quantity);
  const over = !!row && q > num(row.quantity) + 0.0005;
  const step = !from ? 'move.stepFrom' : !row ? 'move.stepItem' : 'move.stepTo';
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <ScanBar label={t(step)} hint={t('move.hint')} warehouseId={from?.warehouseId ?? warehouseId} accept={(m) => m.type === 'bin' || !!m.itemId} onMatch={onMatch} disabled={save.isPending} />
      {from && (
        <div className="flex items-center justify-between gap-3 rounded-lg border border-border bg-card p-4">
          <p className="flex min-w-0 flex-wrap items-center gap-2 font-medium">
            <span>{from.code}</span><ArrowRight className="size-4 text-muted-foreground" aria-hidden />
            <span className={cn(!to && 'text-muted-foreground')}>{to?.code ?? '…'}</span>
            <span className="w-full text-xs font-normal text-muted-foreground">{from.warehouseName}</span>
          </p>
          <Button variant="outline" size="sm" onClick={reset} disabled={save.isPending}>{t('move.reset')}</Button>
        </div>
      )}
      {contents.error && <FormError message={errorMessage(contents.error, t('common.failed'))} />}
      {from && contents.data && (
        <ul className="divide-y divide-border rounded-lg border border-border bg-card" aria-label={t('check.contents')}>
          {rows.map((r) => (
            <li key={rowKey(r)}>
              <button type="button" aria-pressed={rowKey(r) === selected} onClick={() => pick(r)}
                className={cn('flex min-h-11 w-full items-start justify-between gap-3 px-4 py-2.5 text-left text-sm hover:bg-muted/50', rowKey(r) === selected && 'bg-primary-subtle')}>
                <span className="min-w-0">
                  <span className="block break-words font-medium">{r.itemName}</span>
                  <span className="block text-xs text-muted-foreground">
                    {[r.itemCode, r.lotNumber, r.expiryDate ? t('fields.expires', { date: formatDate(r.expiryDate) }) : null].filter(Boolean).join(' · ')}
                  </span>
                </span>
                <span className="num shrink-0">{qty(r.quantity)} {r.unit}</span>
              </button>
            </li>
          ))}
          {rows.length === 0 && <li className="px-4 py-4 text-sm text-muted-foreground">{t('check.emptyBin')}</li>}
        </ul>
      )}
      {row && (
        <Field label={t('fields.quantity', { unit: row.unit })} required error={over ? t('move.over', { qty: qty(row.quantity), unit: row.unit }) : undefined}>
          <NumberInput className="num h-11 text-right" min={0} step="any" inputMode="decimal" value={quantity} onChange={(e) => setQuantity(e.target.value)} />
        </Field>
      )}
      <FormError message={error} />
      {row && (
        <Button className="h-11 w-full sm:w-auto" disabled={!to || !(q > 0) || over || save.isPending} onClick={() => save.mutate()}>
          {t(save.isPending ? 'common.saving' : 'move.save')}
        </Button>
      )}
    </div>
  );
}
