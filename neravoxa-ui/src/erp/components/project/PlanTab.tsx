/**
 * Rencana & anggaran: WBS dengan rencana tanggal, anggaran, realisasi, terikat, sisa, dan progres fisik (bisa diisi saat
 * proyek aktif). Tombol "Ubah rencana & anggaran" membuka editor WBS.
 */
import { useEffect, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Pencil } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { Field, StatusBadge } from '@/components/shared';
import { ScrollRegion } from '@/components/sales/dialog-parts-b';
import PlanEditorDialog from './PlanEditorDialog';
import { PRJ_BASE, PRJ_KEY, errorMessage, n, projectKey, type ProjectDetail } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function PlanTab({ project: p, canEdit }: { project: ProjectDetail; canEdit: boolean }) {
  const { t } = useTranslation('project');
  const queryClient = useQueryClient();
  const [editing, setEditing] = useState(false);
  const initial = () => Object.fromEntries(p.activities.map((a) => [a.id, String(n(a.progressPct))]));
  const [progress, setProgress] = useState<Record<string, string>>(initial);
  useEffect(() => { setProgress(initial()); }, [p.activities]); // eslint-disable-line react-hooks/exhaustive-deps
  const active = p.status === 'Active';
  const editablePlan = canEdit && !['Closed', 'Cancelled'].includes(p.status);
  const changed = p.activities.filter((a) => (progress[a.id] ?? '') !== String(n(a.progressPct)));
  const invalid = changed.some((a) => {
    const v = Number((progress[a.id] ?? '').replace(',', '.'));
    return (progress[a.id] ?? '').trim() === '' || Number.isNaN(v) || v < 0 || v > 100;
  });
  const save = useMutation({
    mutationFn: async () => (await api.put<ProjectDetail>(`${PRJ_BASE}/${p.id}/progress`, {
      activities: changed.map((a) => ({ id: a.id, progressPct: Number(progress[a.id].replace(',', '.')) })),
    })).data,
    onSuccess: (d) => {
      toast.success(t('plan.progressSaved'));
      queryClient.setQueryData(projectKey(p.id), (old: ProjectDetail | undefined) => (old ? { ...old, ...d } : d));
      queryClient.invalidateQueries({ queryKey: [PRJ_KEY, 'list'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 }),
  });
  const totals = p.activities.reduce((s, a) => ({
    budget: s.budget + n(a.budgetTotal), actual: s.actual + n(a.actualTotal), committed: s.committed + n(a.committed), remaining: s.remaining + n(a.remaining),
  }), { budget: 0, actual: 0, committed: 0, remaining: 0 });

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <p className="max-w-3xl text-sm text-muted-foreground">{t(active ? 'plan.hintActive' : 'plan.hint')}</p>
        <div className="flex flex-wrap gap-2">
          {active && canEdit && changed.length > 0 && (
            <Button onClick={() => save.mutate()} disabled={invalid || save.isPending}>{save.isPending ? t('common.saving') : t('plan.saveProgress', { count: changed.length })}</Button>
          )}
          {editablePlan && <Button variant="outline" onClick={() => setEditing(true)}><Pencil aria-hidden />{t('plan.edit')}</Button>}
        </div>
      </div>
      {p.activities.length === 0 ? (
        <p className="rounded-md border border-dashed border-border p-6 text-center text-sm text-muted-foreground">{t('plan.empty')}</p>
      ) : (
        <ScrollRegion label={t('plan.tableLabel')} className="relative border border-border">
          <table className="w-full min-w-[52rem] text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th scope="col" className={`${th} text-left`}>{t('plan.activity')}</th>
                <th scope="col" className={`${th} text-left`}>{t('plan.schedule')}</th>
                <th scope="col" className={`${th} text-right`}>{t('overview.budget')}</th>
                <th scope="col" className={`${th} text-right`}>{t('overview.actual')}</th>
                <th scope="col" className={`${th} text-right`}>{t('overview.committed')}</th>
                <th scope="col" className={`${th} text-right`}>{t('plan.remaining')}</th>
                <th scope="col" className={`${th} w-36 text-right`}>{t('plan.progress')}</th>
              </tr>
            </thead>
            <tbody>
              {p.activities.map((a) => (
                <tr key={a.id} className="border-t border-border align-top">
                  <th scope="row" className="px-2 py-2 text-left font-normal">
                    <span className="block font-medium">{a.code}. {a.name}</span>
                    <span className="block text-xs text-muted-foreground">
                      {Object.entries(a.budget).filter(([, v]) => n(v) > 0).map(([c, v]) => `${t(`category.${c}`)} ${formatRupiah(v, { compact: true })}`).join(' · ') || t('plan.noBudget')}
                    </span>
                  </th>
                  <td className="px-2 py-2 text-xs">
                    {a.plannedStart || a.plannedEnd ? `${a.plannedStart ? formatDate(a.plannedStart) : '…'} – ${a.plannedEnd ? formatDate(a.plannedEnd) : '…'}` : '—'}
                    {a.late && <span className="mt-1 block"><StatusBadge status="Late" label={t('plan.late')} tone="danger" /></span>}
                  </td>
                  <td className="num px-2 py-2 text-right">{formatRupiah(a.budgetTotal)}</td>
                  <td className={cn('num px-2 py-2 text-right', a.overBudget && 'font-medium text-danger-text')}>
                    {formatRupiah(a.actualTotal)}
                    {a.costPct != null && <span className="block text-xs text-muted-foreground">{formatNumber(a.costPct, { maxDecimals: 1 })}%</span>}
                  </td>
                  <td className="num px-2 py-2 text-right">{formatRupiah(a.committed)}</td>
                  <td className={cn('num px-2 py-2 text-right', n(a.remaining) < 0 && 'text-danger-text')}>{formatRupiah(a.remaining)}</td>
                  <td className="px-2 py-2 text-right">
                    {active && canEdit ? (
                      <Field label={t('plan.progressFor', { code: a.code })} hideLabel>
                        <NumberInput min={0} max={100} step="any" className="num text-right" value={progress[a.id] ?? ''}
                          onChange={(e) => setProgress((prev) => ({ ...prev, [a.id]: e.target.value }))} />
                      </Field>
                    ) : (
                      <span className="num">{formatNumber(a.progressPct ?? 0, { maxDecimals: 1 })}%</span>
                    )}
                    {a.progressUpdatedAt && <span className="mt-0.5 block text-xs text-muted-foreground">{a.progressUpdatedByName ?? '—'} · {formatDate(a.progressUpdatedAt)}</span>}
                  </td>
                </tr>
              ))}
            </tbody>
            <tfoot className="border-t-2 border-border bg-muted/30 font-medium">
              <tr>
                <th scope="row" className="px-2 py-2 text-left" colSpan={2}>{t('plan.total')}</th>
                <td className="num px-2 py-2 text-right">{formatRupiah(totals.budget)}</td>
                <td className="num px-2 py-2 text-right">{formatRupiah(totals.actual)}</td>
                <td className="num px-2 py-2 text-right">{formatRupiah(totals.committed)}</td>
                <td className={cn('num px-2 py-2 text-right', totals.remaining < 0 && 'text-danger-text')}>{formatRupiah(totals.remaining)}</td>
                <td className="num px-2 py-2 text-right">{formatNumber(p.progressPct ?? 0, { maxDecimals: 1 })}%</td>
              </tr>
            </tfoot>
          </table>
        </ScrollRegion>
      )}
      {n(p.unassignedActualTotal) !== 0 && (
        <p className="text-xs text-muted-foreground">{t('plan.unassignedNote', { amount: formatRupiah(p.unassignedActualTotal) })}</p>
      )}
      {editing && <PlanEditorDialog project={p} onClose={() => setEditing(false)} />}
    </div>
  );
}
