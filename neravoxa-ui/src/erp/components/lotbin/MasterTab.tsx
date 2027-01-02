/**
 * Master Lot & Rak: pengaturan (aktif, tanggal mulai, batas peringatan kedaluwarsa), rak per gudang, item yang dilacak
 * per lot (+ kedaluwarsa & umur simpan), dan daftar lot.
 */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { History, Pencil, Plus } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, DateInput, Field, FilterBar, RowActions, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import { LB_BASE, daysLabel, errorMessage, expiryTone, num, qty, useBins, useLbSettings, type Bin, type ItemSetting, type Lot } from './common';

const SECTIONS = ['settings', 'bins', 'items', 'lots'] as const;
export type MasterSection = (typeof SECTIONS)[number];

export default function MasterTab({ canEdit, section, onSection, onTrace }: {
  canEdit: boolean;
  section: MasterSection;
  onSection: (s: MasterSection) => void;
  onTrace: (lotId: string) => void;
}) {
  const { t } = useTranslation('lotbin');
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('master.sectionsLabel')}>
        {SECTIONS.map((s) => (
          <button key={s} type="button" aria-pressed={section === s} onClick={() => onSection(s)}
            className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors',
              section === s ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
            {t(`master.sections.${s}`)}
          </button>
        ))}
      </div>
      {section === 'settings' && <SettingsSection canEdit={canEdit} />}
      {section === 'bins' && <BinsSection canEdit={canEdit} />}
      {section === 'items' && <ItemsSection canEdit={canEdit} />}
      {section === 'lots' && <LotsSection canEdit={canEdit} onTrace={onTrace} />}
    </div>
  );
}

// ───────────────────────────── pengaturan ─────────────────────────────

function SettingsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const { data } = useLbSettings();
  const [f, setF] = useState({ isEnabled: false, startDate: '', expiryWarningDays: '30' });
  const [error, setError] = useState('');
  useEffect(() => {
    if (!data) return;
    setF({ isEnabled: data.isEnabled, startDate: data.startDate ?? '', expiryWarningDays: String(data.expiryWarningDays) });
  }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${LB_BASE}/settings`, {
      isEnabled: f.isEnabled, startDate: f.startDate || null, expiryWarningDays: f.expiryWarningDays ? Number(f.expiryWarningDays) : null,
    }),
    onSuccess: () => {
      toast.success(t('master.settings.saved'));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  return (
    <div className="grid gap-4 lg:grid-cols-[2fr_3fr]">
      <Card>
        <CardHeader><CardTitle className="text-base">{t('master.settings.title')}</CardTitle></CardHeader>
        <CardContent className="space-y-4">
          <fieldset disabled={!canEdit} className="grid gap-3">
            <label className="flex items-center gap-3">
              <Switch checked={f.isEnabled} onCheckedChange={(v: boolean) => setF({ ...f, isEnabled: v })} disabled={!canEdit} />
              <span className="text-sm">{t('master.settings.enabled')}</span>
            </label>
            <Field label={t('master.settings.startDate')} required={f.isEnabled} hint={t('master.settings.startDateHint')}>
              <DateInput value={f.startDate} onChange={(v) => setF({ ...f, startDate: v })} />
            </Field>
            <Field label={t('master.settings.warningDays')} hint={t('master.settings.warningDaysHint')}>
              <NumberInput min={1} max={3650} step={1} value={f.expiryWarningDays} onChange={(e) => setF({ ...f, expiryWarningDays: e.target.value })} />
            </Field>
          </fieldset>
          {data && (
            <p className="text-sm text-muted-foreground">{t('master.settings.summary', { items: data.trackedItems, warehouses: data.binWarehouses })}</p>
          )}
          <FormError message={error} />
          {canEdit && (
            <div className="flex justify-end">
              <Button onClick={() => save.mutate()} disabled={save.isPending || (f.isEnabled && !f.startDate)}>
                {save.isPending ? t('common.saving') : t('common.save')}
              </Button>
            </div>
          )}
        </CardContent>
      </Card>
      <Card>
        <CardHeader><CardTitle className="text-base">{t('master.settings.howTitle')}</CardTitle></CardHeader>
        <CardContent>
          <ol className="list-decimal space-y-1.5 pl-5 text-sm text-muted-foreground">
            {(['bins', 'items', 'opening', 'putaway', 'picking', 'move', 'reports'] as const).map((k) => <li key={k}>{t(`master.settings.how.${k}`)}</li>)}
          </ol>
        </CardContent>
      </Card>
    </div>
  );
}

// ───────────────────────────── rak ─────────────────────────────

function BinsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('lotbin');
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState('');
  const { data, isLoading, error, refetch } = useBins(warehouseId || undefined, false);
  const [editing, setEditing] = useState<{ open: boolean; row: Bin | null }>({ open: false, row: null });

  const columns = useMemo<ColumnDef<Bin>[]>(
    () => [
      {
        id: 'code',
        header: t('master.bins.code'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="font-medium">{row.original.code}</p>
            {row.original.name && <p className="truncate text-xs text-muted-foreground">{row.original.name}</p>}
          </div>
        ),
      },
      { id: 'warehouse', header: t('master.bins.warehouse'), cell: ({ row }) => row.original.warehouseName },
      { id: 'zone', header: t('master.bins.zone'), meta: { hideBelow: 'sm' }, cell: ({ row }) => row.original.zone ?? '—' },
      { id: 'qty', header: t('master.bins.quantity'), meta: { align: 'right', hideBelow: 'md' }, cell: ({ row }) => <span className="num">{qty(row.original.quantity)}</span> },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => row.original.isActive
          ? <StatusBadge status="Active" label={t('master.bins.active')} tone="success" />
          : <StatusBadge status="Inactive" label={t('master.bins.inactive')} tone="neutral" />,
      },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => <RowActions label={row.original.code} actions={[{ label: t('master.bins.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing({ open: true, row: row.original }) }]} />,
      },
    ],
    [t, canEdit],
  );

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-3">
        <div className="w-56">
          <Select value={warehouseId || NONE_VALUE} onValueChange={(v) => setWarehouseId(v === NONE_VALUE ? '' : v)}>
            <SelectTrigger aria-label={t('master.bins.warehouse')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE_VALUE}>{t('stock.allWarehouses')}</SelectItem>
              {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
            </SelectContent>
          </Select>
        </div>
        <p className="flex-1 text-sm text-muted-foreground">{t('master.bins.description')}</p>
        {canEdit && <Button onClick={() => setEditing({ open: true, row: null })}><Plus aria-hidden />{t('master.bins.create')}</Button>}
      </div>
      <DataTable label={t('master.bins.tableLabel')} columns={columns} data={data} getRowId={(r) => r.id} loading={isLoading} error={error}
        onRetry={() => refetch()} onRowClick={canEdit ? (r) => setEditing({ open: true, row: r }) : undefined} pageSize={50}
        empty={{ title: t('master.bins.empty') }} />
      {editing.open && <BinDialog row={editing.row} defaultWarehouseId={warehouseId} onClose={() => setEditing({ open: false, row: null })} />}
    </div>
  );
}

function BinDialog({ row, defaultWarehouseId, onClose }: { row: Bin | null; defaultWarehouseId: string; onClose: () => void }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouseOptions();
  const [f, setF] = useState({
    warehouseId: row?.warehouseId ?? defaultWarehouseId,
    code: row?.code ?? '',
    name: row?.name ?? '',
    zone: row?.zone ?? '',
    sortOrder: row ? String(row.sortOrder) : '',
    isActive: row?.isActive ?? true,
  });
  const [again, setAgain] = useState(false);
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, sortOrder: f.sortOrder ? Number(f.sortOrder) : null };
      return row ? api.put<Bin>(`${LB_BASE}/bins/${row.id}`, body) : api.post<Bin>(`${LB_BASE}/bins`, body);
    },
    onSuccess: (res) => {
      toast.success(t('master.bins.saved', { code: res.data.code }));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      if (!row && again) {
        setF((prev) => ({ ...prev, code: '', name: '' }));
        setError('');
      } else {
        onClose();
      }
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row ? t('master.bins.editTitle', { code: row.code }) : t('master.bins.create')}</DialogTitle>
          <DialogDescription>{t('master.bins.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('master.bins.warehouse')} required className="sm:col-span-2">
              {(control) => (
                <Select value={f.warehouseId} disabled={!!row} onValueChange={(v) => setF({ ...f, warehouseId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('opening.warehousePlaceholder')} /></SelectTrigger>
                  <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('master.bins.code')} required hint={t('master.bins.codeHint')}>
              <Input value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} placeholder="A-01-02" />
            </Field>
            <Field label={t('master.bins.name')}><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
            <Field label={t('master.bins.zone')} hint={t('master.bins.zoneHint')}><Input value={f.zone} onChange={(e) => setF({ ...f, zone: e.target.value })} /></Field>
            <Field label={t('master.bins.sortOrder')}><NumberInput min={0} step={1} value={f.sortOrder} onChange={(e) => setF({ ...f, sortOrder: e.target.value })} /></Field>
            <label className="flex items-center gap-3">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
              <span className="text-sm">{t('master.bins.active')}</span>
            </label>
            {!row && (
              <label className="flex items-center gap-3">
                <Switch checked={again} onCheckedChange={(v: boolean) => setAgain(v)} />
                <span className="text-sm">{t('master.bins.createAnother')}</span>
              </label>
            )}
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.warehouseId || !f.code.trim() || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── item ─────────────────────────────

const ITEM_FILTERS = ['tracked'] as const;

function ItemsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('lotbin');
  const list = useListState({ filters: ITEM_FILTERS });
  const [editing, setEditing] = useState<ItemSetting | null>(null);
  const query = useQuery({
    queryKey: ['lotbin', 'items', list.params],
    queryFn: async () => (await api.get<Paginated<ItemSetting>>(`${LB_BASE}/items`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });

  const columns = useMemo<ColumnDef<ItemSetting>[]>(
    () => [
      {
        id: 'item',
        header: t('master.items.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.name}</p>
            <p className="text-xs text-muted-foreground">{row.original.code} · {row.original.unit}</p>
          </div>
        ),
      },
      {
        id: 'tracking',
        header: t('master.items.tracking'),
        cell: ({ row }) => {
          const r = row.original;
          if (!r.trackLots) return <span className="text-muted-foreground">{t('master.items.notTracked')}</span>;
          return (
            <span className="inline-flex flex-wrap items-center gap-1.5">
              <StatusBadge status="lot" label={t('master.items.lots')} tone="info" />
              {r.trackExpiry && <StatusBadge status="expiry" label={t('master.items.expiry')} tone="warning" />}
              {r.shelfLifeDays != null && <span className="text-xs text-muted-foreground">{t('master.items.shelfLifeShort', { days: r.shelfLifeDays })}</span>}
            </span>
          );
        },
      },
      { id: 'lots', header: t('master.items.lotCount'), meta: { align: 'right', hideBelow: 'sm' }, cell: ({ row }) => <span className="num">{row.original.lotCount}</span> },
      { id: 'stock', header: t('master.items.stock'), meta: { align: 'right', hideBelow: 'md' },
        cell: ({ row }) => <span className="num">{qty(row.original.currentStock)} {row.original.unit}</span> },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => <RowActions label={row.original.name} actions={[{ label: t('master.items.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing(row.original) }]} />,
      },
    ],
    [t, canEdit],
  );

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('master.items.description')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('master.items.searchPlaceholder')}
        status={{ key: 'tracked', label: t('master.items.tracking'), allLabel: t('master.items.allItems'),
          options: [{ value: 'true', label: t('master.items.trackedOnly') }] }} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('master.items.tableLabel')}
        itemLabel={t('master.items.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('master.items.empty') }}
      />
      {editing && <ItemDialog row={editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function ItemDialog({ row, onClose }: { row: ItemSetting; onClose: () => void }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const [f, setF] = useState({ trackLots: row.trackLots, trackExpiry: row.trackExpiry, shelfLifeDays: row.shelfLifeDays == null ? '' : String(row.shelfLifeDays) });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.put(`${LB_BASE}/items/${row.id}`, {
      trackLots: f.trackLots, trackExpiry: f.trackLots && f.trackExpiry, shelfLifeDays: f.shelfLifeDays ? Number(f.shelfLifeDays) : null,
    }),
    onSuccess: () => {
      toast.success(t('master.items.saved'));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const turningOn = f.trackLots && !row.trackLots;
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row.name}</DialogTitle>
          <DialogDescription>{row.code} · {row.unit}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <label className="flex items-center gap-3">
            <Switch checked={f.trackLots} onCheckedChange={(v: boolean) => setF({ ...f, trackLots: v, trackExpiry: v && f.trackExpiry })} />
            <span className="text-sm">{t('master.items.trackLots')}</span>
          </label>
          <label className="flex items-center gap-3">
            <Switch checked={f.trackExpiry} disabled={!f.trackLots} onCheckedChange={(v: boolean) => setF({ ...f, trackExpiry: v })} />
            <span className="text-sm">{t('master.items.trackExpiry')}</span>
          </label>
          <Field label={t('master.items.shelfLife')} hint={t('master.items.shelfLifeHint')}>
            <NumberInput min={1} step={1} value={f.shelfLifeDays} disabled={!f.trackLots} onChange={(e) => setF({ ...f, shelfLifeDays: e.target.value })} />
          </Field>
          {turningOn && num(row.currentStock) > 0 && <p className="text-sm text-warning-text">{t('master.items.turnOnHint')}</p>}
          {!f.trackLots && row.trackLots && <p className="text-sm text-warning-text">{t('master.items.turnOffHint')}</p>}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── lot ─────────────────────────────

const LOT_FILTERS = ['withStock'] as const;

function LotsSection({ canEdit, onTrace }: { canEdit: boolean; onTrace: (lotId: string) => void }) {
  const { t } = useTranslation('lotbin');
  const { data: settings } = useLbSettings();
  const warn = settings?.expiryWarningDays ?? 30;
  const list = useListState({ filters: LOT_FILTERS });
  const [editing, setEditing] = useState<{ open: boolean; row: Lot | null }>({ open: false, row: null });
  const query = useQuery({
    queryKey: ['lotbin', 'lots', list.params],
    queryFn: async () => (await api.get<Paginated<Lot>>(`${LB_BASE}/lots`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });

  const columns = useMemo<ColumnDef<Lot>[]>(
    () => [
      {
        id: 'lot',
        header: t('master.lots.lotNumber'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="font-medium">{row.original.lotNumber}</p>
            <p className="truncate text-xs text-muted-foreground">{row.original.itemName} · {row.original.itemCode}</p>
          </div>
        ),
      },
      { id: 'mfg', header: t('master.lots.mfgDate'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap' },
        cell: ({ row }) => (row.original.mfgDate ? formatDate(row.original.mfgDate) : '—') },
      {
        id: 'expiry',
        header: t('master.lots.expiryDate'),
        cell: ({ row }) => row.original.expiryDate ? (
          <span className="inline-flex flex-wrap items-center gap-1.5">
            <span className="num whitespace-nowrap">{formatDate(row.original.expiryDate)}</span>
            {row.original.daysLeft != null && num(row.original.quantity) > 0 && (
              <StatusBadge status="expiry" tone={expiryTone(row.original.daysLeft, warn)} label={daysLabel(t, row.original.daysLeft)} />
            )}
          </span>
        ) : '—',
      },
      { id: 'qty', header: t('master.lots.quantity'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{qty(row.original.quantity)} {row.original.unit}</span> },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => (
          <RowActions label={row.original.lotNumber} actions={[
            { label: t('stock.trace'), icon: History, onSelect: () => onTrace(row.original.id) },
            { label: t('master.lots.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing({ open: true, row: row.original }) },
          ]} />
        ),
      },
    ],
    [t, warn, canEdit, onTrace],
  );

  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('master.lots.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing({ open: true, row: null })}><Plus aria-hidden />{t('master.lots.create')}</Button> : undefined}>
        <label className="flex items-center gap-2 text-sm">
          <Switch checked={list.filters.withStock === 'true'} onCheckedChange={(v: boolean) => list.setFilter('withStock', v ? 'true' : '')} />
          {t('master.lots.withStock')}
        </label>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('master.lots.tableLabel')}
        itemLabel={t('master.lots.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onTrace(r.id)}
        empty={{ title: t('master.lots.empty.title'), description: t('master.lots.empty.description') }}
      />
      {editing.open && <LotDialog row={editing.row} onClose={() => setEditing({ open: false, row: null })} />}
    </div>
  );
}

function LotDialog({ row, onClose }: { row: Lot | null; onClose: () => void }) {
  const { t } = useTranslation('lotbin');
  const queryClient = useQueryClient();
  const { data: tracked } = useQuery({
    queryKey: ['lotbin', 'items', 'tracked-options'],
    queryFn: async () => (await api.get<Paginated<ItemSetting>>(`${LB_BASE}/items`, { params: { tracked: true, limit: 500 } })).data.data,
    enabled: !row,
  });
  const [f, setF] = useState({
    itemId: row?.itemId ?? '',
    lotNumber: row?.lotNumber ?? '',
    mfgDate: row?.mfgDate ?? '',
    expiryDate: row?.expiryDate ?? '',
    notes: row?.notes ?? '',
  });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, mfgDate: f.mfgDate || null, expiryDate: f.expiryDate || null, notes: f.notes || null };
      return row ? api.put<Lot>(`${LB_BASE}/lots/${row.id}`, body) : api.post<Lot>(`${LB_BASE}/lots`, body);
    },
    onSuccess: (res) => {
      toast.success(t('master.lots.saved', { lot: res.data.lotNumber }));
      queryClient.invalidateQueries({ queryKey: ['lotbin'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const options = (tracked ?? []).map((i) => ({ value: i.id, label: `${i.code} · ${i.name}`, hint: i.trackExpiry ? t('master.items.expiry') : undefined }));
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row ? t('master.lots.editTitle', { lot: row.lotNumber }) : t('master.lots.create')}</DialogTitle>
          <DialogDescription>{row ? `${row.itemName} · ${row.itemCode}` : t('master.lots.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {!row && (
            <ComboboxField label={t('master.lots.item')} required value={f.itemId} options={options} onChange={(v) => setF({ ...f, itemId: v })}
              placeholder={options.length === 0 ? t('master.lots.noTrackedItems') : t('opening.itemPlaceholder')} />
          )}
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('master.lots.lotNumber')} required className="sm:col-span-2">
              <Input value={f.lotNumber} disabled={!!row} onChange={(e) => setF({ ...f, lotNumber: e.target.value })} />
            </Field>
            <Field label={t('master.lots.mfgDate')}><DateInput value={f.mfgDate} onChange={(v) => setF({ ...f, mfgDate: v })} /></Field>
            <Field label={t('master.lots.expiryDate')} hint={!row ? t('lines.expiryHint') : undefined}><DateInput value={f.expiryDate} onChange={(v) => setF({ ...f, expiryDate: v })} /></Field>
            <Field label={t('common.notes')} className="sm:col-span-2"><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.itemId || !f.lotNumber.trim() || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
