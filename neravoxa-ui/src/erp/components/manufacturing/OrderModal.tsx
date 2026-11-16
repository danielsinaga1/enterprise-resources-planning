/**
 * Buat / ubah SPK. Draft: semua field (kebutuhan dihitung ulang dari BOM); Dirilis/Berjalan: tanggal rencana & catatan.
 * Pratinjau kebutuhan = BOM × rencana ÷ kuantitas dasar (+ susut).
 */
import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import { useInventoryItemOptions, useWarehouseOptions } from '../toll/common';
import { BOM_BASE, SPK_BASE, errorMessage, num, qty, todayIso, unitLabel, useBomOptions, type BomDetail, type OrderDetail } from './common';

interface SalesOrderOption {
  id: string;
  soNumber: string;
  status: string;
  partyName?: string;
  party?: { name?: string };
}

export default function OrderModal({ order, onClose, onSaved }: { order: OrderDetail | null; onClose: () => void; onSaved: (o: OrderDetail) => void }) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const draft = !order || order.status === 'Draft';
  const { data: items } = useInventoryItemOptions();
  const { data: warehouses } = useWarehouseOptions();
  const [f, setF] = useState(() => ({
    date: order?.date ?? todayIso(),
    itemId: order?.itemId ?? '',
    bomId: order?.bomId ?? '',
    plannedQty: order ? String(num(order.plannedQty)) : '',
    warehouseId: order?.warehouseId ?? '',
    plannedStart: order?.plannedStart ?? '',
    plannedEnd: order?.plannedEnd ?? '',
    salesOrderId: order?.salesOrderId ?? '',
    notes: order?.notes ?? '',
  }));
  const [error, setError] = useState('');
  const { data: bomOptions } = useBomOptions(f.itemId || null);
  const { data: salesOrders } = useQuery({
    queryKey: ['manufacturing', 'open-sales-orders'],
    queryFn: async () => {
      const res = await api.get('/sales-orders', { params: { limit: 200 } });
      const all = (res.data.data ?? res.data) as SalesOrderOption[];
      return all.filter((so) => so.status === 'Submitted' || so.status === 'PartiallyDelivered' || so.id === order?.salesOrderId);
    },
    enabled: draft,
  });

  // Produk berganti → BOM default produk itu; gudang default bila kosong.
  useEffect(() => {
    if (!draft || !bomOptions) return;
    if (!bomOptions.some((b) => b.id === f.bomId)) setF((prev) => ({ ...prev, bomId: bomOptions[0]?.id ?? '' }));
  }, [bomOptions, draft, f.bomId]);
  useEffect(() => {
    if (!f.warehouseId && warehouses?.length) {
      setF((prev) => ({ ...prev, warehouseId: (warehouses.find((w) => w.isDefault) ?? warehouses[0])!.value }));
    }
  }, [warehouses, f.warehouseId]);

  const { data: bom } = useQuery({
    queryKey: ['manufacturing', 'bom', f.bomId],
    queryFn: async () => (await api.get<BomDetail>(`${BOM_BASE}/${f.bomId}`)).data,
    enabled: draft && !!f.bomId,
  });
  const preview = useMemo(() => {
    const planned = Number(f.plannedQty);
    if (!bom || !(planned > 0)) return [];
    const factor = planned / num(bom.outputQty);
    return bom.lines.map((l) => ({
      ...l,
      required: l.lineType === 'Input' ? num(l.quantity) * factor * (1 + num(l.scrapPct) / 100) : num(l.quantity) * factor,
    }));
  }, [bom, f.plannedQty]);

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        ...f,
        plannedQty: Number(f.plannedQty),
        bomId: f.bomId || null,
        plannedStart: f.plannedStart || null,
        plannedEnd: f.plannedEnd || null,
        salesOrderId: f.salesOrderId || null,
        notes: f.notes || null,
      };
      return order ? (await api.put<OrderDetail>(`${SPK_BASE}/${order.id}`, body)).data : (await api.post<OrderDetail>(SPK_BASE, body)).data;
    },
    onSuccess: (d) => {
      toast.success(t(order ? 'order.saved' : 'order.created', { number: d.orderNumber }));
      queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
      onSaved(d);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = !!f.date && !!f.itemId && !!f.bomId && Number(f.plannedQty) > 0 && !!f.warehouseId
    && (!f.plannedStart || !f.plannedEnd || f.plannedEnd >= f.plannedStart);
  const unit = items?.find((i) => i.value === f.itemId)?.unit ?? order?.unit ?? '';
  const noBom = draft && !!f.itemId && bomOptions && bomOptions.length === 0;

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{order ? t('order.editTitle', { number: order.orderNumber }) : t('order.create')}</DialogTitle>
          <DialogDescription>{draft ? t('order.dialogDescription') : t('order.dialogDescriptionReleased')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <fieldset className="grid gap-3 sm:grid-cols-3">
            <Field label={t('order.date')} required><DateInput value={f.date} onChange={(v) => setF({ ...f, date: v })} disabled={!draft} /></Field>
            <div className="sm:col-span-2">
              <ComboboxField label={t('order.product')} required value={f.itemId} options={items ?? []} disabled={!draft}
                onChange={(v) => setF({ ...f, itemId: v, bomId: '' })} placeholder={t('bom.productPlaceholder')} />
            </div>
            <Field label={t('order.bom')} required error={noBom ? t('order.noBom') : undefined}>
              {(control) => (
                <Select value={f.bomId} disabled={!draft || !f.itemId} onValueChange={(v) => setF({ ...f, bomId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('order.bomPlaceholder')} /></SelectTrigger>
                  <SelectContent>
                    {(bomOptions ?? (order ? [{ id: order.bomId, version: order.bomVersion, bomNumber: order.bomNumber, isDefault: false, name: null }] : []))
                      .map((b) => (
                        <SelectItem key={b.id} value={b.id}>v{b.version}{b.name ? ` · ${b.name}` : ''}{b.isDefault ? ` (${t('bom.defaultBadge')})` : ''}</SelectItem>
                      ))}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={unitLabel(t('order.plannedQty', { unit }))} required>
              <NumberInput min={0} step="any" value={f.plannedQty} disabled={!draft} onChange={(e) => setF({ ...f, plannedQty: e.target.value })} />
            </Field>
            <Field label={t('order.warehouse')} required hint={t('order.warehouseHint')}>
              {(control) => (
                <Select value={f.warehouseId} disabled={!draft} onValueChange={(v) => setF({ ...f, warehouseId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('order.warehousePlaceholder')} /></SelectTrigger>
                  <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('order.plannedStart')}><DateInput value={f.plannedStart} onChange={(v) => setF({ ...f, plannedStart: v })} /></Field>
            <Field label={t('order.plannedEnd')} error={f.plannedStart && f.plannedEnd && f.plannedEnd < f.plannedStart ? t('order.endBeforeStart') : undefined}>
              <DateInput value={f.plannedEnd} onChange={(v) => setF({ ...f, plannedEnd: v })} />
            </Field>
            <Field label={t('order.salesOrder')} hint={t('order.salesOrderHint')}>
              {(control) => (
                <Select value={f.salesOrderId || NONE_VALUE} disabled={!draft} onValueChange={(v) => setF({ ...f, salesOrderId: v === NONE_VALUE ? '' : v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('order.noSalesOrder')}</SelectItem>
                    {order?.salesOrderId && !(salesOrders ?? []).some((s) => s.id === order.salesOrderId) && (
                      <SelectItem value={order.salesOrderId}>{order.salesOrderNumber ?? order.salesOrderId}</SelectItem>
                    )}
                    {(salesOrders ?? []).map((so) => (
                      <SelectItem key={so.id} value={so.id}>{so.soNumber}{so.party?.name ?? so.partyName ? ` · ${so.party?.name ?? so.partyName}` : ''}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('common.notes')} className="sm:col-span-3"><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          </fieldset>

          {draft && preview.length > 0 && (
            <section>
              <h3 className="mb-1.5 text-sm font-medium">{t('order.preview')}</h3>
              <div className="overflow-x-auto rounded-md border border-border">
                <table className="w-full text-sm">
                  <tbody>
                    {preview.map((l) => (
                      <tr key={l.id} className="border-t border-border first:border-t-0">
                        <td className="px-2 py-1.5 text-xs text-muted-foreground">{t(`lineTypes.${l.lineType}`)}</td>
                        <td className="px-2 py-1.5">{l.itemName} <span className="text-xs text-muted-foreground">{l.itemCode}</span></td>
                        <td className="num px-2 py-1.5 text-right">{qty(l.required)} {l.unit}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </section>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
