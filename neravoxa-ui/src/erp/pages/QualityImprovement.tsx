/**
 * NCR, FMEA & FAI (/quality-improvement); tab di ?tab= (ncr | fmea | fai), ?open=<id|new> membuka dokumen tab itu.
 * Laporan ketidaksesuaian & MRB, FMEA, inspeksi artikel pertama. Hak akses modul Mutu (QC).
 */
import { useCallback } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import NcrTab from '@/components/qimprove/NcrTab';
import { FaiTab, FmeaTab } from '@/components/qimprove/FmeaFaiTabs';

const TABS = ['ncr', 'fmea', 'fai'] as const;
type Tab = (typeof TABS)[number];

export default function QualityImprovement() {
  const { t } = useTranslation('qimprove');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'ncr';
  const canEdit = can('quality', 'edit');
  const openId = searchParams.get('open');
  const onOpen = useCallback((id: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (id) next.set('open', id);
    else next.delete('open');
    return next;
  }), [setSearchParams]);
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'ncr' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="ncr" className="mt-0">{tab === 'ncr' && <NcrTab canEdit={canEdit} openId={openId} onOpen={onOpen} />}</TabsContent>
      <TabsContent value="fmea" className="mt-0">{tab === 'fmea' && <FmeaTab canEdit={canEdit} openId={openId} onOpen={onOpen} />}</TabsContent>
      <TabsContent value="fai" className="mt-0">{tab === 'fai' && <FaiTab canEdit={canEdit} openId={openId} onOpen={onOpen} />}</TabsContent>
    </Tabs>
  );
}
