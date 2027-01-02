/**
 * Perintah Produksi & BOM (/production-orders); tab di ?tab= (orders | mrp | boms), ?spk=<id> membuka detail SPK.
 * SPK dikerjakan lewat draft data produksi (Stok & Produksi → Produksi → Draft), hak akses modul Produksi.
 */
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import OrdersTab from '@/components/manufacturing/OrdersTab';
import BomsTab from '@/components/manufacturing/BomsTab';
import MrpTab from '@/components/manufacturing/MrpTab';

const TABS = ['orders', 'mrp', 'boms'] as const;
type Tab = (typeof TABS)[number];

export default function ProductionOrders() {
  const { t } = useTranslation('manufacturing');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'orders';
  const spkId = searchParams.get('spk');
  const canEdit = can('production', 'edit');
  const canRequisition = canEdit && can('purchase_requisition', 'edit');

  const update = (patch: Record<string, string | null>) => {
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev);
      Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
      if (next.get('tab') === 'orders') next.delete('tab');
      return next;
    });
  };

  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'orders' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="orders" className="mt-0">
        {tab === 'orders' && <OrdersTab canEdit={canEdit} canRequisition={canRequisition} openId={spkId} onOpen={(id) => update({ spk: id })} />}
      </TabsContent>
      <TabsContent value="mrp" className="mt-0">
        {tab === 'mrp' && <MrpTab canEdit={canEdit} canRequisition={canRequisition} />}
      </TabsContent>
      <TabsContent value="boms" className="mt-0">
        {tab === 'boms' && <BomsTab canEdit={canEdit} />}
      </TabsContent>
    </Tabs>
  );
}
