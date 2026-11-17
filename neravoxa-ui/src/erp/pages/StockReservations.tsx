/**
 * Reservasi & Pick List (/stock-reservations); tab di ?tab= (availability | reservations | pick-lists | settings).
 * ?pl=<id> membuka pick list, ?newPick=<soId> membuka form pick list untuk Sales Order itu. Hak akses modul Stok & Gudang.
 */
import { useCallback, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { AlertTriangle } from 'lucide-react';
import { can } from '@/lib/permissions';
import { Button } from '@/components/ui/button';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import { AvailabilityTab, ReservationsTab, SettingsCard } from '@/components/reservation/StockTabs';
import PickListsTab from '@/components/reservation/PickListsTab';
import ReserveDialog from '@/components/reservation/ReserveDialog';
import { useReservationSettings, type ReservationRow } from '@/components/reservation/common';

const TABS = ['availability', 'reservations', 'pick-lists', 'settings'] as const;
type Tab = (typeof TABS)[number];

export default function StockReservations() {
  const { t } = useTranslation('reservation');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'availability';
  const canEdit = can('inventory', 'edit') || can('sales_order', 'edit') || can('delivery_order', 'edit');
  const { data: settings } = useReservationSettings();
  const [source, setSource] = useState<ReservationRow | null>(null);
  const changeTab = (v: string) => setSearchParams(v === 'availability' ? {} : { tab: v });
  const openPick = useCallback((id: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    next.delete('newPick');
    if (id) {
      next.set('pl', id);
      next.set('tab', 'pick-lists');
    } else {
      next.delete('pl');
    }
    return next;
  }), [setSearchParams]);

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      {settings && !settings.isEnabled && tab !== 'settings' && (
        <div className="mb-3 flex flex-wrap items-center gap-2 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <AlertTriangle className="size-4 shrink-0" aria-hidden />
          <span className="flex-1">{t('page.notEnabled')}</span>
          {can('inventory', 'edit') && <Button size="sm" variant="outline" onClick={() => changeTab('settings')}>{t('page.openSettings')}</Button>}
        </div>
      )}
      <TabsContent value="availability" className="mt-0">{tab === 'availability' && <AvailabilityTab />}</TabsContent>
      <TabsContent value="reservations" className="mt-0">
        {tab === 'reservations' && <ReservationsTab canEdit={canEdit} onOpenSource={setSource} />}
      </TabsContent>
      <TabsContent value="pick-lists" className="mt-0">
        {tab === 'pick-lists' && <PickListsTab canEdit={canEdit} openId={searchParams.get('pl')} onOpen={openPick} createForSo={searchParams.get('newPick')} />}
      </TabsContent>
      <TabsContent value="settings" className="mt-0">{tab === 'settings' && <SettingsCard canEdit={can('inventory', 'edit')} />}</TabsContent>
      {source && <ReserveDialog sourceType={source.sourceType} sourceId={source.sourceId} onClose={() => setSource(null)} />}
    </Tabs>
  );
}
