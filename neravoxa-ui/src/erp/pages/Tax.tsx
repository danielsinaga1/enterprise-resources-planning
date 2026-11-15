/**
 * Pajak (/tax); tab di ?tab= (output | input | withholding | period | master).
 * Faktur pajak keluaran → XML Coretax, faktur pajak masukan & pengkreditan, bukti potong PPh → XML BPPU,
 * penyelesaian PPN masa, dan master pajak.
 */
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { AlertTriangle } from 'lucide-react';
import { can, cap } from '@/lib/permissions';
import { Button } from '@/components/ui/button';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import OutputTab from '@/components/tax/OutputTab';
import InputTab from '@/components/tax/InputTab';
import WithholdingTab from '@/components/tax/WithholdingTab';
import PeriodTab from '@/components/tax/PeriodTab';
import MasterTab from '@/components/tax/MasterTab';
import { useCompanyProfile } from '@/components/tax/common';

const TABS = ['output', 'input', 'withholding', 'period', 'master'] as const;
type Tab = (typeof TABS)[number];

export default function Tax() {
  const { t } = useTranslation('tax');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'output';
  const changeTab = (value: string) => setSearchParams(value === 'output' ? {} : { tab: value });

  const canEdit = can('tax', 'edit');
  const canCancel = canEdit && cap('doc.cancel');
  const { data: company } = useCompanyProfile();

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>

      {company && company.issues.length > 0 && tab !== 'master' && (
        <div className="mb-3 flex flex-wrap items-center gap-2 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <AlertTriangle className="size-4 shrink-0" aria-hidden />
          <span className="flex-1">{t('page.setupNeeded', { issue: company.issues[0] })}</span>
          <Button size="sm" variant="outline" onClick={() => changeTab('master')}>{t('page.openMaster')}</Button>
        </div>
      )}

      <TabsContent value="output" className="mt-0">
        {tab === 'output' && <OutputTab canEdit={canEdit} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="input" className="mt-0">
        {tab === 'input' && <InputTab canEdit={canEdit} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="withholding" className="mt-0">
        {tab === 'withholding' && <WithholdingTab canEdit={canEdit} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="period" className="mt-0">
        {tab === 'period' && <PeriodTab canSettle={canCancel} />}
      </TabsContent>
      <TabsContent value="master" className="mt-0">
        {tab === 'master' && <MasterTab canEdit={canEdit} />}
      </TabsContent>
    </Tabs>
  );
}
