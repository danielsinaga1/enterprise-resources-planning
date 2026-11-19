/**
 * Konsolidasi (/consolidation); tab di ?tab= (worksheet | balances | adjustments | entities), periode di ?period=YYYY-MM
 * (bawaan bulan lalu). Ubah: hak ubah Jurnal.
 */
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import WorksheetTab from '@/components/consolidation/WorksheetTab';
import BalancesTab from '@/components/consolidation/BalancesTab';
import AdjustmentsTab from '@/components/consolidation/AdjustmentsTab';
import EntitiesTab from '@/components/consolidation/EntitiesTab';
import { isPeriod, previousMonth } from '@/components/consolidation/common';

const TABS = ['worksheet', 'balances', 'adjustments', 'entities'] as const;
export type ConsolidationTab = (typeof TABS)[number];

export default function Consolidation() {
  const { t } = useTranslation('consolidation');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as ConsolidationTab | null;
  const tab: ConsolidationTab = rawTab && TABS.includes(rawTab) ? rawTab : 'worksheet';
  const rawPeriod = searchParams.get('period') ?? '';
  const period = isPeriod(rawPeriod) ? rawPeriod : previousMonth();
  const canEdit = can('journal', 'edit');
  const go = (next: { tab?: ConsolidationTab; period?: string }) => {
    const params = new URLSearchParams(searchParams);
    const nextTab = next.tab ?? tab;
    if (nextTab === 'worksheet') params.delete('tab');
    else params.set('tab', nextTab);
    params.set('period', next.period ?? period);
    setSearchParams(params, { replace: next.tab === undefined });
  };
  const onPeriod = (p: string) => go({ period: p });
  return (
    <Tabs value={tab} onValueChange={(v) => go({ tab: v as ConsolidationTab })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="worksheet" className="mt-0">
        {tab === 'worksheet' && <WorksheetTab period={period} onPeriod={onPeriod} canEdit={canEdit} onGo={(k) => go({ tab: k })} />}
      </TabsContent>
      <TabsContent value="balances" className="mt-0">
        {tab === 'balances' && <BalancesTab period={period} onPeriod={onPeriod} canEdit={canEdit} />}
      </TabsContent>
      <TabsContent value="adjustments" className="mt-0">
        {tab === 'adjustments' && <AdjustmentsTab period={period} onPeriod={onPeriod} canEdit={canEdit} />}
      </TabsContent>
      <TabsContent value="entities" className="mt-0">{tab === 'entities' && <EntitiesTab canEdit={canEdit} />}</TabsContent>
    </Tabs>
  );
}
