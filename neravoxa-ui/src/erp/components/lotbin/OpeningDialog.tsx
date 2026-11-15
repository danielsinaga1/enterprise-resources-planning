/**
 * Saldo awal Lot & Rak: stok item × gudang per tanggal mulai pencatatan dialokasikan ke rak/lot. Batasnya = stok per
 * tanggal mulai (dari ledger) − saldo awal yang sudah dicatat. Baris saldo awal bisa dibatalkan selama isinya belum
 * terpakai.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Undo2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions, useWarehouseOptions } from '../toll/common';
import LinesEditor, { linesProblem } from './LinesEditor';
import { LB_BASE, errorMessage, lineBody, newLine, num, qty, useBins, useItemLots, type LineForm, type OpeningInfo } from './common';

export default function OpeningDialog({ itemId: presetItem, warehouseId: presetWarehouse, canEdit, onClose }: {
  itemId?: string;
  warehouseId?: string;
  canEdit: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions();
  const { data: warehouses } = useWarehouseOptions();
  const [itemId, setItemId] = useState(presetItem ?? '');
  const [warehouseId, setWarehouseId] = useState(presetWarehouse ?? '');
  const [lines, setLines] = useState<LineForm[]>([]);
  const [error, setError] = useState('');
  const ready = !!itemId && !!warehouseId;
  const key = ['lotbin', 'opening', itemId, warehouseId];
  const query = useQuery({
    queryKey: key,
    queryFn: async () => (await api.get<OpeningInfo>(`${LB_BASE}/opening`, { params: { itemId, warehouseId } })).data,
    enabled: ready,
  });
  const info = query.data;
  const { data: bins } = useBins(ready ? warehouseId : null);
  const { data: lots } = useItemLots(info?.trackLots ? itemId : null);

  const pick = (patch: { itemId?: string; warehouseId?: string }) => {
    if (patch.itemId !== undefined) setItemId(patch.itemId);
    if (patch.warehouseId !== undefined) setWarehouseId(patch.warehouseId);
    setLines([]);
    setError('');
  };
  const applied = (d: OpeningInfo, message: string) => {
    toast.success(message);
    queryClient.setQueryData(key, d);
    queryClient.invalidateQueries({ queryKey: ['lotbin'] });
  };
  const save = useMutation({
    mutationFn: async () => (await api.post<OpeningInfo>(`${LB_BASE}/opening`, {
      itemId, warehouseId, lines: lines.map((l) => lineBody(l, !!info?.trackLots)),
    })).data,
    onSuccess: (d) => {
      applied(d, t('opening.saved'));
      setLines([]);
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const cancelRow = useMutation({
    mutationFn: async (id: string) => (await api.post<OpeningInfo>(`${LB_BASE}/opening/${id}/cancel`)).data,
    onSuccess: (d) => applied(d, t('opening.cancelled')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const rules = info ? { mode: 'in' as const, hasBins: info.hasBins, trackLots: info.trackLots, trackExpiry: info.trackExpiry, max: num(info.available) } : null;
  const problem = rules ? linesProblem(lines, rules) : null;
  const notTracked = !!info && !info.hasBins && !info.trackLots;
  const busy = save.isPending || cancelRow.isPending;

  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('opening.title')}</DialogTitle>
          <DialogDescription>{t('opening.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-2">
            <ComboboxField label={t('opening.item')} required value={itemId} options={items ?? []} disabled={!!presetItem}
              onChange={(v) => pick({ itemId: v })} placeholder={t('opening.itemPlaceholder')} />
            <Field label={t('opening.warehouse')} required>
              {(control) => (
                <Select value={warehouseId} disabled={!!presetWarehouse} onValueChange={(v) => pick({ warehouseId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('opening.warehousePlaceholder')} /></SelectTrigger>
                  <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          </div>

          {query.isLoading && ready && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
          {query.error && <FormError message={errorMessage(query.error, t('common.failed'))} />}
          {info && (
            <>
              <dl className="grid grid-cols-3 gap-3 text-sm">
                <div><dt className="text-xs text-muted-foreground">{t('opening.stockAtStart', { date: formatDate(info.startDate) })}</dt><dd className="num font-medium">{qty(info.stockAtStart)} {info.unit}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('opening.allocated')}</dt><dd className="num">{qty(info.allocated)} {info.unit}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('opening.available')}</dt><dd className="num font-semibold">{qty(info.available)} {info.unit}</dd></div>
              </dl>

              {info.rows.length > 0 && (
                <div className="overflow-x-auto rounded-md border border-border">
                  <table className="w-full text-sm">
                    <tbody>
                      {info.rows.map((r) => (
                        <tr key={r.id} className="border-t border-border first:border-t-0">
                          <td className="px-2 py-1.5">{r.binCode ?? t('lines.noBin')}</td>
                          <td className="px-2 py-1.5">{r.lotNumber ?? '—'}{r.expiryDate ? <span className="text-xs text-muted-foreground"> · {t('lines.expShort', { date: formatDate(r.expiryDate) })}</span> : null}</td>
                          <td className="num px-2 py-1.5 text-right">{qty(r.quantity)} {info.unit}</td>
                          <td className="w-12 px-2 py-1 text-right">
                            {canEdit && (
                              <Button variant="ghost" size="icon" aria-label={t('opening.cancelRow')} disabled={busy} onClick={() => cancelRow.mutate(r.id)}>
                                <Undo2 aria-hidden />
                              </Button>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}

              {notTracked ? <p className="text-sm text-warning-text">{t('opening.notTracked')}</p> : canEdit && num(info.available) > 0 && (
                <>
                  {lines.length === 0 ? (
                    <Button variant="outline" className="self-start" onClick={() => setLines([newLine({
                      binId: bins && bins.length === 1 ? bins[0].id : '', quantity: String(num(info.available)),
                    })])}>{t('opening.addLines')}</Button>
                  ) : (
                    <LinesEditor rules={rules!} lines={lines} onChange={setLines} bins={bins ?? []} lots={lots ?? []} unit={info.unit} />
                  )}
                  {problem && lines.length > 0 && <p className="text-xs text-warning-text">{t(problem)}</p>}
                </>
              )}
              {num(info.available) <= 0 && !notTracked && <p className="text-sm text-muted-foreground">{t('opening.nothingLeft')}</p>}
            </>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={busy}>{t('common.close')}</Button>
          {canEdit && info && lines.length > 0 && (
            <Button onClick={() => save.mutate()} disabled={busy || !!problem}>{save.isPending ? t('common.saving') : t('opening.save')}</Button>
          )}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
