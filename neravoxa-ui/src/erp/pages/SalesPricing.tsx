/**
 * Harga, Diskon & Kredit (/sales-pricing); tab di ?tab= (credit | lists | discounts | settings).
 * Daftar harga jual per pelanggan / bawaan, aturan & grup diskon, dan batas & penahanan kredit pelanggan; hak akses modul
 * Sales Order, pengaturan kredit butuh kapabilitas sales.credit_manage.
 */
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can, cap } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import CreditTab from '@/components/pricing/CreditTab';
import PriceListsTab from '@/components/pricing/PriceListsTab';
import DiscountsTab from '@/components/pricing/DiscountsTab';
import SettingsCard from '@/components/pricing/SettingsCard';
import { CREDIT_MANAGE_CAP } from '@/components/pricing/common';

const TABS = ['credit', 'lists', 'discounts', 'settings'] as const;
type Tab = (typeof TABS)[number];

export default function SalesPricing() {
  const { t } = useTranslation('pricing');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'credit';
  const canEdit = can('sales_order', 'edit');
  const canManageCredit = cap(CREDIT_MANAGE_CAP);
  const changeTab = (v: string) => setSearchParams(v === 'credit' ? {} : { tab: v });

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="credit" className="mt-0">
        {tab === 'credit' && <CreditTab canEdit={canEdit} canManageCredit={canManageCredit} />}
      </TabsContent>
      <TabsContent value="lists" className="mt-0">
        {tab === 'lists' && <PriceListsTab canEdit={canEdit} />}
      </TabsContent>
      <TabsContent value="discounts" className="mt-0">
        {tab === 'discounts' && <DiscountsTab canEdit={canEdit} />}
      </TabsContent>
      <TabsContent value="settings" className="mt-0">
        {tab === 'settings' && <SettingsCard />}
      </TabsContent>
    </Tabs>
  );
}
