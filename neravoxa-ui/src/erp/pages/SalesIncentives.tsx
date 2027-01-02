/**
 * Rebate & Komisi (/sales-incentives); tab di ?tab= (rebates | commission | setup).
 * Perjanjian & penyelesaian rebate pelanggan, perhitungan komisi sales, serta master sales, aturan komisi, dan akun.
 * Hak akses modul Sales Order; posting & pembatalan butuh kapabilitas sales.incentive_post (+ doc.cancel untuk batal).
 */
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can, cap } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import RebatesTab from '@/components/incentive/RebatesTab';
import CommissionTab from '@/components/incentive/CommissionTab';
import SetupTab from '@/components/incentive/SetupTab';
import { INCENTIVE_POST_CAP } from '@/components/incentive/common';

const TABS = ['rebates', 'commission', 'setup'] as const;
type Tab = (typeof TABS)[number];

export default function SalesIncentives() {
  const { t } = useTranslation('incentive');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'rebates';
  const canEdit = can('sales_order', 'edit');
  const canPost = cap(INCENTIVE_POST_CAP);
  const canCancel = canPost && cap('doc.cancel');
  const changeTab = (v: string) => setSearchParams(v === 'rebates' ? {} : { tab: v });

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="rebates" className="mt-0">
        {tab === 'rebates' && <RebatesTab canEdit={canEdit} canPost={canPost} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="commission" className="mt-0">
        {tab === 'commission' && <CommissionTab canPost={canPost} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="setup" className="mt-0">
        {tab === 'setup' && <SetupTab canEdit={canEdit} canPost={canPost} />}
      </TabsContent>
    </Tabs>
  );
}
