/**
 * Nomor Seri (/serial-numbers); tab di ?tab= (pending | serials | items), ?movement=<id> membuka nomor seri satu gerakan
 * stok, ?serial=<id> membuka riwayat satu nomor seri. Hak akses modul Persediaan.
 */
import { useCallback } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import PendingTab from '@/components/serial/PendingTab';
import SerialsTab, { SerialDialog } from '@/components/serial/SerialsTab';
import ItemsTab from '@/components/serial/ItemsTab';
import AssignDialog from '@/components/serial/AssignDialog';

const TABS = ['pending', 'serials', 'items'] as const;
type Tab = (typeof TABS)[number];

export default function SerialNumbers() {
  const { t } = useTranslation('serial');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'pending';
  const canEdit = can('inventory', 'edit');
  const movementId = searchParams.get('movement');
  const serialId = searchParams.get('serial');
  const setParam = useCallback((key: 'movement' | 'serial', value: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    next.delete('movement');
    next.delete('serial');
    if (value) next.set(key, value);
    return next;
  }), [setSearchParams]);
  const openMovement = useCallback((id: string) => setParam('movement', id), [setParam]);
  const openSerial = useCallback((id: string) => setParam('serial', id), [setParam]);
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'pending' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="pending" className="mt-0">{tab === 'pending' && <PendingTab onOpen={openMovement} />}</TabsContent>
      <TabsContent value="serials" className="mt-0">{tab === 'serials' && <SerialsTab onOpen={openSerial} />}</TabsContent>
      <TabsContent value="items" className="mt-0">{tab === 'items' && <ItemsTab canEdit={canEdit} />}</TabsContent>
      {movementId && <AssignDialog key={movementId} id={movementId} canEdit={canEdit} onClose={() => setParam('movement', null)} />}
      {serialId && <SerialDialog key={serialId} id={serialId} onClose={() => setParam('serial', null)} onOpenMovement={openMovement} />}
    </Tabs>
  );
}
