/** Buat RFQ dari SPP yang disetujui: baris yang masih bersisa (kuantitas = sisa) dikirim ke beberapa pemasok. */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { X } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { RFQ_BASE, errorMessage, num, plusDaysIso, qty, todayIso, type RequisitionDetail, type RfqDetail } from './common';

export default function RfqCreateDialog({ pr, onClose, onCreated }: { pr: RequisitionDetail; onClose: () => void; onCreated: (rfqId: string) => void }) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const open = pr.items.filter((i) => num(i.remainingQty) > 0);
  const [picked, setPicked] = useState<Set<string>>(new Set(open.map((i) => i.id)));
  const [suppliers, setSuppliers] = useState<Array<{ id: string; name: string }>>(() => {
    const seen = new Map<string, string>();
    open.forEach((i) => { if (i.suggestedPartyId && i.suggestedPartyName) seen.set(i.suggestedPartyId, i.suggestedPartyName); });
    return [...seen.entries()].map(([id, name]) => ({ id, name }));
  });
  const [pickerValue, setPickerValue] = useState('');
  const [date, setDate] = useState(todayIso());
  const [dueDate, setDueDate] = useState(plusDaysIso(7));
  const [notes, setNotes] = useState('');
  const [error, setError] = useState('');
  const partyPicker = usePartyPicker({ type: 'Supplier', activeOnly: true });

  const create = useMutation({
    mutationFn: async () => (await api.post<RfqDetail>(RFQ_BASE, {
      requisitionId: pr.id, date, dueDate: dueDate || null, notes: notes || null,
      requisitionItemIds: [...picked], supplierIds: suppliers.map((s) => s.id),
    })).data,
    onSuccess: (r) => {
      toast.success(t('rfqCreate.done', { number: r.rfqNumber }));
      queryClient.invalidateQueries({ queryKey: ['requisition'] });
      onCreated(r.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && !create.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('rfqCreate.title', { number: pr.prNumber })}</DialogTitle>
          <DialogDescription>{t('rfqCreate.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('rfqCreate.date')} required><DateInput value={date} onChange={setDate} /></Field>
            <Field label={t('rfqCreate.dueDate')}><DateInput value={dueDate} onChange={setDueDate} /></Field>
            <Field label={t('common.notes')} className="sm:col-span-2"><Input value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
          </div>
          <div className="space-y-2">
            <ComboboxField label={t('rfqCreate.addSupplier')} {...partyPicker.pickerProps} value={pickerValue}
              onChange={(v) => {
                const opt = partyPicker.options.find((o) => o.value === v);
                if (v && !suppliers.some((s) => s.id === v)) setSuppliers((prev) => [...prev, { id: v, name: opt?.label ?? v }]);
                setPickerValue('');
              }}
              placeholder={t('form.supplierPlaceholder')} />
            <div className="flex flex-wrap gap-1.5">
              {suppliers.map((s) => (
                <span key={s.id} className="inline-flex items-center gap-1 rounded-sm bg-primary-subtle px-2 py-0.5 text-xs text-primary-subtle-foreground">
                  {s.name}
                  <button type="button" aria-label={t('rfqCreate.removeSupplier', { name: s.name })} onClick={() => setSuppliers((prev) => prev.filter((x) => x.id !== s.id))}>
                    <X className="size-3" aria-hidden />
                  </button>
                </span>
              ))}
              {suppliers.length === 0 && <span className="text-xs text-warning-text">{t('rfqCreate.noSuppliers')}</span>}
            </div>
          </div>
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <tbody>
                {open.map((i) => (
                  <tr key={i.id} className="border-t border-border first:border-t-0">
                    <td className="w-9 px-2 py-1.5">
                      <Checkbox aria-label={i.itemName} checked={picked.has(i.id)}
                        onCheckedChange={(on: boolean) => setPicked((prev) => { const next = new Set(prev); if (on) next.add(i.id); else next.delete(i.id); return next; })} />
                    </td>
                    <td className="px-2 py-1.5">{i.itemName}</td>
                    <td className="num px-2 py-1.5 text-right">{qty(i.remainingQty)} {i.unit}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={picked.size === 0 || suppliers.length === 0 || !date || create.isPending}>{t('rfqCreate.submit')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
