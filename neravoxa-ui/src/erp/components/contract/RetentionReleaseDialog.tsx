/**
 * Lepas retensi subkontrak (sebagian/seluruhnya): membuat invoice pembelian Hutang Retensi (D) / Hutang Usaha (K).
 * Butuh kapabilitas purchase.contract_manage; nilai tidak boleh melebihi saldo retensi.
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatRupiah } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { KTR_BASE, KTR_KEY, errorMessage, n, todayIso, type ContractDetail } from './common';

const toNum = (v: string) => Number(v.replace(',', '.'));

export default function RetentionReleaseDialog({ contract: c, onClose }: { contract: ContractDetail; onClose: () => void }) {
  const { t } = useTranslation('contract');
  const queryClient = useQueryClient();
  const balance = n(c.totals.retentionBalance);
  const [f, setF] = useState({ releaseDate: todayIso(), amount: String(balance), notes: '' });
  const [error, setError] = useState('');
  const amount = toNum(f.amount || '0');
  const over = amount > balance + 0.005;
  const save = useMutation({
    mutationFn: async () => (await api.post<{ invoiceNumber: string }>(`${KTR_BASE}/${c.id}/retention-releases`, {
      releaseDate: f.releaseDate, amount, notes: f.notes.trim() || null,
    })).data,
    onSuccess: (d) => {
      toast.success(t('retention.toastReleased', { amount: formatRupiah(amount), invoice: d.invoiceNumber }));
      queryClient.invalidateQueries({ queryKey: [KTR_KEY] });
      queryClient.invalidateQueries({ queryKey: ['purchase-invoices'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = !!f.releaseDate && amount > 0 && !over;
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('retention.dialogTitle', { number: c.contractNumber })}</DialogTitle>
          <DialogDescription>{t('retention.dialogDescription', { balance: formatRupiah(balance), supplier: c.partyName })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('retention.date')} required><DateInput value={f.releaseDate} onChange={(v) => setF({ ...f, releaseDate: v })} /></Field>
            <Field label={t('retention.amount')} required error={over ? t('retention.overBalance', { balance: formatRupiah(balance) }) : undefined}>
              <NumberInput min={0} max={balance} step="any" className="num" value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} />
            </Field>
          </div>
          <Field label={t('retention.notes')} hint={t('retention.notesHint')}>
            <Input value={f.notes} maxLength={500} onChange={(e) => setF({ ...f, notes: e.target.value })} />
          </Field>
          <p className="text-xs text-muted-foreground">{t('retention.journalNote', { account: c.retentionAccountNumber ? `${c.retentionAccountNumber} · ${c.retentionAccountName}` : t('detail.defaultAccount') })}</p>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>
            {save.isPending ? t('common.saving') : t('retention.release')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
