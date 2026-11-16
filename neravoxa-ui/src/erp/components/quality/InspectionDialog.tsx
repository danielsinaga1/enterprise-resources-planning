/**
 * Form pemeriksaan satu gerakan masuk (STT / hasil produksi): nilai per parameter dievaluasi langsung terhadap batas
 * spesifikasi; hasil otomatis Lolos/Gagal, bisa ditetapkan Gagal atau Diterima bersyarat dengan catatan.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { CheckCircle2, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import { QC_BASE, RESULT_TONE, errorMessage, num, qty, specLabel, withinSpec, type InspectionDetail, type InspectionForm, type Result } from './common';

type Choice = 'auto' | 'Failed' | 'Conditional';

export default function InspectionDialog({ movementId, onClose, onDone }: { movementId: string; onClose: () => void; onDone: (d: InspectionDetail) => void }) {
  const { t } = useTranslation('quality');
  const queryClient = useQueryClient();
  const { data: f, isLoading, error: loadError } = useQuery({
    queryKey: ['quality', 'form', movementId],
    queryFn: async () => (await api.get<InspectionForm>(`${QC_BASE}/movements/${movementId}/form`)).data,
  });
  const [values, setValues] = useState<Record<string, { numeric: string; pass: '' | 'yes' | 'no'; text: string }>>({});
  const [choice, setChoice] = useState<Choice>('auto');
  const [notes, setNotes] = useState('');
  const [sampleQty, setSampleQty] = useState('');
  const [rejectedQty, setRejectedQty] = useState('');
  const [lotId, setLotId] = useState('');
  const [error, setError] = useState('');
  const params = f?.plan?.params ?? [];
  const get = (id: string) => values[id] ?? { numeric: '', pass: '' as const, text: '' };
  const set = (id: string, patch: Partial<{ numeric: string; pass: '' | 'yes' | 'no'; text: string }>) =>
    setValues((prev) => ({ ...prev, [id]: { ...get(id), ...patch } }));

  const evaluation = useMemo(() => params.map((p) => {
    const v = get(p.id);
    if (p.kind === 'Numeric') return withinSpec(v.numeric, p);
    if (p.kind === 'PassFail') return v.pass === '' ? null : v.pass === 'yes';
    return v.text.trim() ? true : null;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }), [params, values]);
  const missing = params.some((p, i) => p.isRequired && evaluation[i] === null);
  const autoPassed = !evaluation.some((e) => e === false);
  const result: Result = choice === 'auto' ? (autoPassed ? 'Passed' : 'Failed') : choice;
  const quantity = num(f?.quantity);
  const rejected = rejectedQty === '' ? (result === 'Failed' ? quantity : 0) : Number(rejectedQty);
  const accepted = quantity - rejected;
  const overridden = choice !== 'auto';
  const invalid = missing || (overridden && notes.trim().length < 5) || rejected < 0 || accepted < -0.0005
    || (result === 'Passed' && rejected > 0) || (choice === 'Conditional' && autoPassed);

  const save = useMutation({
    mutationFn: async () => (await api.post<InspectionDetail>(`${QC_BASE}/inspections`, {
      stockMovementId: movementId,
      lotId: lotId || null,
      sampleQty: sampleQty ? Number(sampleQty) : null,
      acceptedQty: accepted,
      rejectedQty: rejected,
      result: overridden ? choice : null,
      notes: notes || null,
      values: params.map((p) => {
        const v = get(p.id);
        return {
          paramId: p.id,
          valueNumeric: p.kind === 'Numeric' && v.numeric.trim() !== '' ? Number(v.numeric) : null,
          valuePass: p.kind === 'PassFail' && v.pass !== '' ? v.pass === 'yes' : null,
          valueText: p.kind === 'Text' ? v.text || null : null,
        };
      }),
    })).data,
    onSuccess: (d) => {
      toast.success(t('inspect.saved', { number: d.inspectionNumber, result: t(`results.${d.result}`) }));
      queryClient.invalidateQueries({ queryKey: ['quality'] });
      onDone(d);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{f ? t('inspect.title', { item: f.itemName }) : t('common.loading')}</DialogTitle>
          <DialogDescription>
            {f ? `${t(`stages.${f.stage}`)} · ${f.referenceNumber ?? f.movementNumber}${f.partyName ? ` · ${f.partyName}` : ''} · ${formatDate(f.date)} · ${qty(f.quantity)} ${f.unit}` : ''}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
          {loadError && <FormError message={errorMessage(loadError, t('common.failed'))} />}
          {f && !f.plan && <FormError message={t('inspect.noPlan')} />}
          {f?.inspectionNumber && <FormError message={t('inspect.alreadyInspected', { number: f.inspectionNumber })} />}
          {f?.plan && (
            <>
              {f.plan.sampleNote && <p className="text-sm text-muted-foreground">{t('inspect.sampling')}: {f.plan.sampleNote}</p>}
              <div className="space-y-2">
                {params.map((p, i) => {
                  const v = get(p.id);
                  const ok = evaluation[i];
                  return (
                    <div key={p.id} className="grid items-end gap-3 rounded-md border border-border p-3 sm:grid-cols-6">
                      <div className="sm:col-span-3">
                        <p className="text-sm font-medium">{p.name}{p.isRequired && <span className="text-danger-text"> *</span>}</p>
                        <p className="text-xs text-muted-foreground">
                          {t(`kinds.${p.kind}`)}{p.kind === 'Numeric' && specLabel(p) ? ` · ${t('inspect.spec')}: ${specLabel(p)}` : ''}
                        </p>
                      </div>
                      <div className="sm:col-span-2">
                        {p.kind === 'Numeric' && (
                          <NumberInput step="any" value={v.numeric} aria-label={p.name} onChange={(e) => set(p.id, { numeric: e.target.value })} />
                        )}
                        {p.kind === 'PassFail' && (
                          <div className="flex gap-1" role="radiogroup" aria-label={p.name}>
                            {(['yes', 'no'] as const).map((o) => (
                              <Button key={o} type="button" size="sm" variant={v.pass === o ? 'default' : 'outline'} role="radio" aria-checked={v.pass === o}
                                onClick={() => set(p.id, { pass: o })}>{t(o === 'yes' ? 'inspect.pass' : 'inspect.fail')}</Button>
                            ))}
                          </div>
                        )}
                        {p.kind === 'Text' && <Input value={v.text} aria-label={p.name} onChange={(e) => set(p.id, { text: e.target.value })} />}
                      </div>
                      <div className="flex justify-end">
                        {ok === true && <CheckCircle2 className="size-5 text-success-text" aria-label={t('inspect.inSpec')} />}
                        {ok === false && <XCircle className="size-5 text-danger-text" aria-label={t('inspect.outOfSpec')} />}
                      </div>
                    </div>
                  );
                })}
              </div>

              <div className="flex flex-wrap items-center gap-2 rounded-md border border-border p-3 text-sm">
                <span className="text-muted-foreground">{t('inspect.autoResult')}:</span>
                {missing ? <span className="text-muted-foreground">{t('inspect.incomplete')}</span>
                  : <StatusBadge status={autoPassed ? 'Passed' : 'Failed'} label={t(`results.${autoPassed ? 'Passed' : 'Failed'}`)} tone={autoPassed ? 'success' : 'danger'} />}
                <span className="ml-auto text-muted-foreground">{t('inspect.final')}:</span>
                <StatusBadge status={result} label={t(`results.${result}`)} tone={RESULT_TONE[result]} />
              </div>

              <div className="grid gap-3 sm:grid-cols-3">
                <Field label={t('inspect.decision')}>
                  {(control) => (
                    <Select value={choice} onValueChange={(v) => { setChoice(v as Choice); setRejectedQty(''); }}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>
                        <SelectItem value="auto">{t('inspect.followAuto')}</SelectItem>
                        <SelectItem value="Failed">{t('results.Failed')}</SelectItem>
                        {!autoPassed && <SelectItem value="Conditional">{t('results.Conditional')}</SelectItem>}
                      </SelectContent>
                    </Select>
                  )}
                </Field>
                <Field label={t('inspect.sampleQty', { unit: f.unit })}>
                  <NumberInput min={0} step="any" value={sampleQty} onChange={(e) => setSampleQty(e.target.value)} />
                </Field>
                <Field label={t('inspect.rejectedQty', { unit: f.unit })} hint={t('inspect.acceptedHint', { qty: qty(Math.max(0, accepted)), unit: f.unit })}>
                  <NumberInput min={0} max={quantity} step="any" value={rejectedQty === '' ? String(rejected) : rejectedQty}
                    disabled={result === 'Passed'} onChange={(e) => setRejectedQty(e.target.value)} />
                </Field>
                {f.lots.length > 0 && (
                  <Field label={t('inspect.lot')}>
                    {(control) => (
                      <Select value={lotId || NONE_VALUE} onValueChange={(v) => setLotId(v === NONE_VALUE ? '' : v)}>
                        <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                        <SelectContent>
                          <SelectItem value={NONE_VALUE}>{t('inspect.noLot')}</SelectItem>
                          {f.lots.map((l) => <SelectItem key={l.id} value={l.id}>{l.lotNumber}</SelectItem>)}
                        </SelectContent>
                      </Select>
                    )}
                  </Field>
                )}
                <Field label={t('common.notes')} required={overridden} hint={overridden ? t('inspect.notesRequired') : undefined}
                  className={cn(f.lots.length > 0 ? 'sm:col-span-2' : 'sm:col-span-3')}>
                  <Input value={notes} onChange={(e) => setNotes(e.target.value)} />
                </Field>
              </div>
            </>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f?.plan || !!f?.inspectionNumber || invalid || save.isPending}>
            {save.isPending ? t('common.saving') : t('inspect.save')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
