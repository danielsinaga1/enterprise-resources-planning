/**
 * Lot & Rak (/lot-bin); tab di ?tab= (stock | pending | expiry | transfers | master), ?lot=<id> membuka pelacakan lot.
 * Saldo per rak & lot dicatat lewat alokasi gerakan stok: penyimpanan barang masuk, pengambilan barang keluar (FEFO),
 * pindah rak, dan saldo awal. Hak akses mengikuti modul Stok & Gudang (inventory).
 */
import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle } from 'lucide-react';
import api from '@/lib/api';
import { can, cap } from '@/lib/permissions';
import { Button } from '@/components/ui/button';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import StockTab from '@/components/lotbin/StockTab';
import PendingTab from '@/components/lotbin/PendingTab';
import ExpiryTab from '@/components/lotbin/ExpiryTab';
import TransfersTab from '@/components/lotbin/TransfersTab';
import MasterTab, { type MasterSection } from '@/components/lotbin/MasterTab';
import TraceDialog from '@/components/lotbin/TraceDialog';
import { LB_BASE, useLbSettings, type PendingResult } from '@/components/lotbin/common';

const TABS = ['stock', 'pending', 'expiry', 'transfers', 'master'] as const;
type Tab = (typeof TABS)[number];

export default function LotBin() {
  const { t } = useTranslation('lotbin');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'stock';
  const lotId = searchParams.get('lot');
  const [masterSection, setMasterSection] = useState<MasterSection>('settings');
  const [pendingInitial, setPendingInitial] = useState<{ warehouseId?: string; search?: string } | undefined>(undefined);

  const canEdit = can('inventory', 'edit');
  const canCancel = canEdit && cap('doc.cancel');
  const { data: settings } = useLbSettings();
  const { data: pending } = useQuery({
    queryKey: ['lotbin', 'pending', 'counts'],
    queryFn: async () => (await api.get<PendingResult>(`${LB_BASE}/pending`)).data,
    enabled: !!settings?.isEnabled,
  });
  const pendingCount = (pending?.counts?.in ?? 0) + (pending?.counts?.out ?? 0);

  const update = (patch: Record<string, string | null>) => {
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev);
      Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
      if (next.get('tab') === 'stock') next.delete('tab');
      return next;
    });
  };
  const changeTab = (value: string) => {
    if (value !== 'pending') setPendingInitial(undefined);
    setSearchParams(value === 'stock' ? {} : { tab: value });
  };
  const openTrace = (id: string) => update({ lot: id });

  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => (
            <TabsTrigger key={k} value={k}>
              {t(`page.tabs.${k}`)}
              {k === 'pending' && pendingCount > 0 && (
                <span className="ml-1.5 rounded-full bg-warning px-1.5 text-xs text-warning-foreground">{pendingCount}</span>
              )}
            </TabsTrigger>
          ))}
        </TabsList>
      </PageHeader>

      {settings && !settings.isEnabled && tab !== 'master' && (
        <div className="mb-3 flex flex-wrap items-center gap-2 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <AlertTriangle className="size-4 shrink-0" aria-hidden />
          <span className="flex-1">{t('page.notEnabled')}</span>
          {canEdit && <Button size="sm" variant="outline" onClick={() => { setMasterSection('settings'); changeTab('master'); }}>{t('page.openSettings')}</Button>}
        </div>
      )}

      <TabsContent value="stock" className="mt-0">
        {tab === 'stock' && (
          <StockTab canEdit={canEdit} onTrace={openTrace}
            onOpenPending={(warehouseId, search) => { setPendingInitial({ warehouseId, search }); setSearchParams({ tab: 'pending' }); }} />
        )}
      </TabsContent>
      <TabsContent value="pending" className="mt-0">
        {tab === 'pending' && <PendingTab canEdit={canEdit} initial={pendingInitial} />}
      </TabsContent>
      <TabsContent value="expiry" className="mt-0">
        {tab === 'expiry' && <ExpiryTab onTrace={openTrace} />}
      </TabsContent>
      <TabsContent value="transfers" className="mt-0">
        {tab === 'transfers' && <TransfersTab canEdit={canEdit} canCancel={canCancel} />}
      </TabsContent>
      <TabsContent value="master" className="mt-0">
        {tab === 'master' && <MasterTab canEdit={canEdit} section={masterSection} onSection={setMasterSection} onTrace={openTrace} />}
      </TabsContent>

      {lotId && <TraceDialog key={lotId} lotId={lotId} canEdit={canEdit} onClose={() => update({ lot: null })} onOpenLot={openTrace} />}
    </Tabs>
  );
}
