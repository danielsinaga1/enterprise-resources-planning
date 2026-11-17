/**
 * Reservasi stok untuk satu dokumen (Sales Order / SPK) di satu gudang: per baris tampil sisa, yang sudah
 * direservasi, dan stok tersedia; kuantitas bisa diisi per baris, atau "reservasi semua yang tersedia".
 */
import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { RS_BASE, errorMessage, num, qty, useWarehouseOptions, type SourceDetail, type SourceType } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function ReserveDialog({ sourceType, sourceId, onClose }: { sourceType: SourceType; sourceId: string; onClose: () => void }) {
  const { t } = useTranslation('reservation');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState('');
  const [quantities, setQuantities] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  const { data, isLoading } = useQuery({
    queryKey: ['stock-reservations', 'source', sourceType, sourceId, warehouseId],
    queryFn: async () => (await api.get<SourceDetail>(`${RS_BASE}/sources/${sourceType}/${sourceId}`, { params: { warehouseId: warehouseId || undefined } })).data,
  });
  // Gudang awal: gudang SPK, atau gudang bawaan.
  useEffect(() => {
    if (warehouseId) return;
    const initial = data?.warehouseId || warehouses?.find((w) => w.isDefault)?.id || warehouses?.[0]?.id;
    if (initial) setWarehouseId(initial);
  }, [data?.warehouseId, warehouses, warehouseId]);
  // Isi awal: reservasi yang sudah ada di gudang ini.
  useEffect(() => {
    if (!data || data.warehouseId !== warehouseId) return;
    const next: Record<string, string> = {};
    for (const l of data.lines) {
      const here = l.reservations.find((r) => r.warehouseId === warehouseId);
      next[l.lineId] = here ? String(num(here.quantity)) : '';
    }
    setQuantities(next);
  }, [data, warehouseId]);

  const invalidate = () => {
    queryClient.invalidateQueries({ queryKey: ['stock-reservations'] });
    queryClient.invalidateQueries({ queryKey: ['sales-order'] });
    queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
  };
  const announce = (res: SourceDetail) => {
    const short = res.shortfalls ?? [];
    if (short.length > 0) {
      toast.warning(t('reserve.shortfall', { items: short.map((s) => `${s.itemName} ${qty(s.reserved)}/${qty(s.needed)} ${s.unit}`).join(', ') }), { duration: 10_000 });
    } else {
      toast.success(t('reserve.saved', { count: res.changed ?? 0 }));
    }
  };
  const reserveAll = useMutation({
    mutationFn: async () => (await api.post<SourceDetail>(`${RS_BASE}/sources/${sourceType}/${sourceId}`, { warehouseId })).data,
    onSuccess: (res) => { announce(res); invalidate(); setError(''); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const save = useMutation({
    mutationFn: async () => (await api.post<SourceDetail>(`${RS_BASE}/sources/${sourceType}/${sourceId}`, {
      warehouseId,
      lines: (data?.lines ?? []).filter((l) => quantities[l.lineId] !== undefined && quantities[l.lineId] !== '' || l.reservations.some((r) => r.warehouseId === warehouseId))
        .map((l) => ({ lineId: l.lineId, quantity: Number(quantities[l.lineId] || 0) })),
    })).data,
    onSuccess: (res) => { announce(res); invalidate(); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const releaseAll = useMutation({
    mutationFn: async () => (await api.post(`${RS_BASE}/sources/${sourceType}/${sourceId}/release`, { reason: t('reserve.releaseReason') })).data,
    onSuccess: () => { toast.success(t('reserve.released')); invalidate(); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const busy = reserveAll.isPending || save.isPending || releaseAll.isPending;
  const hasReservations = (data?.lines ?? []).some((l) => l.reservations.length > 0);

  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('reserve.title', { number: data?.number ?? '' })}</DialogTitle>
          <DialogDescription>{t('reserve.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {data && !data.isEnabled && <FormError message={t('reserve.disabled')} />}
          {data && data.isEnabled && !data.reservable && <FormError message={t(`reserve.notReservable.${sourceType}`)} />}
          <Field label={t('reserve.warehouse')} required className="max-w-sm">
            {(control) => (
              <Select value={warehouseId} onValueChange={setWarehouseId}>
                <SelectTrigger {...control}><SelectValue placeholder={t('reserve.warehousePlaceholder')} /></SelectTrigger>
                <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.id} value={w.id}>{w.name}</SelectItem>)}</SelectContent>
              </Select>
            )}
          </Field>
          <ScrollRegion label={t('reserve.tableLabel')} className="border border-border">
            <table className="w-full min-w-[640px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} text-left`}>{t('reserve.cols.item')}</th>
                  <th className={`${th} text-right`}>{t(`reserve.cols.remaining.${sourceType}`)}</th>
                  <th className={`${th} text-right`}>{t('reserve.cols.reserved')}</th>
                  <th className={`${th} text-right`}>{t('reserve.cols.available')}</th>
                  <th className={`${th} w-36 text-right`}>{t('reserve.cols.quantity')}</th>
                </tr>
              </thead>
              <tbody>
                {(data?.lines ?? []).map((l) => {
                  const available = l.availability ? num(l.availability.available) : null;
                  const other = l.reservations.filter((r) => r.warehouseId !== warehouseId);
                  return (
                    <tr key={l.lineId} className="border-t border-border align-top">
                      <td className="px-2 py-1.5">
                        {l.itemName}
                        <span className="block text-xs text-muted-foreground">{l.itemCode}</span>
                        {other.length > 0 && (
                          <span className="block text-xs text-muted-foreground">
                            {t('reserve.otherWarehouses', { list: other.map((r) => `${r.warehouseName} ${qty(r.openQty)}`).join(', ') })}
                          </span>
                        )}
                      </td>
                      <td className="num px-2 py-1.5 text-right">{qty(l.remaining)} {l.unit}</td>
                      <td className="num px-2 py-1.5 text-right">{qty(l.reservedOpen)}</td>
                      <td className={cn('num px-2 py-1.5 text-right', available !== null && available <= 0 && 'text-danger-text')}>
                        {available === null ? '—' : qty(available)}
                        {l.availability && <span className="block text-xs text-muted-foreground">{t('reserve.stockOf', { stock: qty(l.availability.stock) })}</span>}
                      </td>
                      <td className="px-2 py-1.5">
                        <NumberInput aria-label={t('reserve.qtyFor', { name: l.itemName })} min={0} step="any" value={quantities[l.lineId] ?? ''}
                          disabled={!data?.reservable || !data?.isEnabled || num(l.remaining) <= 0}
                          onChange={(e) => setQuantities((q) => ({ ...q, [l.lineId]: e.target.value }))} className="num text-right" />
                      </td>
                    </tr>
                  );
                })}
                {!isLoading && (data?.lines.length ?? 0) === 0 && (
                  <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('reserve.noLines')}</td></tr>
                )}
              </tbody>
            </table>
          </ScrollRegion>
          <p className="text-xs text-muted-foreground">{t('reserve.hint')}</p>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {hasReservations && (
            <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => releaseAll.mutate()} disabled={busy}>{t('reserve.releaseAll')}</Button>
          )}
          <Button variant="outline" onClick={onClose} disabled={busy}>{t('common.cancel')}</Button>
          <Button variant="outline" onClick={() => reserveAll.mutate()} disabled={busy || !warehouseId || !data?.reservable || !data?.isEnabled}>
            {t('reserve.all')}
          </Button>
          <Button onClick={() => save.mutate()} disabled={busy || !warehouseId || !data?.reservable || !data?.isEnabled}>
            {save.isPending ? t('common.saving') : t('common.save')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
