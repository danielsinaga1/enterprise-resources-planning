/**
 * Permintaan Pembelian (/purchase-requisitions); tab di ?tab= (requisitions | approvals | rfqs | matrix).
 * ?pr=<id> membuka detail SPP (dari notifikasi), ?rfq=<id> membuka RFQ.
 */
import { useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import api from '@/lib/api';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import RequisitionsTab from '@/components/requisition/RequisitionsTab';
import ApprovalsTab from '@/components/requisition/ApprovalsTab';
import RfqTab from '@/components/requisition/RfqTab';
import MatrixTab from '@/components/requisition/MatrixTab';
import { APPROVAL_BASE, type RequisitionRow } from '@/components/requisition/common';

const TABS = ['requisitions', 'approvals', 'rfqs', 'matrix'] as const;
type Tab = (typeof TABS)[number];

export default function PurchaseRequisitions() {
  const { t } = useTranslation('requisition');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'requisitions';
  const prId = searchParams.get('pr');
  const rfqId = searchParams.get('rfq');

  const canEdit = can('purchase_requisition', 'edit');
  const canOrder = canEdit && can('purchase_order', 'edit');
  const canAdmin = can('settings', 'edit');
  const { data: inbox } = useQuery({
    queryKey: ['requisition', 'inbox'],
    queryFn: async () => (await api.get<RequisitionRow[]>(`${APPROVAL_BASE}/inbox`)).data,
  });

  const update = (patch: Record<string, string | null>) => {
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev);
      Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
      if (next.get('tab') === 'requisitions') next.delete('tab');
      return next;
    });
  };
  const changeTab = (value: string) => update({ tab: value, pr: null, rfq: null });

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => (
            <TabsTrigger key={k} value={k}>
              {t(`page.tabs.${k}`)}
              {k === 'approvals' && (inbox?.length ?? 0) > 0 && (
                <span className="ml-1.5 rounded-full bg-warning px-1.5 text-xs text-warning-foreground">{inbox?.length}</span>
              )}
            </TabsTrigger>
          ))}
        </TabsList>
      </PageHeader>

      <TabsContent value="requisitions" className="mt-0">
        {tab === 'requisitions' && (
          <RequisitionsTab canEdit={canEdit} canOrder={canOrder} openId={prId} onOpen={(id) => update({ pr: id })}
            onOpenRfq={(id) => update({ tab: 'rfqs', pr: null, rfq: id })} />
        )}
      </TabsContent>
      <TabsContent value="approvals" className="mt-0">
        {tab === 'approvals' && <ApprovalsTab openId={prId} onOpen={(id) => update({ pr: id })} canAdmin={canAdmin} />}
      </TabsContent>
      <TabsContent value="rfqs" className="mt-0">
        {tab === 'rfqs' && <RfqTab canEdit={canEdit} canOrder={canOrder} openId={rfqId} onOpen={(id) => update({ rfq: id })} />}
      </TabsContent>
      <TabsContent value="matrix" className="mt-0">
        {tab === 'matrix' && <MatrixTab canAdmin={canAdmin} />}
      </TabsContent>
    </Tabs>
  );
}
