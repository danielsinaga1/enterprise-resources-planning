/**
 * Buat / ubah SPP (Draft): kebutuhan, gudang tujuan, dan baris barang/jasa (item persediaan atau teks bebas) dengan
 * perkiraan harga dan pemasok usulan. Bisa langsung diajukan.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Send, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { usePartyPicker } from '@/hooks/usePartyPicker';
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
import { PR_BASE, errorMessage, money, num, todayIso, type RequisitionDetail } from './common';

interface LineForm {
  key: string;
  inventoryItemId: string;
  itemName: string;
  quantity: string;
  unit: string;
  estimatedRate: string;
  suggestedPartyId: string;
  notes: string;
}

const newLine = (): LineForm => ({
  key: Math.random().toString(36).slice(2),
  inventoryItemId: '',
  itemName: '',
  quantity: '',
  unit: '',
  estimatedRate: '',
  suggestedPartyId: '',
  notes: '',
});

export default function RequisitionModal({ pr, onClose, onSaved }: {
  pr: RequisitionDetail | null;
  onClose: () => void;
  onSaved: (pr: RequisitionDetail) => void;
}) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const { data: itemOptions } = useInventoryItemOptions();
  const { data: warehouses } = useWarehouseOptions();
  const [f, setF] = useState(() => ({
    date: pr?.date ?? todayIso(),
    department: pr?.department ?? '',
    neededBy: pr?.neededBy ?? '',
    warehouseId: pr?.warehouseId ?? '',
    purpose: pr?.purpose ?? '',
    notes: pr?.notes ?? '',
  }));
  const [lines, setLines] = useState<LineForm[]>(() =>
    pr ? pr.items.map((i) => ({
      key: i.id,
      inventoryItemId: i.inventoryItemId ?? '',
      itemName: i.itemName,
      quantity: String(num(i.quantity)),
      unit: i.unit,
      estimatedRate: String(num(i.estimatedRate)),
      suggestedPartyId: i.suggestedPartyId ?? '',
      notes: i.notes ?? '',
    })) : [newLine()]);
  const [error, setError] = useState('');
  const set = <K extends keyof typeof f>(k: K, v: (typeof f)[K]) => setF((prev) => ({ ...prev, [k]: v }));
  const setLine = (key: string, patch: Partial<LineForm>) => setLines((prev) => prev.map((l) => (l.key === key ? { ...l, ...patch } : l)));
  const total = useMemo(() => lines.reduce((s, l) => s + Number(l.quantity || 0) * Number(l.estimatedRate || 0), 0), [lines]);

  const save = useMutation({
    mutationFn: async (submit: boolean) => {
      const body = {
        ...f,
        neededBy: f.neededBy || null,
        warehouseId: f.warehouseId || null,
        items: lines.map((l) => ({
          inventoryItemId: l.inventoryItemId || null,
          itemName: l.itemName || null,
          quantity: Number(l.quantity),
          unit: l.unit || null,
          estimatedRate: l.estimatedRate ? Number(l.estimatedRate) : 0,
          suggestedPartyId: l.suggestedPartyId || null,
          notes: l.notes || null,
        })),
      };
      if (pr) {
        const saved = (await api.put<RequisitionDetail>(`${PR_BASE}/${pr.id}`, body)).data;
        return submit ? (await api.post<RequisitionDetail>(`${PR_BASE}/${pr.id}/submit`)).data : saved;
      }
      return (await api.post<RequisitionDetail>(PR_BASE, body, { params: { submit } })).data;
    },
    onSuccess: (d, submit) => {
      toast.success(t(submit ? 'form.submitted' : 'form.saved', { number: d.prNumber }));
      queryClient.invalidateQueries({ queryKey: ['requisition'] });
      onSaved(d);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const valid = !!f.date && lines.length > 0
    && lines.every((l) => (l.inventoryItemId || l.itemName.trim()) && Number(l.quantity) > 0 && (l.inventoryItemId || l.unit.trim()));

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{pr ? t('form.titleEdit', { number: pr.prNumber }) : t('form.titleCreate')}</DialogTitle>
          <DialogDescription>{t('form.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-3">
            <Field label={t('form.date')} required><DateInput value={f.date} onChange={(v) => set('date', v)} /></Field>
            <Field label={t('form.neededBy')}><DateInput value={f.neededBy} onChange={(v) => set('neededBy', v)} /></Field>
            <Field label={t('form.department')}><Input value={f.department} onChange={(e) => set('department', e.target.value)} /></Field>
            <Field label={t('form.warehouse')}>
              {(control) => (
                <Select value={f.warehouseId || NONE_VALUE} onValueChange={(v) => set('warehouseId', !v || v === NONE_VALUE ? '' : v)}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('form.noWarehouse')}</SelectItem>
                    {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('form.purpose')} className="sm:col-span-2"><Input value={f.purpose} onChange={(e) => set('purpose', e.target.value)} /></Field>
          </div>

          <div className="space-y-3">
            <p className="text-sm font-medium">{t('form.lines')}</p>
            {lines.map((l, idx) => (
              <LineEditor key={l.key} index={idx} line={l} itemOptions={itemOptions ?? []} onChange={(patch) => setLine(l.key, patch)}
                onRemove={lines.length > 1 ? () => setLines((prev) => prev.filter((x) => x.key !== l.key)) : undefined} />
            ))}
            <div className="flex flex-wrap items-center justify-between gap-2">
              <Button variant="outline" size="sm" onClick={() => setLines((prev) => [...prev, newLine()])}><Plus aria-hidden />{t('form.addLine')}</Button>
              <p className="text-sm">{t('form.total')}: <span className="num font-semibold">{money(total)}</span></p>
            </div>
          </div>
          <Field label={t('common.notes')}><Input value={f.notes} onChange={(e) => set('notes', e.target.value)} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button variant="outline" onClick={() => save.mutate(false)} disabled={!valid || save.isPending}>{t('form.saveDraft')}</Button>
          <Button onClick={() => save.mutate(true)} disabled={!valid || save.isPending}><Send aria-hidden />{t('form.saveSubmit')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function LineEditor({ index, line, itemOptions, onChange, onRemove }: {
  index: number;
  line: LineForm;
  itemOptions: Array<{ value: string; label: string; name: string; unit: string }>;
  onChange: (patch: Partial<LineForm>) => void;
  onRemove?: () => void;
}) {
  const { t } = useTranslation('requisition');
  const partyPicker = usePartyPicker({ type: 'Supplier', selectedId: line.suggestedPartyId || null, activeOnly: true });
  return (
    <div className="rounded-md border border-border p-3">
      <div className="mb-2 flex items-center justify-between">
        <span className="text-xs font-medium text-muted-foreground">{t('form.line', { n: index + 1 })}</span>
        {onRemove && (
          <Button variant="ghost" size="icon" aria-label={t('form.removeLine', { n: index + 1 })} onClick={onRemove}><Trash2 aria-hidden /></Button>
        )}
      </div>
      <div className="grid gap-3 sm:grid-cols-6">
        <div className="sm:col-span-3">
          <ComboboxField label={t('form.item')} value={line.inventoryItemId || NONE_VALUE}
            options={[{ value: NONE_VALUE, label: t('form.freeText') }, ...itemOptions]}
            onChange={(v) => {
              const opt = itemOptions.find((o) => o.value === v);
              onChange({ inventoryItemId: opt ? v : '', itemName: opt ? opt.name : line.itemName, unit: opt ? opt.unit : line.unit });
            }}
            placeholder={t('form.itemPlaceholder')} />
        </div>
        <Field label={t('form.itemName')} className="sm:col-span-3" required={!line.inventoryItemId}>
          <Input value={line.itemName} onChange={(e) => onChange({ itemName: e.target.value })} />
        </Field>
        <Field label={t('form.quantity')} required><NumberInput min={0} step="any" value={line.quantity} onChange={(e) => onChange({ quantity: e.target.value })} /></Field>
        <Field label={t('form.unit')} required={!line.inventoryItemId}><Input value={line.unit} onChange={(e) => onChange({ unit: e.target.value })} /></Field>
        <Field label={t('form.estimatedRate')}><NumberInput min={0} step="any" value={line.estimatedRate} onChange={(e) => onChange({ estimatedRate: e.target.value })} /></Field>
        <div className="sm:col-span-3">
          <ComboboxField label={t('form.suggestedSupplier')} {...partyPicker.pickerProps} value={line.suggestedPartyId}
            onChange={(v) => onChange({ suggestedPartyId: v })} placeholder={t('form.supplierPlaceholder')} />
        </div>
        <Field label={t('form.lineNotes')} className="sm:col-span-6"><Input value={line.notes} onChange={(e) => onChange({ notes: e.target.value })} /></Field>
      </div>
    </div>
  );
}
