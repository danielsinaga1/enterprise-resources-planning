/**
 * Mutu (QC) (/quality); tab di ?tab= (pending | inspections | holds | reports | master), ?insp=<id> membuka detail pemeriksaan.
 * Pemeriksaan penerimaan STT & hasil produksi berdasarkan rencana per item; hak akses modul Mutu (quality).
 */
import { useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle } from 'lucide-react';
import api from '@/lib/api';
import { can, cap } from '@/lib/permissions';
import { Button } from '@/components/ui/button';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import PendingTab from '@/components/quality/PendingTab';
import InspectionsTab from '@/components/quality/InspectionsTab';
import ReportsTab from '@/components/quality/ReportsTab';
import MasterTab from '@/components/quality/MasterTab';
import HoldsTab from '@/components/quality/HoldsTab';
import { QC_BASE, useQcSettings } from '@/components/quality/common';

const TABS = ['pending', 'inspections', 'holds', 'reports', 'master'] as const;
type Tab = (typeof TABS)[number];

export default function Quality() {
  const { t } = useTranslation('quality');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'pending';
  const inspectionId = searchParams.get('insp');
  const canEdit = can('quality', 'edit');
  const canCancel = canEdit && cap('doc.cancel');
  const { data: settings } = useQcSettings();
  const { data: pending } = useQuery({
    queryKey: ['quality', 'pending', 'counts'],
    queryFn: async () => (await api.get<{ counts: { Receipt: number; Production: number } }>(`${QC_BASE}/pending`)).data,
    enabled: !!settings?.isEnabled,
  });
  const pendingCount = (pending?.counts.Receipt ?? 0) + (pending?.counts.Production ?? 0);
  const changeTab = (v: string) => setSearchParams(v === 'pending' ? {} : { tab: v });
  const openInspection = (id: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (id) {
      next.set('insp', id);
      next.set('tab', 'inspections');
    } else {
      next.delete('insp');
    }
    return next;
  });

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => (
            <TabsTrigger key={k} value={k}>
              {t(`page.tabs.${k}`)}
              {k === 'pending' && pendingCount > 0 && <span className="ml-1.5 rounded-full bg-warning px-1.5 text-xs text-warning-foreground">{pendingCount}</span>}
            </TabsTrigger>
          ))}
        </TabsList>
      </PageHeader>
      {settings && !settings.isEnabled && tab !== 'master' && (
        <div className="mb-3 flex flex-wrap items-center gap-2 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <AlertTriangle className="size-4 shrink-0" aria-hidden />
          <span className="flex-1">{t('page.notEnabled')}</span>
          {canEdit && <Button size="sm" variant="outline" onClick={() => changeTab('master')}>{t('page.openSettings')}</Button>}
        </div>
      )}
      <TabsContent value="pending" className="mt-0">
        {tab === 'pending' && <PendingTab canEdit={canEdit} onInspected={(id) => openInspection(id)} />}
      </TabsContent>
      <TabsContent value="inspections" className="mt-0">
        {tab === 'inspections' && <InspectionsTab canEdit={canEdit} canCancel={canCancel} openId={inspectionId} onOpen={openInspection} />}
      </TabsContent>
      <TabsContent value="holds" className="mt-0">
        {tab === 'holds' && (
          <HoldsTab onOpenPending={() => changeTab('pending')} onOpenOpen={() => setSearchParams({ tab: 'inspections', open: 'true' })}
            onOpenSettings={canEdit ? () => changeTab('master') : undefined} />
        )}
      </TabsContent>
      <TabsContent value="reports" className="mt-0">
        {tab === 'reports' && <ReportsTab />}
      </TabsContent>
      <TabsContent value="master" className="mt-0">
        {tab === 'master' && <MasterTab canEdit={canEdit} />}
      </TabsContent>
    </Tabs>
  );
}
