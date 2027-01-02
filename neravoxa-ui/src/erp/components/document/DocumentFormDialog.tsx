/**
 * Form dokumen terkendali: nomor (opsional, otomatis bila kosong), judul, jenis, pemilik, bagian, skema revisi, interval
 * tinjauan berkala, dan keterangan. Dokumen baru langsung punya revisi pertama berstatus Draft.
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field } from '@/components/shared';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { DOC_BASE, DOC_CLASSES, DOC_KEY, errorMessage, useReviewerOptions, type DocClass, type DocumentDetail } from './common';

const SELF = '__self__';

export default function DocumentFormDialog({ document: d, onClose, onSaved }: {
  document: DocumentDetail | null;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const { t } = useTranslation('document');
  const queryClient = useQueryClient();
  const { data: users } = useReviewerOptions();
  const [f, setF] = useState({
    docNumber: '',
    title: d?.title ?? '',
    docClass: (d?.docClass ?? 'SOP') as DocClass,
    ownerUserId: d?.ownerUserId ?? '',
    department: d?.department ?? '',
    revisionScheme: (d?.revisionScheme ?? 'Letter') as 'Letter' | 'Number',
    reviewIntervalMonths: d ? (d.reviewIntervalMonths != null ? String(d.reviewIntervalMonths) : '') : '12',
    description: d?.description ?? '',
  });
  const [error, setError] = useState('');
  const set = (patch: Partial<typeof f>) => setF((prev) => ({ ...prev, ...patch }));
  const save = useMutation({
    mutationFn: async () => {
      const body = {
        ...(d ? {} : { docNumber: f.docNumber.trim() || null, revisionScheme: f.revisionScheme }),
        title: f.title.trim(),
        docClass: f.docClass,
        ownerUserId: f.ownerUserId || null,
        department: f.department.trim() || null,
        reviewIntervalMonths: f.reviewIntervalMonths.trim() === '' ? null : Number(f.reviewIntervalMonths),
        description: f.description.trim() || null,
      };
      return (d ? await api.put<DocumentDetail>(`${DOC_BASE}/${d.id}`, body) : await api.post<DocumentDetail>(DOC_BASE, body)).data;
    },
    onSuccess: (res) => {
      toast.success(d ? t('form.updated') : t('form.created', { number: res.docNumber }));
      queryClient.invalidateQueries({ queryKey: [DOC_KEY] });
      onSaved(res.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const iv = f.reviewIntervalMonths.trim() === '' ? null : Number(f.reviewIntervalMonths);
  const valid = f.title.trim() !== '' && (iv == null || (Number.isInteger(iv) && iv >= 1 && iv <= 120));

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{d ? t('form.editTitle', { number: d.docNumber }) : t('form.createTitle')}</DialogTitle>
          <DialogDescription>{t('form.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3 [&>*]:min-w-0">
          {!d && (
            <Field label={t('form.docNumber')} hint={t('form.docNumberHint')}>
              <Input value={f.docNumber} maxLength={60} onChange={(e) => set({ docNumber: e.target.value })} placeholder={t('form.docNumberPlaceholder')} />
            </Field>
          )}
          <Field label={t('form.title')} required>
            <Input value={f.title} maxLength={200} onChange={(e) => set({ title: e.target.value })} placeholder={t('form.titlePlaceholder')} />
          </Field>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('form.docClass')}>
              {(control) => (
                <Select value={f.docClass} onValueChange={(v) => set({ docClass: v as DocClass })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{DOC_CLASSES.map((c) => <SelectItem key={c} value={c}>{t(`class.${c}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('form.department')}>
              <Input value={f.department} maxLength={100} onChange={(e) => set({ department: e.target.value })} placeholder={t('form.departmentPlaceholder')} />
            </Field>
            <ComboboxField label={t('form.owner')} value={f.ownerUserId || SELF} placeholder={t('form.ownerSelf')}
              options={[{ value: SELF, label: d ? (d.ownerName ?? t('form.ownerSelf')) : t('form.ownerSelf') },
                ...(users ?? []).filter((u) => u.id !== d?.ownerUserId).map((u) => ({ value: u.id, label: `${u.name} (${u.username})` }))]}
              onChange={(v) => set({ ownerUserId: v === SELF ? '' : v })} />
            <Field label={t('form.reviewInterval')} hint={t('form.reviewIntervalHint')}>
              <NumberInput min={1} max={120} step={1} value={f.reviewIntervalMonths} onChange={(e) => set({ reviewIntervalMonths: e.target.value })} placeholder="—" />
            </Field>
          </div>
          {!d && (
            <fieldset className="min-w-0">
              <legend className="mb-1.5 text-sm font-medium">{t('form.scheme')}</legend>
              <div role="radiogroup" aria-label={t('form.scheme')} className="grid gap-2 sm:grid-cols-2">
                {(['Letter', 'Number'] as const).map((s) => (
                  <label key={s} className={`flex cursor-pointer items-center gap-2 rounded-md border p-2.5 text-sm ${f.revisionScheme === s ? 'border-primary bg-primary-subtle/40' : 'border-border'}`}>
                    <input type="radio" name="doc-scheme" value={s} checked={f.revisionScheme === s} onChange={() => set({ revisionScheme: s })} className="accent-primary" />
                    {t(`form.schemes.${s}`)}
                  </label>
                ))}
              </div>
            </fieldset>
          )}
          <Field label={t('form.notes')}>
            <Textarea rows={2} value={f.description} maxLength={2000} onChange={(e) => set({ description: e.target.value })} />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>
            {save.isPending ? t('common.saving') : d ? t('common.save') : t('form.create')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
