/**
 * Editor WBS & anggaran: aktivitas (kode, nama, rencana mulai/selesai) dengan anggaran biaya per kategori. Aktivitas yang
 * sudah punya realisasi, biaya terikat, atau termin tidak bisa dihapus (diperiksa ulang server).
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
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
import { CATEGORIES, PRJ_BASE, PRJ_KEY, errorMessage, n, projectKey, type Category, type ProjectDetail } from './common';

interface ActForm {
  key: string;
  id?: string;
  code: string;
  name: string;
  plannedStart: string;
  plannedEnd: string;
  budget: Record<Category, string>;
  locked: boolean;
}

const key = () => crypto.randomUUID();
const toNum = (v: string) => Number(v.replace(',', '.'));
const emptyBudget = (): Record<Category, string> => Object.fromEntries(CATEGORIES.map((c) => [c, ''])) as Record<Category, string>;

export default function PlanEditorDialog({ project, onClose }: { project: ProjectDetail; onClose: () => void }) {
  const { t } = useTranslation('project');
  const queryClient = useQueryClient();
  const usedActivities = new Set([
    ...project.milestones.map((m) => m.activityId).filter(Boolean),
    ...project.contracts.map((c) => c.activityId).filter(Boolean),
  ] as string[]);
  const [acts, setActs] = useState<ActForm[]>(() => (project.activities.length > 0
    ? project.activities.map((a) => ({
      key: key(), id: a.id, code: a.code, name: a.name, plannedStart: a.plannedStart ?? '', plannedEnd: a.plannedEnd ?? '',
      budget: Object.fromEntries(CATEGORIES.map((c) => [c, n(a.budget[c]) > 0 ? String(n(a.budget[c])) : ''])) as Record<Category, string>,
      locked: n(a.actualTotal) !== 0 || n(a.committed) > 0 || usedActivities.has(a.id),
    }))
    : [{ key: key(), code: '1', name: '', plannedStart: project.startDate, plannedEnd: project.endDate, budget: emptyBudget(), locked: false }]));
  const [error, setError] = useState('');
  const setAct = (k: string, patch: Partial<ActForm>) => setActs((prev) => prev.map((a) => (a.key === k ? { ...a, ...patch } : a)));
  const total = (a: ActForm) => CATEGORIES.reduce((s, c) => s + (a.budget[c].trim() === '' ? 0 : toNum(a.budget[c]) || 0), 0);
  const grand = acts.reduce((s, a) => s + total(a), 0);

  const save = useMutation({
    mutationFn: async () => (await api.put<ProjectDetail>(`${PRJ_BASE}/${project.id}/plan`, {
      activities: acts.map((a) => ({
        ...(a.id ? { id: a.id } : {}),
        code: a.code.trim(),
        name: a.name.trim(),
        plannedStart: a.plannedStart || null,
        plannedEnd: a.plannedEnd || null,
        budget: Object.fromEntries(CATEGORIES.filter((c) => a.budget[c].trim() !== '').map((c) => [c, toNum(a.budget[c])])),
      })),
    })).data,
    onSuccess: (d) => {
      toast.success(t('plan.saved'));
      queryClient.setQueryData(projectKey(project.id), (old: ProjectDetail | undefined) => (old ? { ...old, ...d } : d));
      queryClient.invalidateQueries({ queryKey: [PRJ_KEY] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const codes = acts.map((a) => a.code.trim().toLowerCase());
  const valid = acts.length > 0 && acts.every((a) => a.code.trim() && a.name.trim() && CATEGORIES.every((c) => !(toNum(a.budget[c] || '0') < 0)))
    && new Set(codes).size === codes.length;

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('plan.editTitle', { number: project.projectNumber })}</DialogTitle>
          <DialogDescription>{t('plan.editDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3 [&>*]:min-w-0">
          {acts.map((a, idx) => {
            const no = idx + 1;
            const dup = a.code.trim() !== '' && codes.indexOf(a.code.trim().toLowerCase()) !== idx;
            // Label terlihat pendek; nomor aktivitas hanya untuk pembaca layar agar nama kontrol tetap unik.
            const lbl = (visible: string) => <>{visible}<span className="sr-only"> {t('plan.activityN', { n: no })}</span></>;
            return (
              <section key={a.key} aria-label={t('plan.activityN', { n: no })} className="min-w-0 space-y-2 rounded-md border border-border p-3">
                <div className="grid min-w-0 grid-cols-[6rem_minmax(0,1fr)_auto] items-end gap-2 sm:grid-cols-[6rem_minmax(0,1fr)_9.5rem_9.5rem_auto]">
                  <Field label={lbl(t('plan.codeShort'))} required error={dup ? t('plan.duplicateCode') : undefined}>
                    <Input value={a.code} maxLength={30} onChange={(e) => setAct(a.key, { code: e.target.value })} />
                  </Field>
                  <Field label={lbl(t('plan.nameShort'))} required>
                    <Input value={a.name} maxLength={200} onChange={(e) => setAct(a.key, { name: e.target.value })} placeholder={t('plan.namePlaceholder')} />
                  </Field>
                  <Button variant="ghost" size="icon" className="max-sm:size-11 sm:order-last" disabled={acts.length === 1 || a.locked}
                    title={a.locked ? t('plan.lockedHint') : undefined} aria-label={t('plan.remove', { n: no })}
                    onClick={() => setActs((prev) => prev.filter((x) => x.key !== a.key))}>
                    <Trash2 aria-hidden />
                  </Button>
                  <Field label={lbl(t('plan.startShort'))} className="col-span-3 sm:col-span-1">
                    <DateInput value={a.plannedStart} onChange={(v) => setAct(a.key, { plannedStart: v })} />
                  </Field>
                  <Field label={lbl(t('plan.endShort'))} className="col-span-3 sm:col-span-1"
                    error={a.plannedStart && a.plannedEnd && a.plannedEnd < a.plannedStart ? t('plan.endBeforeStart') : undefined}>
                    <DateInput value={a.plannedEnd} onChange={(v) => setAct(a.key, { plannedEnd: v })} />
                  </Field>
                </div>
                <div className="grid min-w-0 grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-7">
                  {CATEGORIES.map((c) => (
                    <Field key={c} label={lbl(t(`category.${c}`))}>
                      <NumberInput min={0} step="any" className="num text-right" value={a.budget[c]} placeholder="0"
                        onChange={(e) => setAct(a.key, { budget: { ...a.budget, [c]: e.target.value } })} />
                    </Field>
                  ))}
                  <div className="col-span-2 flex flex-col justify-end text-right sm:col-span-3 lg:col-span-1">
                    <span className="text-xs text-muted-foreground">{t('plan.activityTotal')}</span>
                    <span className="num text-sm font-semibold">{formatRupiah(total(a))}</span>
                  </div>
                </div>
              </section>
            );
          })}
          <div className="flex flex-wrap items-center justify-between gap-2">
            <Button variant="outline" size="sm" onClick={() => setActs((prev) => [...prev, {
              key: key(), code: String(prev.length + 1), name: '', plannedStart: '', plannedEnd: '', budget: emptyBudget(), locked: false,
            }])}>
              <Plus aria-hidden />{t('plan.add')}
            </Button>
            <p className="text-sm">
              <span className="text-muted-foreground">{t('plan.grandTotal')} </span>
              <span className="num font-semibold">{formatRupiah(grand)}</span>
              {n(project.contractValue) > 0 && (
                <span className="block text-xs text-muted-foreground">
                  {t('plan.vsContract', { value: formatRupiah(project.contractValue), margin: formatRupiah(n(project.contractValue) - grand) })}
                </span>
              )}
            </p>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>
            {save.isPending ? t('common.saving') : t('plan.save')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
