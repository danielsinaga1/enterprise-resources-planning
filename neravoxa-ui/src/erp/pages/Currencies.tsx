/**
 * Valas & Kurs (/currencies); tab di ?tab= (rates | documents | revaluation). Kurs harian, invoice bernilai valas dengan
 * pelunasan + selisih kurs terealisasi, revaluasi akhir bulan. Ubah: hak ubah Jurnal (pelunasan juga hak ubah Transaksi Bank/Kas).
 */
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import RatesTab from '@/components/fx/RatesTab';
import DocumentsTab from '@/components/fx/DocumentsTab';
import RevaluationTab from '@/components/fx/RevaluationTab';

const TABS = ['rates', 'documents', 'revaluation'] as const;
type Tab = (typeof TABS)[number];

export default function Currencies() {
  const { t } = useTranslation('fx');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'rates';
  const canEdit = can('journal', 'edit');
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'rates' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="rates" className="mt-0">{tab === 'rates' && <RatesTab canEdit={canEdit} />}</TabsContent>
      <TabsContent value="documents" className="mt-0">{tab === 'documents' && <DocumentsTab canEdit={canEdit} />}</TabsContent>
      <TabsContent value="revaluation" className="mt-0">{tab === 'revaluation' && <RevaluationTab canEdit={canEdit} />}</TabsContent>
    </Tabs>
  );
}
