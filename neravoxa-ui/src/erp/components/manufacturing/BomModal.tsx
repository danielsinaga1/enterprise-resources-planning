/**
 * Buat / ubah BOM: produk, versi, kuantitas dasar hasil, bahan (dengan toleransi susut) dan produk samping (dengan
 * nilai NRV per satuan), urutan proses produksi. SPK yang sudah dibuat memakai salinan kebutuhannya sendiri.
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions } from '../toll/common';
import { BOM_BASE, errorMessage, num, unitLabel, useProcessOptions, type BomDetail } from './common';

interface LineForm {
  key: string;
  lineType: 'Input' | 'ByProduct';
  itemId: string;
  quantity: string;
  scrapPct: string;
  unitValue: string;
  notes: string;
}

const newLine = (lineType: 'Input' | 'ByProduct' = 'Input'): LineForm => ({
  key: Math.random().toString(36).slice(2), lineType, itemId: '', quantity: '', scrapPct: '', unitValue: '', notes: '',
});

export default function BomModal({ bom, onClose, onSaved }: { bom: BomDetail | null; onClose: () => void; onSaved: (b: BomDetail) => void }) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions();
  const { data: processes } = useProcessOptions();
  const [f, setF] = useState(() => ({
    itemId: bom?.itemId ?? '',
    version: bom?.version ?? '1',
    name: bom?.name ?? '',
    outputQty: bom ? String(num(bom.outputQty)) : '',
    isActive: bom?.isActive ?? true,
    isDefault: bom?.isDefault ?? false,
    notes: bom?.notes ?? '',
  }));
  const [lines, setLines] = useState<LineForm[]>(() => bom
    ? bom.lines.map((l) => ({
        key: l.id, lineType: l.lineType, itemId: l.itemId, quantity: String(num(l.quantity)),
        scrapPct: num(l.scrapPct) ? String(num(l.scrapPct)) : '', unitValue: l.unitValue != null ? String(num(l.unitValue)) : '', notes: l.notes ?? '',
      }))
    : [newLine('Input')]);
  const [processIds, setProcessIds] = useState<string[]>(() => bom?.processes.map((p) => p.id) ?? []);
  const [error, setError] = useState('');
  const itemOptions = items ?? [];
  const unitOf = (id: string) => itemOptions.find((i) => i.value === id)?.unit ?? '';
  const setLine = (key: string, patch: Partial<LineForm>) => setLines((prev) => prev.map((l) => (l.key === key ? { ...l, ...patch } : l)));

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        ...f,
        outputQty: Number(f.outputQty),
        name: f.name || null,
        notes: f.notes || null,
        processIds,
        lines: lines.map((l) => ({
          lineType: l.lineType,
          itemId: l.itemId,
          quantity: Number(l.quantity),
          scrapPct: l.lineType === 'Input' && l.scrapPct ? Number(l.scrapPct) : 0,
          unitValue: l.lineType === 'ByProduct' ? Number(l.unitValue || 0) : null,
          notes: l.notes || null,
        })),
      };
      return bom ? (await api.put<BomDetail>(`${BOM_BASE}/${bom.id}`, body)).data : (await api.post<BomDetail>(BOM_BASE, body)).data;
    },
    onSuccess: (d) => {
      toast.success(t('bom.saved', { number: d.bomNumber }));
      queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
      onSaved(d);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const valid = !!f.itemId && !!f.version.trim() && Number(f.outputQty) > 0 && lines.some((l) => l.lineType === 'Input')
    && lines.every((l) => l.itemId && Number(l.quantity) > 0 && l.itemId !== f.itemId);
  const productUnit = unitOf(f.itemId);

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{bom ? t('bom.editTitle', { number: bom.bomNumber }) : t('bom.create')}</DialogTitle>
          <DialogDescription>{t('bom.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-4">
            <div className="sm:col-span-2">
              <ComboboxField label={t('bom.product')} required value={f.itemId} options={itemOptions}
                onChange={(v) => setF({ ...f, itemId: v })} placeholder={t('bom.productPlaceholder')} />
            </div>
            <Field label={t('bom.version')} required><Input value={f.version} onChange={(e) => setF({ ...f, version: e.target.value })} /></Field>
            <Field label={unitLabel(t('bom.outputQty', { unit: productUnit }))} required hint={t('bom.outputQtyHint')}>
              <NumberInput min={0} step="any" value={f.outputQty} onChange={(e) => setF({ ...f, outputQty: e.target.value })} />
            </Field>
            <Field label={t('bom.name')} className="sm:col-span-2"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v, isDefault: v && f.isDefault })} />
              <span className="text-sm">{t('bom.active')}</span>
            </label>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.isDefault} disabled={!f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isDefault: v })} />
              <span className="text-sm">{t('bom.default')}</span>
            </label>
          </div>

          <div className="space-y-2">
            <p className="text-sm font-medium">{t('bom.lines')}</p>
            {lines.map((l, idx) => (
              <div key={l.key} className="grid items-end gap-3 rounded-md border border-border p-3 sm:grid-cols-12">
                <Field label={t('bom.lineType')} className="sm:col-span-2">
                  {(control) => (
                    <Select value={l.lineType} onValueChange={(v) => setLine(l.key, { lineType: v as LineForm['lineType'] })}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>
                        <SelectItem value="Input">{t('lineTypes.Input')}</SelectItem>
                        <SelectItem value="ByProduct">{t('lineTypes.ByProduct')}</SelectItem>
                      </SelectContent>
                    </Select>
                  )}
                </Field>
                <div className="sm:col-span-4">
                  <ComboboxField label={t('bom.item')} required value={l.itemId} options={itemOptions.filter((o) => o.value !== f.itemId)}
                    onChange={(v) => setLine(l.key, { itemId: v })} placeholder={t('bom.itemPlaceholder')} />
                </div>
                <Field label={unitLabel(t('bom.quantity', { unit: unitOf(l.itemId) }))} required className="sm:col-span-2">
                  <NumberInput min={0} step="any" value={l.quantity} onChange={(e) => setLine(l.key, { quantity: e.target.value })} />
                </Field>
                {l.lineType === 'Input' ? (
                  <Field label={t('bom.scrapPct')} hint={idx === 0 ? t('bom.scrapHint') : undefined} className="sm:col-span-2">
                    <NumberInput min={0} max={99.99} step="any" value={l.scrapPct} onChange={(e) => setLine(l.key, { scrapPct: e.target.value })} />
                  </Field>
                ) : (
                  <Field label={t('bom.unitValue')} hint={t('bom.unitValueHint')} className="sm:col-span-2">
                    <NumberInput min={0} step="any" value={l.unitValue} onChange={(e) => setLine(l.key, { unitValue: e.target.value })} />
                  </Field>
                )}
                <div className="flex justify-end sm:col-span-2">
                  <Button variant="ghost" size="icon" aria-label={t('bom.removeLine', { n: idx + 1 })} disabled={lines.length <= 1}
                    onClick={() => setLines((prev) => prev.filter((x) => x.key !== l.key))}><Trash2 aria-hidden /></Button>
                </div>
              </div>
            ))}
            <div className="flex flex-wrap gap-2">
              <Button variant="outline" size="sm" onClick={() => setLines((prev) => [...prev, newLine('Input')])}><Plus aria-hidden />{t('bom.addInput')}</Button>
              <Button variant="outline" size="sm" onClick={() => setLines((prev) => [...prev, newLine('ByProduct')])}><Plus aria-hidden />{t('bom.addByProduct')}</Button>
            </div>
          </div>

          {(processes?.length ?? 0) > 0 && (
            <fieldset className="space-y-1.5">
              <legend className="text-sm font-medium">{t('bom.processes')}</legend>
              <p className="text-xs text-muted-foreground">{t('bom.processesHint')}</p>
              <div className="grid gap-1.5 sm:grid-cols-3">
                {(processes ?? []).map((p) => (
                  <label key={p.id} className="flex items-center gap-2 text-sm">
                    <Checkbox checked={processIds.includes(p.id)}
                      onCheckedChange={(on: boolean) => setProcessIds((prev) => (on ? [...prev, p.id] : prev.filter((x) => x !== p.id)))} />
                    {p.name}
                  </label>
                ))}
              </div>
            </fieldset>
          )}

          <Field label={t('common.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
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
