/**
 * Pindah rak dalam satu gudang: pilih saldo sumber (item × rak × lot), rak tujuan, dan kuantitas. Tidak membuat gerakan
 * stok; hanya memindahkan saldo rak/lot (nomor PRK-…).
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import { LB_BASE, errorMessage, num, qty, todayIso, useBins, type BinTransfer, type StockResult, type StockRow } from './common';

const rowKey = (r: Pick<StockRow, 'itemId' | 'binId' | 'lotId'>) => `${r.itemId}|${r.binId ?? '-'}|${r.lotId ?? '-'}`;

export default function BinTransferDialog({ preset, onClose }: { preset?: StockRow; onClose: () => void }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState(preset?.warehouseId ?? '');
  const [source, setSource] = useState(preset ? rowKey(preset) : '');
  const [toBinId, setToBinId] = useState('');
  const [quantity, setQuantity] = useState(preset ? String(num(preset.quantity)) : '');
  const [date, setDate] = useState(todayIso());
  const [notes, setNotes] = useState('');
  const [error, setError] = useState('');

  const stock = useQuery({
    queryKey: ['lotbin', 'stock', { warehouseId }],
    queryFn: async () => (await api.get<StockResult>(`${LB_BASE}/stock`, { params: { warehouseId } })).data,
    enabled: !!warehouseId,
  });
  const { data: bins } = useBins(warehouseId ? warehouseId : null);
  const rows = useMemo(() => (stock.data?.data ?? []).filter((r) => r.binId && num(r.quantity) > 0), [stock.data]);
  const src = rows.find((r) => rowKey(r) === source) ?? (preset && rowKey(preset) === source ? preset : undefined);
  const options = rows.map((r) => ({
    value: rowKey(r),
    label: `${r.itemName} · ${r.binCode}${r.lotNumber ? ` · ${r.lotNumber}` : ''}`,
    hint: `${qty(r.quantity)} ${r.unit}${r.expiryDate ? ` · ${t('lines.expShort', { date: formatDate(r.expiryDate) })}` : ''}`,
  }));
  const targets = (bins ?? []).filter((b) => b.id !== src?.binId);

  const save = useMutation({
    mutationFn: async () => (await api.post<BinTransfer>(`${LB_BASE}/bin-transfers`, {
      date, itemId: src!.itemId, warehouseId, fromBinId: src!.binId, toBinId, lotId: src!.lotId, quantity: Number(quantity), notes: notes || null,
    })).data,
    onSuccess: (d) => {
      toast.success(t('transfers.saved', { number: d.transferNumber }));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const q = Number(quantity);
  const valid = !!src && !!toBinId && !!date && q > 0 && q <= num(src.quantity) + 0.0005;

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('transfers.create')}</DialogTitle>
          <DialogDescription>{t('transfers.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('transfers.date')} required><DateInput value={date} onChange={setDate} /></Field>
            <Field label={t('transfers.warehouse')} required>
              {(control) => (
                <Select value={warehouseId} disabled={!!preset} onValueChange={(v) => { setWarehouseId(v); setSource(''); setToBinId(''); }}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('opening.warehousePlaceholder')} /></SelectTrigger>
                  <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          </div>
          {preset ? (
            <div className="rounded-md border border-border p-3 text-sm">
              <p className="font-medium">{preset.itemName}</p>
              <p className="text-xs text-muted-foreground">
                {t('transfers.from')}: {preset.binCode}{preset.lotNumber ? ` · ${preset.lotNumber}` : ''} · {qty(preset.quantity)} {preset.unit}
              </p>
            </div>
          ) : (
            <ComboboxField label={t('transfers.source')} required value={source} options={options} disabled={!warehouseId}
              onChange={(v) => {
                setSource(v);
                const r = rows.find((x) => rowKey(x) === v);
                if (r) setQuantity(String(num(r.quantity)));
              }}
              placeholder={warehouseId && rows.length === 0 && !stock.isLoading ? t('transfers.noSource') : t('transfers.sourcePlaceholder')} />
          )}
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('transfers.to')} required>
              {(control) => (
                <Select value={toBinId} onValueChange={setToBinId} disabled={!src}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('lines.binPlaceholder')} /></SelectTrigger>
                  <SelectContent>
                    {targets.map((b) => <SelectItem key={b.id} value={b.id}>{b.code}{b.name ? ` · ${b.name}` : ''}{b.zone ? ` (${b.zone})` : ''}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('lines.quantity', { unit: src?.unit ?? '' })} required
              hint={src ? t('transfers.max', { qty: qty(src.quantity), unit: src.unit }) : undefined}>
              <NumberInput min={0} step="any" value={quantity} onChange={(e) => setQuantity(e.target.value)} />
            </Field>
          </div>
          <Field label={t('common.notes')}><Input value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('transfers.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
