/**
 * Pindai Gudang (/warehouse-scan): kerja gudang dengan pemindai USB/Bluetooth atau kamera HP. Tab di ?tab= (check |
 * putaway | move | pick | count); ?pick=<id> dan ?count=<id> membuka pekerjaan. Perubahan stok memakai API modul
 * asalnya (Lot & Rak, pick list, Hitung Siklus) dengan validasi dan hak akses masing-masing.
 */
import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { can } from '@/lib/permissions';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { PageHeader } from '@/components/shared';
import CheckTab from '@/components/barcode/CheckTab';
import CountTab from '@/components/barcode/CountTab';
import MoveTab from '@/components/barcode/MoveTab';
import PickTab from '@/components/barcode/PickTab';
import PutawayTab from '@/components/barcode/PutawayTab';
import { NONE_VALUE } from '@/components/sales/dialog-classes-b';
import { useWarehouseOptions } from '@/components/toll/common';

const TABS = ['check', 'putaway', 'move', 'pick', 'count'] as const;
type Tab = (typeof TABS)[number];
const WAREHOUSE_KEY = 'erp_scan_warehouse';

export default function WarehouseScan() {
  const { t } = useTranslation('barcode');
  const [searchParams, setSearchParams] = useSearchParams();
  const canEdit = can('inventory', 'edit');
  // Tab yang pasti ditolak server tidak ditawarkan.
  const tabs = TABS.filter((k) => (k === 'move' ? canEdit : k === 'count' ? can('stock_opname', 'view') : true));
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && tabs.includes(rawTab) ? rawTab : 'check';
  const { data: warehouses } = useWarehouseOptions();
  const [stored, setStored] = useState(() => localStorage.getItem(WAREHOUSE_KEY) ?? '');
  const warehouseId = warehouses?.some((w) => w.value === stored) ? stored : '';
  const chooseWarehouse = (v: string) => {
    const next = v === NONE_VALUE ? '' : v;
    setStored(next);
    localStorage.setItem(WAREHOUSE_KEY, next);
  };
  const open = (target: Tab, id: string | null) => setSearchParams(id ? { tab: target, [target]: id } : { tab: target });

  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'check' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {tabs.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <div className="mx-auto mb-4 max-w-2xl">
        <Select value={warehouseId || NONE_VALUE} onValueChange={chooseWarehouse}>
          <SelectTrigger aria-label={t('fields.warehouse')} className="h-11 sm:w-64"><SelectValue /></SelectTrigger>
          <SelectContent>
            <SelectItem value={NONE_VALUE}>{t('fields.allWarehouses')}</SelectItem>
            {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
          </SelectContent>
        </Select>
      </div>
      <TabsContent value="check" className="mt-0">{tab === 'check' && <CheckTab onOpenPick={(id) => open('pick', id)} onOpenCount={(id) => open('count', id)} />}</TabsContent>
      <TabsContent value="putaway" className="mt-0">{tab === 'putaway' && <PutawayTab warehouseId={warehouseId} canEdit={canEdit} />}</TabsContent>
      <TabsContent value="move" className="mt-0">{tab === 'move' && <MoveTab warehouseId={warehouseId} />}</TabsContent>
      <TabsContent value="pick" className="mt-0">
        {tab === 'pick' && <PickTab warehouseId={warehouseId} openId={searchParams.get('pick')} onOpen={(id) => open('pick', id)} canEdit={canEdit || can('delivery_order', 'edit')} />}
      </TabsContent>
      <TabsContent value="count" className="mt-0">
        {tab === 'count' && <CountTab warehouseId={warehouseId} openId={searchParams.get('count')} onOpen={(id) => open('count', id)} canEdit={can('stock_opname', 'edit')} />}
      </TabsContent>
    </Tabs>
  );
}
