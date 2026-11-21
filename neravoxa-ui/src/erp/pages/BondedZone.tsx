/**
 * Kawasan Berikat (/bonded-zone); tab di ?tab= (documents | scrap | reports | check | master).
 * IT Inventory: dokumen pabean ditautkan ke STT / surat jalan / gerakan stok; laporan pemasukan, pengeluaran, dan
 * mutasi dihitung dari ledger stok barang ber-kelompok KB di gudang berikat.
 */
import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { AlertTriangle } from 'lucide-react';
import { can, cap } from '@/lib/permissions';
import { Button } from '@/components/ui/button';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import DocumentsTab from '@/components/bonded/DocumentsTab';
import ReportsTab from '@/components/bonded/ReportsTab';
import CheckTab from '@/components/bonded/CheckTab';
import ScrapTab from '@/components/bonded/ScrapTab';
import MasterTab, { type MasterSection } from '@/components/bonded/MasterTab';
import { useKbSettings } from '@/components/bonded/common';

const TABS = ['documents', 'scrap', 'reports', 'check', 'master'] as const;
type Tab = (typeof TABS)[number];

export default function BondedZone() {
  const { t } = useTranslation('bonded');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'documents';
  const changeTab = (value: string) => setSearchParams(value === 'documents' ? {} : { tab: value });
  const [masterSection, setMasterSection] = useState<MasterSection>('settings');

  const canEdit = can('bonded_zone', 'edit');
  const canCancel = canEdit && cap('doc.cancel');
  const { data: settings } = useKbSettings();

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>

      {settings && !settings.isEnabled && tab !== 'master' && (
        <div className="mb-3 flex flex-wrap items-center gap-2 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <AlertTriangle className="size-4 shrink-0" aria-hidden />
          <span className="flex-1">{t('page.notEnabled')}</span>
          {canEdit && <Button size="sm" variant="outline" onClick={() => { setMasterSection('settings'); changeTab('master'); }}>{t('page.openSettings')}</Button>}
        </div>
      )}

      <TabsContent value="documents" className="mt-0">
        {tab === 'documents' && <DocumentsTab canEdit={canEdit} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="scrap" className="mt-0">
        {tab === 'scrap' && <ScrapTab canEdit={canEdit} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="reports" className="mt-0">
        {tab === 'reports' && <ReportsTab />}
      </TabsContent>
      <TabsContent value="check" className="mt-0">
        {tab === 'check' && <CheckTab canEdit={canEdit} onOpenItems={() => { setMasterSection('items'); changeTab('master'); }} />}
      </TabsContent>
      <TabsContent value="master" className="mt-0">
        {tab === 'master' && <MasterTab canEdit={canEdit} section={masterSection} onSection={setMasterSection} />}
      </TabsContent>
    </Tabs>
  );
}
