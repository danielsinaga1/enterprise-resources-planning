/**
 * Detail proyek (/projects/:id); tab di ?tab= (overview | plan | costs | billing).
 * Ringkasan metrik & anggaran vs realisasi, WBS & progres, baris jurnal bertanda proyek, dan termin penagihan; aksi status
 * sesuai hak (ubah: modul Proyek; aktif/selesai/buka/tutup/batal: kapabilitas project.manage).
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Pencil } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { can } from '@/lib/permissions';
import { useNavigate, useParams, useSearchParams } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { ConfirmDialog, EmptyState, LoadingState, PageHeader, StatusBadge } from '@/components/shared';
import ProjectFormDialog from '@/components/project/ProjectFormDialog';
import OverviewTab from '@/components/project/OverviewTab';
import PlanTab from '@/components/project/PlanTab';
import CostsTab from '@/components/project/CostsTab';
import BillingTab from '@/components/project/BillingTab';
import { PRJ_BASE, PRJ_KEY, STATUS_TONE, errorMessage, projectKey, useProject, type ProjectDetail as Detail } from '@/components/project/common';

const TABS = ['overview', 'plan', 'costs', 'billing'] as const;
type Tab = (typeof TABS)[number];
type Confirm = 'activate' | 'complete' | 'reopen' | 'close' | 'cancel' | 'delete' | null;

export default function ProjectDetail() {
  const { t } = useTranslation('project');
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'overview';
  const { data: p, isLoading, error } = useProject(id);
  const [editing, setEditing] = useState(false);
  const [confirm, setConfirm] = useState<Confirm>(null);
  const canEdit = can('project', 'edit');

  const act = useMutation({
    mutationFn: async ({ path, body }: { path: string; body?: unknown }) => (await api.post<Detail>(`${PRJ_BASE}/${id}${path}`, body ?? {})).data,
    onSuccess: (d) => {
      queryClient.setQueryData(projectKey(id!), (old: Detail | undefined) => (old ? { ...old, ...d } : d));
      queryClient.invalidateQueries({ queryKey: [PRJ_KEY] });
    },
  });
  const run = async (path: string, body: unknown, success: string) => {
    try {
      await act.mutateAsync({ path, body });
      toast.success(success);
    } catch (err) {
      toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
      throw err;
    }
  };
  const remove = useMutation({
    mutationFn: async () => api.delete(`${PRJ_BASE}/${id}`),
    onSuccess: () => { toast.success(t('toast.deleted')); queryClient.invalidateQueries({ queryKey: [PRJ_KEY] }); navigate('/projects'); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 }),
  });

  if (isLoading) return <LoadingState label={t('common.loading')} />;
  if (error || !p) {
    return <EmptyState kind="error" title={t('detail.notFound')} description={errorMessage(error, t('detail.notFoundHint'))}
      action={<Button variant="outline" onClick={() => navigate('/projects')}>{t('detail.back')}</Button>} />;
  }

  const manage = p.canManage;
  const s = p.status;
  const actions = (
    <div className="flex flex-wrap gap-2">
      {canEdit && !['Closed', 'Cancelled'].includes(s) && <Button variant="outline" onClick={() => setEditing(true)}><Pencil aria-hidden />{t('actions.edit')}</Button>}
      {manage && s === 'Planned' && <Button variant="outline" className="text-danger-text" onClick={() => setConfirm('cancel')}>{t('actions.cancel')}</Button>}
      {canEdit && s === 'Planned' && <Button variant="ghost" className="text-danger-text" onClick={() => setConfirm('delete')}>{t('actions.delete')}</Button>}
      {manage && s === 'Completed' && <Button variant="outline" onClick={() => setConfirm('reopen')}>{t('actions.reopen')}</Button>}
      {manage && s === 'Planned' && <Button onClick={() => setConfirm('activate')}>{t('actions.activate')}</Button>}
      {manage && s === 'Active' && <Button onClick={() => setConfirm('complete')}>{t('actions.complete')}</Button>}
      {manage && s === 'Completed' && <Button onClick={() => setConfirm('close')}>{t('actions.close')}</Button>}
    </div>
  );

  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'overview' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={`${p.projectNumber} · ${p.name}`} breadcrumbs={[{ label: t('page.title'), href: '/projects' }, { label: p.projectNumber }]}
        description={[p.customerName, `${formatDate(p.startDate)} – ${formatDate(p.endDate)}`].filter(Boolean).join(' · ')} actions={actions}>
        <div className="mb-3 flex flex-wrap items-center gap-2">
          <StatusBadge status={s} label={t(`status.${s}`)} tone={STATUS_TONE[s]} />
          {p.late && <StatusBadge status="Late" label={t('status.Late')} tone="danger" />}
          {p.forecastOverrun && <StatusBadge status="Overrun" label={t('detail.overrunBadge')} tone="danger" />}
          {!manage && ['Planned', 'Active', 'Completed'].includes(s) && <span className="text-xs text-muted-foreground">{t('detail.needsManager')}</span>}
        </div>
        <TabsList variant="underline" aria-label={t('detail.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`detail.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      {s === 'Cancelled' && p.cancelReason && (
        <p className="mb-4 rounded-md bg-muted/50 px-3 py-2 text-sm">{t('detail.cancelledBecause', { reason: p.cancelReason })}</p>
      )}
      {s === 'Planned' && p.activities.length === 0 && (
        <p className="mb-4 rounded-md bg-info-subtle px-3 py-2 text-sm text-info-text" role="status">{t('detail.plannedHint')}</p>
      )}
      <TabsContent value="overview" className="mt-0">{tab === 'overview' && <OverviewTab project={p} />}</TabsContent>
      <TabsContent value="plan" className="mt-0">{tab === 'plan' && <PlanTab project={p} canEdit={canEdit} />}</TabsContent>
      <TabsContent value="costs" className="mt-0">{tab === 'costs' && <CostsTab project={p} canEdit={canEdit} />}</TabsContent>
      <TabsContent value="billing" className="mt-0">{tab === 'billing' && <BillingTab project={p} canEdit={canEdit} />}</TabsContent>

      {editing && <ProjectFormDialog project={p} onClose={() => setEditing(false)} onSaved={() => setEditing(false)} />}
      <ConfirmDialog open={confirm === 'activate'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.activateTitle', { number: p.projectNumber })}
        description={t('confirm.activateDescription')} confirmLabel={t('actions.activate')} loading={act.isPending}
        onConfirm={() => run('/activate', {}, t('toast.activated'))} />
      <ConfirmDialog open={confirm === 'complete'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.completeTitle', { number: p.projectNumber })}
        description={t('confirm.completeDescription')} confirmLabel={t('actions.complete')} loading={act.isPending}
        onConfirm={() => run('/complete', {}, t('toast.completed'))} />
      <ConfirmDialog open={confirm === 'reopen'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.reopenTitle', { number: p.projectNumber })}
        description={t('confirm.reopenDescription')} confirmLabel={t('actions.reopen')} loading={act.isPending}
        onConfirm={() => run('/reopen', {}, t('toast.reopened'))} />
      <ConfirmDialog open={confirm === 'close'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.closeTitle', { number: p.projectNumber })}
        description={t('confirm.closeDescription')} confirmLabel={t('actions.close')} loading={act.isPending}
        onConfirm={() => run('/close', {}, t('toast.closed'))} />
      <ConfirmDialog open={confirm === 'cancel'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.cancelTitle', { number: p.projectNumber })}
        description={t('confirm.cancelDescription')} confirmLabel={t('actions.cancel')} requireReason={{ label: t('confirm.cancelReason') }}
        loading={act.isPending} onConfirm={(reason) => run('/cancel', { reason }, t('toast.cancelled'))} />
      <ConfirmDialog open={confirm === 'delete'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.deleteTitle', { number: p.projectNumber })}
        description={t('confirm.deleteDescription')} confirmLabel={t('actions.delete')} loading={remove.isPending} onConfirm={() => remove.mutateAsync()} />
    </Tabs>
  );
}
