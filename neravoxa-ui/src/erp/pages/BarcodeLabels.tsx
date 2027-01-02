/** Label & Barcode (/barcode-labels); tab di ?tab= (labels | codes). Cetak label QR dan daftar barcode pabrik/kemasan barang. */
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import ItemBarcodesTab from '@/components/barcode/ItemBarcodesTab';
import LabelsTab from '@/components/barcode/LabelsTab';

const TABS = ['labels', 'codes'] as const;
type Tab = (typeof TABS)[number];

export default function BarcodeLabels() {
  const { t } = useTranslation('barcode');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'labels';
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'labels' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('labelPage.title')} description={t(`labelPage.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('labelPage.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`labelPage.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="labels" className="mt-0">{tab === 'labels' && <LabelsTab />}</TabsContent>
      <TabsContent value="codes" className="mt-0">{tab === 'codes' && <ItemBarcodesTab canEdit={can('inventory', 'edit')} />}</TabsContent>
    </Tabs>
  );
}
