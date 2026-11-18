/**
 * Pusat Biaya & Anggaran (/cost-budget); tab di ?tab= (report | lines | budgets | setup), ?budget=<id> membuka anggaran.
 * Laba rugi per pusat biaya, alokasi baris jurnal, anggaran vs realisasi. Ubah: hak ubah Jurnal; baca: Jurnal atau Laporan.
 */
import { useCallback } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import { LinesTab, ProfitLossTab } from '@/components/costing/ReportTabs';
import BudgetsTab from '@/components/costing/BudgetsTab';
import SetupTab from '@/components/costing/SetupTab';

const TABS = ['report', 'lines', 'budgets', 'setup'] as const;
type Tab = (typeof TABS)[number];

export default function CostBudget() {
  const { t } = useTranslation('costing');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'report';
  const canEdit = can('journal', 'edit');
  const changeTab = (v: string) => setSearchParams(v === 'report' ? {} : { tab: v });
  const openBudget = useCallback((id: string | null) => setSearchParams(id ? { tab: 'budgets', budget: id } : { tab: 'budgets' }), [setSearchParams]);
  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="report" className="mt-0">{tab === 'report' && <ProfitLossTab onOpenUntagged={() => changeTab('lines')} />}</TabsContent>
      <TabsContent value="lines" className="mt-0">{tab === 'lines' && <LinesTab canEdit={canEdit} />}</TabsContent>
      <TabsContent value="budgets" className="mt-0">
        {tab === 'budgets' && <BudgetsTab canEdit={canEdit} openId={searchParams.get('budget')} onOpen={openBudget} />}
      </TabsContent>
      <TabsContent value="setup" className="mt-0">{tab === 'setup' && <SetupTab canEdit={canEdit} />}</TabsContent>
    </Tabs>
  );
}
