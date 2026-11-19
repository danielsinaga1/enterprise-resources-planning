/**
 * Kanban (/kanban); tab di ?tab= (board | replenishments), ?circuit=<id> membuka sirkuit. Pengisian ulang tarik dengan kartu:
 * kartu kosong → SPK/SPP/transfer → kartu terisi. Hak akses modul Persediaan (pengisian juga hak ubah dokumen tujuannya).
 */
import { useCallback } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import BoardTab from '@/components/kanban/BoardTab';
import ReplenishmentsTab from '@/components/kanban/ReplenishmentsTab';
import { CircuitDetailDialog } from '@/components/kanban/CircuitDialogs';

const TABS = ['board', 'replenishments'] as const;
type Tab = (typeof TABS)[number];

export default function Kanban() {
  const { t } = useTranslation('kanban');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'board';
  const canEdit = can('inventory', 'edit');
  const circuitId = searchParams.get('circuit');
  const openCircuit = useCallback((id: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (id) next.set('circuit', id);
    else next.delete('circuit');
    return next;
  }), [setSearchParams]);
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'board' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="board" className="mt-0">{tab === 'board' && <BoardTab canEdit={canEdit} onOpen={openCircuit} />}</TabsContent>
      <TabsContent value="replenishments" className="mt-0">
        {tab === 'replenishments' && <ReplenishmentsTab canEdit={canEdit} onOpenCircuit={openCircuit} />}
      </TabsContent>
      {circuitId && <CircuitDetailDialog key={circuitId} id={circuitId} canEdit={canEdit} onClose={() => openCircuit(null)} />}
    </Tabs>
  );
}
