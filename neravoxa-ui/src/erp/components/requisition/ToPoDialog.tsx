/** PO langsung dari SPP yang disetujui: satu pemasok, baris terpilih dengan kuantitas ≤ sisa, harga & PPN per baris. */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { PR_BASE, errorMessage, money, num, qty, todayIso, type RequisitionDetail } from './common';

interface LineState {
  on: boolean;
  quantity: string;
  rate: string;
  taxPct: string;
}

export default function ToPoDialog({ pr, onClose }: { pr: RequisitionDetail; onClose: () => void }) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const open = pr.items.filter((i) => num(i.remainingQty) > 0);
  const suggested = open.find((i) => i.suggestedPartyId)?.suggestedPartyId ?? '';
  const [partyId, setPartyId] = useState(suggested);
  const [date, setDate] = useState(todayIso());
  const [expected, setExpected] = useState(pr.neededBy ?? '');
  const [term, setTerm] = useState('');
  const [quoteRef, setQuoteRef] = useState('');
  const [saveAs, setSaveAs] = useState<'draft' | 'submit'>('draft');
  const [lines, setLines] = useState<Record<string, LineState>>(() =>
    Object.fromEntries(open.map((i) => [i.id, { on: true, quantity: String(num(i.remainingQty)), rate: String(num(i.estimatedRate)), taxPct: '' }])));
  const [error, setError] = useState('');
  const partyPicker = usePartyPicker({ type: 'Supplier', selectedId: partyId || null, activeOnly: true });
  const setLine = (id: string, patch: Partial<LineState>) => setLines((prev) => ({ ...prev, [id]: { ...prev[id], ...patch } }));
  const chosen = open.filter((i) => lines[i.id]?.on);
  const total = chosen.reduce((s, i) => s + Number(lines[i.id].quantity || 0) * Number(lines[i.id].rate || 0) * (1 + Number(lines[i.id].taxPct || 0) / 100), 0);

  const create = useMutation({
    mutationFn: async () => (await api.post<{ poNumber: string }>(`${PR_BASE}/${pr.id}/purchase-orders`, {
      partyId, date, expectedDeliveryDate: expected || null, paymentTermDays: term ? Number(term) : null, supplierQuoteRef: quoteRef || null, saveAs,
      lines: chosen.map((i) => ({
        requisitionItemId: i.id,
        quantity: Number(lines[i.id].quantity),
        rate: Number(lines[i.id].rate || 0),
        taxPct: lines[i.id].taxPct ? Number(lines[i.id].taxPct) : 0,
      })),
    })).data,
    onSuccess: (r) => {
      toast.success(t('toPo.done', { number: r.poNumber }));
      queryClient.invalidateQueries({ queryKey: ['requisition'] });
      queryClient.invalidateQueries({ queryKey: ['purchase-orders'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = !!partyId && !!date && chosen.length > 0
    && chosen.every((i) => Number(lines[i.id].quantity) > 0 && Number(lines[i.id].quantity) <= num(i.remainingQty) + 0.0005);

  return (
    <Dialog open onOpenChange={(o) => !o && !create.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('toPo.title', { number: pr.prNumber })}</DialogTitle>
          <DialogDescription>{t('toPo.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-2">
            <div className="sm:col-span-2">
              <ComboboxField label={t('toPo.supplier')} required {...partyPicker.pickerProps} value={partyId} onChange={setPartyId}
                placeholder={t('form.supplierPlaceholder')} />
            </div>
            <Field label={t('toPo.date')} required><DateInput value={date} onChange={setDate} /></Field>
            <Field label={t('toPo.expected')}><DateInput value={expected} onChange={setExpected} /></Field>
            <Field label={t('toPo.term')}><NumberInput min={0} max={365} step={1} value={term} onChange={(e) => setTerm(e.target.value)} /></Field>
            <Field label={t('toPo.quoteRef')}><Input value={quoteRef} onChange={(e) => setQuoteRef(e.target.value)} /></Field>
            <Field label={t('toPo.saveAs')} hint={t('toPo.saveAsHint')} className="sm:col-span-2">
              {(control) => (
                <Select value={saveAs} onValueChange={(v) => setSaveAs((v ?? saveAs) as 'draft' | 'submit')}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="draft">{t('toPo.asDraft')}</SelectItem>
                    <SelectItem value="submit">{t('toPo.asSubmit')}</SelectItem>
                  </SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <thead className="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th className="w-9 px-2 py-1.5" />
                  <th className="px-2 py-1.5 text-left">{t('form.item')}</th>
                  <th className="px-2 py-1.5 text-right">{t('detail.remaining')}</th>
                  <th className="w-28 px-2 py-1.5 text-right">{t('toPo.qty')}</th>
                  <th className="w-36 px-2 py-1.5 text-right">{t('toPo.rate')}</th>
                  <th className="w-20 px-2 py-1.5 text-right">{t('toPo.tax')}</th>
                </tr>
              </thead>
              <tbody>
                {open.map((i) => (
                  <tr key={i.id} className="border-t border-border">
                    <td className="px-2 py-1.5"><Checkbox aria-label={i.itemName} checked={!!lines[i.id]?.on} onCheckedChange={(on: boolean) => setLine(i.id, { on })} /></td>
                    <td className="px-2 py-1.5">{i.itemName}<span className="block text-xs text-muted-foreground">{i.unit}</span></td>
                    <td className="num px-2 py-1.5 text-right">{qty(i.remainingQty)}</td>
                    <td className="px-2 py-1"><NumberInput aria-label={t('toPo.qty')} min={0} step="any" value={lines[i.id].quantity} onChange={(e) => setLine(i.id, { quantity: e.target.value })} /></td>
                    <td className="px-2 py-1"><NumberInput aria-label={t('toPo.rate')} min={0} step="any" value={lines[i.id].rate} onChange={(e) => setLine(i.id, { rate: e.target.value })} /></td>
                    <td className="px-2 py-1"><NumberInput aria-label={t('toPo.tax')} min={0} max={100} step="any" value={lines[i.id].taxPct} onChange={(e) => setLine(i.id, { taxPct: e.target.value })} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="text-right text-sm">{t('toPo.total')}: <span className="num font-semibold">{money(total)}</span></p>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={!valid || create.isPending}>{t('toPo.submit')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
