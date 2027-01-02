/**
 * Saldo Lot & Rak: kuantitas per item × gudang × rak × lot, dan stok item ber-lot / gudang ber-rak yang belum
 * dialokasikan (stok gudang − Σ saldo rak/lot). Dari sini bisa melacak lot, pindah rak, dan mencatat saldo awal.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { ArrowRightLeft, Download, History, ListChecks, PackagePlus } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { exportToExcel } from '@/lib/exportExcel';
import { todayIso } from '@/lib/dates';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { DataTable, RowActions, StatusBadge } from '@/components/shared';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import BinTransferDialog from './BinTransferDialog';
import OpeningDialog from './OpeningDialog';
import { LB_BASE, daysLabel, expiryTone, num, qty, useBins, useDebounced, useLbSettings, type StockResult, type StockRow } from './common';

export default function StockTab({ canEdit, onTrace, onOpenPending }: {
  canEdit: boolean;
  onTrace: (lotId: string) => void;
  onOpenPending: (warehouseId: string, search: string) => void;
}) {
  const { t } = useTranslation('lotbin');
  const { data: settings } = useLbSettings();
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState('');
  const [binId, setBinId] = useState('');
  const [searchInput, setSearchInput] = useState('');
  const search = useDebounced(searchInput.trim());
  const [expiringOnly, setExpiringOnly] = useState(false);
  const [transfer, setTransfer] = useState<{ open: boolean; preset?: StockRow }>({ open: false });
  const [opening, setOpening] = useState<{ open: boolean; itemId?: string; warehouseId?: string }>({ open: false });
  const { data: bins } = useBins(warehouseId ? warehouseId : null, false);
  const warn = settings?.expiryWarningDays ?? 30;

  const params = {
    warehouseId: warehouseId || undefined,
    binId: binId || undefined,
    search: search || undefined,
    expiringWithin: expiringOnly ? warn : undefined,
  };
  const query = useQuery({
    queryKey: ['lotbin', 'stock', params],
    queryFn: async () => (await api.get<StockResult>(`${LB_BASE}/stock`, { params })).data,
    placeholderData: keepPreviousData,
  });
  const rows = query.data?.data ?? [];
  const unallocated = query.data?.unallocated ?? [];

  const columns = useMemo<ColumnDef<StockRow>[]>(
    () => [
      {
        id: 'item',
        header: t('stock.cols.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.itemName}</p>
            <p className="text-xs text-muted-foreground">{row.original.itemCode}</p>
          </div>
        ),
      },
      {
        id: 'location',
        header: t('stock.cols.location'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p>{row.original.binCode ?? <span className="text-muted-foreground">{t('lines.noBin')}</span>}{row.original.zone ? <span className="text-xs text-muted-foreground"> · {row.original.zone}</span> : null}</p>
            <p className="text-xs text-muted-foreground">{row.original.warehouseName}</p>
          </div>
        ),
      },
      {
        id: 'lot',
        header: t('stock.cols.lot'),
        cell: ({ row }) => {
          const r = row.original;
          if (!r.lotId) return <span className="text-muted-foreground">—</span>;
          return (
            <div className="min-w-0">
              <p className="font-medium">{r.lotNumber}</p>
              {r.expiryDate && (
                <p className="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
                  {formatDate(r.expiryDate)}
                  {r.daysLeft != null && <StatusBadge status="expiry" tone={expiryTone(r.daysLeft, warn)} label={daysLabel(t, r.daysLeft)} />}
                </p>
              )}
            </div>
          );
        },
      },
      { id: 'qty', header: t('stock.cols.quantity'), meta: { align: 'right' },
        cell: ({ row }) => (
          <span className={`num font-medium ${num(row.original.quantity) < 0 ? 'text-danger-text' : ''}`}>{qty(row.original.quantity)} {row.original.unit}</span>
        ) },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => (
          <RowActions label={`${row.original.itemName} ${row.original.binCode ?? ''}`} actions={[
            { label: t('stock.trace'), icon: History, hidden: !row.original.lotId, onSelect: () => onTrace(row.original.lotId!) },
            { label: t('stock.move'), icon: ArrowRightLeft, hidden: !canEdit || !row.original.binId || num(row.original.quantity) <= 0,
              onSelect: () => setTransfer({ open: true, preset: row.original }) },
          ]} />
        ),
      },
    ],
    [t, warn, canEdit, onTrace],
  );

  const exportExcel = () => {
    void exportToExcel(rows.map((r) => ({
      [t('stock.cols.itemCode')]: r.itemCode,
      [t('stock.cols.item')]: r.itemName,
      [t('stock.cols.warehouse')]: r.warehouseName,
      [t('stock.cols.bin')]: r.binCode ?? '',
      [t('stock.cols.zone')]: r.zone ?? '',
      [t('stock.cols.lot')]: r.lotNumber ?? '',
      [t('stock.cols.mfgDate')]: r.mfgDate ?? '',
      [t('stock.cols.expiryDate')]: r.expiryDate ?? '',
      [t('stock.cols.daysLeft')]: r.daysLeft ?? '',
      [t('stock.cols.quantity')]: num(r.quantity),
      [t('stock.cols.unit')]: r.unit,
    })), `Saldo-Lot-Rak_${todayIso()}`);
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        <div className="w-56">
          <Select value={warehouseId || NONE_VALUE} onValueChange={(v) => { setWarehouseId(v === NONE_VALUE ? '' : v); setBinId(''); }}>
            <SelectTrigger aria-label={t('stock.warehouse')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE_VALUE}>{t('stock.allWarehouses')}</SelectItem>
              {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
            </SelectContent>
          </Select>
        </div>
        {warehouseId && (bins?.length ?? 0) > 0 && (
          <div className="w-44">
            <Select value={binId || NONE_VALUE} onValueChange={(v) => setBinId(v === NONE_VALUE ? '' : v)}>
              <SelectTrigger aria-label={t('stock.bin')}><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectItem value={NONE_VALUE}>{t('stock.allBins')}</SelectItem>
                {(bins ?? []).map((b) => <SelectItem key={b.id} value={b.id}>{b.code}</SelectItem>)}
              </SelectContent>
            </Select>
          </div>
        )}
        <Input className="w-64" value={searchInput} onChange={(e) => setSearchInput(e.target.value)} placeholder={t('stock.searchPlaceholder')} aria-label={t('common.search')} />
        <label className="flex items-center gap-2 text-sm">
          <Switch checked={expiringOnly} onCheckedChange={(v: boolean) => setExpiringOnly(v)} />
          {t('stock.expiringOnly', { days: warn })}
        </label>
        <div className="ml-auto flex flex-wrap gap-2">
          {canEdit && <Button variant="outline" onClick={() => setOpening({ open: true })}><PackagePlus aria-hidden />{t('stock.opening')}</Button>}
          {canEdit && <Button variant="outline" onClick={() => setTransfer({ open: true })}><ArrowRightLeft aria-hidden />{t('stock.move')}</Button>}
          <Button variant="outline" onClick={exportExcel} disabled={rows.length === 0}><Download aria-hidden />{t('common.exportExcel')}</Button>
        </div>
      </div>

      <DataTable
        label={t('stock.tableLabel')}
        columns={columns}
        data={rows}
        getRowId={(r) => `${r.itemId}-${r.warehouseId}-${r.binId ?? '-'}-${r.lotId ?? '-'}`}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => r.lotId && onTrace(r.lotId)}
        pageSize={50}
        empty={{ title: t('stock.empty.title'), description: t('stock.empty.description') }}
      />

      {unallocated.length > 0 && (
        <Card>
          <CardHeader>
            <CardTitle className="text-base">{t('stock.unallocated.title')} <span className="text-muted-foreground">({unallocated.length})</span></CardTitle>
          </CardHeader>
          <CardContent className="space-y-2">
            <p className="text-sm text-muted-foreground">{t('stock.unallocated.hint')}</p>
            <div className="overflow-x-auto rounded-md border border-border">
              <table className="w-full text-sm">
                <thead className="bg-muted/50">
                  <tr>
                    <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('stock.cols.item')}</th>
                    <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('stock.cols.warehouse')}</th>
                    <th className="px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('stock.unallocated.stock')}</th>
                    <th className="px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('stock.unallocated.allocated')}</th>
                    <th className="px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('stock.unallocated.difference')}</th>
                    <th className="px-2 py-1.5"><span className="sr-only">{t('common.actions')}</span></th>
                  </tr>
                </thead>
                <tbody>
                  {unallocated.map((u) => (
                    <tr key={`${u.itemId}-${u.warehouseId}`} className="border-t border-border">
                      <td className="px-2 py-1.5">{u.itemName}<span className="block text-xs text-muted-foreground">{u.itemCode}</span></td>
                      <td className="px-2 py-1.5">{u.warehouseName}</td>
                      <td className="num px-2 py-1.5 text-right">{qty(u.stock)} {u.unit}</td>
                      <td className="num px-2 py-1.5 text-right">{qty(u.allocated)}</td>
                      <td className={`num px-2 py-1.5 text-right font-medium ${num(u.unallocated) < 0 ? 'text-danger-text' : 'text-warning-text'}`}>{qty(u.unallocated)}</td>
                      <td className="px-2 py-1 text-right">
                        <span className="inline-flex flex-wrap justify-end gap-1">
                          <Button size="sm" variant="ghost" onClick={() => onOpenPending(u.warehouseId, u.itemCode)}><ListChecks aria-hidden />{t('stock.unallocated.movements')}</Button>
                          {canEdit && (
                            <Button size="sm" variant="ghost" onClick={() => setOpening({ open: true, itemId: u.itemId, warehouseId: u.warehouseId })}>
                              <PackagePlus aria-hidden />{t('stock.opening')}
                            </Button>
                          )}
                        </span>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </CardContent>
        </Card>
      )}

      {transfer.open && <BinTransferDialog preset={transfer.preset} onClose={() => setTransfer({ open: false })} />}
      {opening.open && <OpeningDialog itemId={opening.itemId} warehouseId={opening.warehouseId} canEdit={canEdit} onClose={() => setOpening({ open: false })} />}
    </div>
  );
}
