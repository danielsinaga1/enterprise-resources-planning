/** Rekening bank satu pihak: daftar, tambah/ubah, jadikan utama, hapus. Rekening utama dipakai usulan pembayaran. */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Star, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { PR_BASE, errorMessage, type PartyBank } from './common';

const empty = { id: '', bankName: '', bankCode: '', accountNumber: '', accountName: '' };

export default function PartyBankDialog({ partyId, partyName, onClose }: { partyId: string; partyName: string; onClose: () => void }) {
  const { t } = useTranslation('paymentrun');
  const queryClient = useQueryClient();
  const { data: banks } = useQuery({
    queryKey: ['payment-runs', 'banks', partyId],
    queryFn: async () => (await api.get<PartyBank[]>(`${PR_BASE}/party-banks/${partyId}`)).data,
  });
  const [f, setF] = useState({ ...empty, accountName: partyName });
  const [error, setError] = useState('');
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['payment-runs'] });
  const save = useMutation({
    mutationFn: (body: Record<string, unknown>) => api.put(`${PR_BASE}/party-banks/${partyId}`, body),
    onSuccess: () => { toast.success(t('bank.saved')); setF({ ...empty, accountName: partyName }); setError(''); refresh(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: (id: string) => api.delete(`${PR_BASE}/party-banks/${partyId}/${id}`),
    onSuccess: () => { toast.success(t('bank.deleted')); refresh(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('bank.title', { name: partyName })}</DialogTitle>
          <DialogDescription>{t('bank.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <ul className="divide-y divide-border rounded-md border border-border">
            {(banks ?? []).map((b) => (
              <li key={b.id} className="flex items-center justify-between gap-2 px-3 py-2 text-sm">
                <button type="button" className="min-w-0 text-left" onClick={() => setF({ id: b.id, bankName: b.bankName, bankCode: b.bankCode ?? '', accountNumber: b.accountNumber, accountName: b.accountName })}>
                  <span className="font-medium">{b.bankName}</span> <span className="font-mono">{b.accountNumber}</span>
                  <span className="block text-xs text-muted-foreground">{b.accountName}{b.isDefault ? ` · ${t('bank.default')}` : ''}</span>
                </button>
                <span className="flex shrink-0 gap-1">
                  {!b.isDefault && (
                    <Button variant="ghost" size="icon" aria-label={t('bank.makeDefault', { number: b.accountNumber })}
                      onClick={() => save.mutate({ ...b, isDefault: true })}><Star aria-hidden /></Button>
                  )}
                  <Button variant="ghost" size="icon" aria-label={t('bank.remove', { number: b.accountNumber })} onClick={() => remove.mutate(b.id)}><Trash2 aria-hidden /></Button>
                </span>
              </li>
            ))}
            {(banks?.length ?? 0) === 0 && <li className="px-3 py-4 text-center text-sm text-muted-foreground">{t('bank.empty')}</li>}
          </ul>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('bank.bankName')} required className="sm:col-span-2"><Input value={f.bankName} onChange={(e) => setF({ ...f, bankName: e.target.value })} placeholder="BCA" /></Field>
            <Field label={t('bank.bankCode')}><Input value={f.bankCode} onChange={(e) => setF({ ...f, bankCode: e.target.value })} placeholder="014" /></Field>
            <Field label={t('bank.accountNumber')} required className="sm:col-span-2"><Input inputMode="numeric" value={f.accountNumber} onChange={(e) => setF({ ...f, accountNumber: e.target.value })} /></Field>
            <Field label={t('bank.accountName')} required className="sm:col-span-3"><Input value={f.accountName} onChange={(e) => setF({ ...f, accountName: e.target.value })} /></Field>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
          <Button onClick={() => save.mutate({ ...f, id: f.id || null })} disabled={!f.bankName.trim() || !f.accountNumber.trim() || !f.accountName.trim() || save.isPending}>
            {f.id ? t('bank.update') : t('bank.add')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
