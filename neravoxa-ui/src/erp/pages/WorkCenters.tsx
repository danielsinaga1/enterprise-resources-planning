/**
 * Pusat Kerja & Kapasitas (/work-centers); tab di ?tab= (capacity | queue | routing | centers | calendar), ?bom=<id> membuka
 * routing BOM. Beban vs kapasitas, antrian kerja per pusat kerja, routing BOM, master pusat kerja, hari libur. Hak akses modul Produksi.
 */
import { useCallback } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import CapacityTab, { QueueTab } from '@/components/routing/CapacityTab';
import RoutingTab from '@/components/routing/RoutingTab';
import { CalendarTab, CentersTab } from '@/components/routing/SetupTabs';

const TABS = ['capacity', 'queue', 'routing', 'centers', 'calendar'] as const;
type Tab = (typeof TABS)[number];

export default function WorkCenters() {
  const { t } = useTranslation('routing');
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'capacity';
  const canEdit = can('production', 'edit');
  const openOrder = useCallback((id: string) => navigate(`/production-orders?spk=${id}`), [navigate]);
  const setBom = useCallback((id: string | null) => setSearchParams(id ? { tab: 'routing', bom: id } : { tab: 'routing' }), [setSearchParams]);
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'capacity' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="capacity" className="mt-0">{tab === 'capacity' && <CapacityTab onOpenOrder={openOrder} />}</TabsContent>
      <TabsContent value="queue" className="mt-0">{tab === 'queue' && <QueueTab canEdit={canEdit} onOpenOrder={openOrder} />}</TabsContent>
      <TabsContent value="routing" className="mt-0">
        {tab === 'routing' && <RoutingTab canEdit={canEdit} bomId={searchParams.get('bom')} onBomChange={setBom} />}
      </TabsContent>
      <TabsContent value="centers" className="mt-0">{tab === 'centers' && <CentersTab canEdit={canEdit} />}</TabsContent>
      <TabsContent value="calendar" className="mt-0">{tab === 'calendar' && <CalendarTab canEdit={canEdit} />}</TabsContent>
    </Tabs>
  );
}
