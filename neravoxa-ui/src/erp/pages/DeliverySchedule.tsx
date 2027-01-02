/**
 * Jadwal Kirim (/delivery-schedule); tab di ?tab= (plan | performance).
 * Rencana kirim terbuka lintas Sales Order dengan status per hari ini dan kecukupan stok, serta ketepatan kirim per
 * periode. Klik Sales Order membuka detailnya (atur jadwal, buat Surat Jalan sesuai jadwal).
 * Hak akses: lihat Sales Order (atau Surat Jalan untuk API-nya); mengubah jadwal butuh hak ubah Sales Order.
 */
import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import SalesOrderDetailDrawer from '@/components/SalesOrderDetailDrawer';
import PlanTab from '@/components/schedule/PlanTab';
import PerformanceTab from '@/components/schedule/PerformanceTab';

const TABS = ['plan', 'performance'] as const;
type Tab = (typeof TABS)[number];

export default function DeliverySchedule() {
  const { t } = useTranslation('schedule');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'plan';
  const [soId, setSoId] = useState<string | null>(null);
  const changeTab = (v: string) => setSearchParams(v === 'plan' ? {} : { tab: v });

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="plan" className="mt-0">
        {tab === 'plan' && <PlanTab onOpenOrder={setSoId} />}
      </TabsContent>
      <TabsContent value="performance" className="mt-0">
        {tab === 'performance' && <PerformanceTab onOpenOrder={setSoId} />}
      </TabsContent>
      {soId && <SalesOrderDetailDrawer soId={soId} onClose={() => setSoId(null)} onEdit={() => setSoId(null)} />}
    </Tabs>
  );
}
