/**
 * Master Kawasan Berikat: profil penyelenggara & gudang berikat, jenis dokumen pabean, dan kelompok barang KB per item
 * (bahan baku/penolong, barang jadi, sisa & scrap, mesin, peralatan) beserta pos tarif (HS).
 */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, DateInput, Field, FilterBar, RowActions, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import { CATEGORIES, KB_BASE, errorMessage, qty, useDocTypes, useKbSettings, type Category, type DocType, type Direction, type Num } from './common';

const SECTIONS = ['settings', 'items', 'types'] as const;
type Section = (typeof SECTIONS)[number];

export default function MasterTab({ canEdit, section, onSection }: { canEdit: boolean; section: Section; onSection: (s: Section) => void }) {
  const { t } = useTranslation('bonded');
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
      {section === 'items' && <ItemsSection canEdit={canEdit} />}
      {section === 'types' && <TypesSection canEdit={canEdit} />}
    </div>
  );
}

export type MasterSection = Section;

// ───────────────────────────── profil ─────────────────────────────

function SettingsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const { data } = useKbSettings();
  const [f, setF] = useState({ isEnabled: false, operatorName: '', licenseNumber: '', licenseDate: '', customsOffice: '', startDate: '', allWarehousesBonded: true });
  const [warehouseIds, setWarehouseIds] = useState<Set<string>>(new Set());
  const [error, setError] = useState('');
  useEffect(() => {
    if (!data) return;
    setF({
      isEnabled: data.isEnabled,
      operatorName: data.operatorName ?? '',
      licenseNumber: data.licenseNumber ?? '',
      licenseDate: data.licenseDate ?? '',
      customsOffice: data.customsOffice ?? '',
      startDate: data.startDate ?? '',
      allWarehousesBonded: data.allWarehousesBonded,
    });
    setWarehouseIds(new Set(data.warehouses.filter((w) => w.isBonded).map((w) => w.id)));
  }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${KB_BASE}/settings`, { ...f, licenseDate: f.licenseDate || null, startDate: f.startDate || null, warehouseIds: [...warehouseIds] }),
    onSuccess: () => {
      toast.success(t('master.settings.saved'));
      queryClient.invalidateQueries({ queryKey: ['bonded'] });
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const set = <K extends keyof typeof f>(k: K, v: (typeof f)[K]) => setF((prev) => ({ ...prev, [k]: v }));

  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('master.settings.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-4">
        <fieldset disabled={!canEdit} className="grid gap-3 sm:grid-cols-2">
          <label className="flex items-center gap-3 sm:col-span-2">
            <Switch checked={f.isEnabled} onCheckedChange={(v: boolean) => set('isEnabled', v)} disabled={!canEdit} />
            <span className="text-sm">{t('master.settings.enabled')}</span>
          </label>
          <Field label={t('master.settings.operator')}><Input value={f.operatorName} onChange={(e) => set('operatorName', e.target.value)} /></Field>
          <Field label={t('master.settings.office')} hint={t('master.settings.officeHint')}><Input value={f.customsOffice} onChange={(e) => set('customsOffice', e.target.value)} /></Field>
          <Field label={t('master.settings.license')}><Input value={f.licenseNumber} onChange={(e) => set('licenseNumber', e.target.value)} /></Field>
          <Field label={t('master.settings.licenseDate')}><DateInput value={f.licenseDate} onChange={(v) => set('licenseDate', v)} /></Field>
          <Field label={t('master.settings.startDate')} hint={t('master.settings.startDateHint')}><DateInput value={f.startDate} onChange={(v) => set('startDate', v)} /></Field>
          <div className="space-y-2 sm:col-span-2">
            <label className="flex items-center gap-3">
              <Switch checked={f.allWarehousesBonded} onCheckedChange={(v: boolean) => set('allWarehousesBonded', v)} disabled={!canEdit} />
              <span className="text-sm">{t('master.settings.allWarehouses')}</span>
            </label>
            {!f.allWarehousesBonded && (
              <div className="grid gap-1.5 pl-12 sm:grid-cols-2">
                {(data?.warehouses ?? []).map((w) => (
                  <label key={w.id} className="flex items-center gap-2 text-sm">
                    <Checkbox checked={warehouseIds.has(w.id)} disabled={!canEdit}
                      onCheckedChange={(on: boolean) => setWarehouseIds((prev) => {
                        const next = new Set(prev);
                        if (on) next.add(w.id); else next.delete(w.id);
                        return next;
                      })} />
                    {w.name} <span className="text-xs text-muted-foreground">{w.code}{w.isActive ? '' : ` · ${t('master.settings.inactive')}`}</span>
                  </label>
                ))}
              </div>
            )}
            <p className="pl-12 text-xs text-muted-foreground">{t('master.settings.warehousesHint')}</p>
          </div>
        </fieldset>
        {data && data.unclassifiedItems > 0 && <p className="text-sm text-warning-text">{t('master.settings.unclassified', { count: data.unclassifiedItems })}</p>}
        <p className="text-xs text-muted-foreground">{t('master.settings.customsAccess')}</p>
        <FormError message={error} />
        {canEdit && (
          <div className="flex justify-end">
            <Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
          </div>
        )}
      </CardContent>
    </Card>
  );
}

// ───────────────────────────── kelompok barang ─────────────────────────────

interface ItemRow {
  id: string;
  code: string;
  name: string;
  unit: string;
  itemCategory: string | null;
  kbCategory: Category | null;
  hsCode: string | null;
  currentStock: Num;
}

const ITEM_FILTERS = ['category'] as const;

function ItemsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const list = useListState({ filters: ITEM_FILTERS });
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [bulkCategory, setBulkCategory] = useState<string>('BahanBaku');
  const [editing, setEditing] = useState<ItemRow | null>(null);
  const query = useQuery({
    queryKey: ['bonded', 'items', list.params],
    queryFn: async () => (await api.get<Paginated<ItemRow>>(`${KB_BASE}/items`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const bulk = useMutation({
    mutationFn: () => api.post(`${KB_BASE}/items/bulk`, { itemIds: [...selected], category: bulkCategory === NONE_VALUE ? null : bulkCategory }),
    onSuccess: () => {
      toast.success(t('master.items.bulkDone', { count: selected.size }));
      setSelected(new Set());
      queryClient.invalidateQueries({ queryKey: ['bonded'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const rows = query.data?.data ?? [];
  const allSelected = rows.length > 0 && rows.every((r) => selected.has(r.id));

  const columns = useMemo<ColumnDef<ItemRow>[]>(
    () => [
      {
        id: 'select',
        header: () => (
          <Checkbox aria-label={t('common.selectAll')} checked={allSelected} disabled={!canEdit || rows.length === 0}
            onCheckedChange={(on: boolean) => setSelected(on ? new Set(rows.map((r) => r.id)) : new Set())} />
        ),
        meta: { headerClassName: 'w-9', cellClassName: 'w-9' },
        cell: ({ row }) => (
          <span onClick={(e) => e.stopPropagation()}>
            <Checkbox aria-label={row.original.name} checked={selected.has(row.original.id)} disabled={!canEdit}
              onCheckedChange={(on: boolean) => setSelected((prev) => {
                const next = new Set(prev);
                if (on) next.add(row.original.id); else next.delete(row.original.id);
                return next;
              })} />
          </span>
        ),
      },
      {
        id: 'item',
        header: t('master.items.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.name}</p>
            <p className="text-xs text-muted-foreground">{row.original.code}{row.original.itemCategory ? ` · ${row.original.itemCategory}` : ''}</p>
          </div>
        ),
      },
      {
        id: 'category',
        header: t('master.items.category'),
        cell: ({ row }) => row.original.kbCategory
          ? <StatusBadge status={row.original.kbCategory} label={t(`categories.${row.original.kbCategory}`)} tone="info" />
          : <StatusBadge status="none" label={t('master.items.none')} tone="warning" />,
      },
      { id: 'hs', header: 'HS', meta: { hideBelow: 'sm' }, cell: ({ row }) => <span className="num">{row.original.hsCode ?? '—'}</span> },
      { id: 'stock', header: t('master.items.stock'), meta: { align: 'right', hideBelow: 'md' },
        cell: ({ row }) => <span className="num">{qty(row.original.currentStock)} {row.original.unit}</span> },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => <RowActions label={row.original.name} actions={[{ label: t('master.items.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing(row.original) }]} />,
      },
    ],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [t, canEdit, selected, allSelected, rows],
  );

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('master.items.description')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('master.items.searchPlaceholder')}
        status={{ key: 'category', label: t('master.items.category'), allLabel: t('master.items.allCategories'),
          options: [{ value: 'none', label: t('master.items.none') }, ...CATEGORIES.map((c) => ({ value: c, label: t(`categories.${c}`) }))] }}
        actions={canEdit ? (
          <div className="flex flex-wrap items-center gap-2">
            <Select value={bulkCategory} onValueChange={(v) => setBulkCategory(v ?? bulkCategory)}>
              <SelectTrigger className="w-48" aria-label={t('master.items.bulkCategory')}><SelectValue /></SelectTrigger>
              <SelectContent>
                {CATEGORIES.map((c) => <SelectItem key={c} value={c}>{t(`categories.${c}`)}</SelectItem>)}
                <SelectItem value={NONE_VALUE}>{t('master.items.removeCategory')}</SelectItem>
              </SelectContent>
            </Select>
            <Button disabled={selected.size === 0 || bulk.isPending} onClick={() => bulk.mutate()}>{t('master.items.bulkApply', { count: selected.size })}</Button>
          </div>
        ) : undefined}
      />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('master.items.tableLabel')}
        itemLabel={t('master.items.itemLabel')}
        columns={columns}
        data={rows}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('master.items.empty') }}
      />
      {editing && <ItemDialog row={editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function ItemDialog({ row, onClose }: { row: ItemRow; onClose: () => void }) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const [category, setCategory] = useState<string>(row.kbCategory ?? NONE_VALUE);
  const [hsCode, setHsCode] = useState(row.hsCode ?? '');
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.put(`${KB_BASE}/items/${row.id}`, { category: category === NONE_VALUE ? null : category, hsCode }),
    onSuccess: () => {
      toast.success(t('master.items.saved'));
      queryClient.invalidateQueries({ queryKey: ['bonded'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row.name}</DialogTitle>
          <DialogDescription>{row.code} · {row.unit}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('master.items.category')}>
            {(control) => (
              <Select value={category} onValueChange={(v) => setCategory(v ?? category)}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value={NONE_VALUE}>{t('master.items.none')}</SelectItem>
                  {CATEGORIES.map((c) => <SelectItem key={c} value={c}>{t(`categories.${c}`)}</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          <Field label={t('master.items.hs')} hint={t('master.items.hsHint')}>
            <Input inputMode="numeric" value={hsCode} onChange={(e) => setHsCode(e.target.value)} placeholder="1006.30.30" />
          </Field>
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

// ───────────────────────────── jenis dokumen ─────────────────────────────

function TypesSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('bonded');
  const { data, isLoading, error, refetch } = useDocTypes(false);
  const [editing, setEditing] = useState<{ open: boolean; row: DocType | null }>({ open: false, row: null });
  const columns = useMemo<ColumnDef<DocType>[]>(
    () => [
      { id: 'code', header: t('master.types.code'), cell: ({ row }) => <span className="font-medium">{row.original.code}</span> },
      { id: 'direction', header: t('documents.columns.direction'),
        cell: ({ row }) => <StatusBadge status={row.original.direction} label={t(`direction.${row.original.direction}`)} tone={row.original.direction === 'In' ? 'info' : 'primary'} /> },
      { id: 'name', header: t('master.types.name'), cell: ({ row }) => <span className="block max-w-96 truncate">{row.original.name}</span> },
      { id: 'used', header: t('master.types.used'), meta: { align: 'right', hideBelow: 'sm' }, cell: ({ row }) => <span className="num">{row.original.usedCount}</span> },
      { id: 'active', header: t('common.status'),
        cell: ({ row }) => row.original.isActive
          ? <StatusBadge status="Active" label={t('master.types.active')} tone="success" />
          : <StatusBadge status="Inactive" label={t('master.types.inactive')} tone="neutral" /> },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => <RowActions label={row.original.code} actions={[{ label: t('master.types.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing({ open: true, row: row.original }) }]} />,
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-sm text-muted-foreground">{t('master.types.description')}</p>
        {canEdit && <Button onClick={() => setEditing({ open: true, row: null })}><Plus aria-hidden />{t('master.types.create')}</Button>}
      </div>
      <DataTable label={t('master.types.tableLabel')} columns={columns} data={data} getRowId={(r) => r.id} loading={isLoading} error={error}
        onRetry={() => refetch()} empty={{ title: t('master.types.empty') }} />
      {editing.open && <TypeDialog row={editing.row} onClose={() => setEditing({ open: false, row: null })} />}
    </div>
  );
}

function TypeDialog({ row, onClose }: { row: DocType | null; onClose: () => void }) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const [f, setF] = useState({ code: row?.code ?? '', direction: (row?.direction ?? 'In') as Direction, name: row?.name ?? '',
    isActive: row?.isActive ?? true, sortOrder: row ? String(row.sortOrder) : '' });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, sortOrder: f.sortOrder ? Number(f.sortOrder) : null };
      return row ? api.put(`${KB_BASE}/document-types/${row.id}`, body) : api.post(`${KB_BASE}/document-types`, body);
    },
    onSuccess: () => {
      toast.success(t('master.types.saved'));
      queryClient.invalidateQueries({ queryKey: ['bonded'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row ? t('master.types.editTitle', { code: row.code }) : t('master.types.create')}</DialogTitle>
          <DialogDescription>{t('master.types.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('master.types.code')} required><Input value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} placeholder="BC 2.3" /></Field>
            <Field label={t('documents.columns.direction')} required>
              {(control) => (
                <Select value={f.direction} onValueChange={(v) => setF({ ...f, direction: (v ?? f.direction) as Direction })} disabled={!!row && row.usedCount > 0}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="In">{t('direction.In')}</SelectItem>
                    <SelectItem value="Out">{t('direction.Out')}</SelectItem>
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('master.types.name')} required className="sm:col-span-2"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
            <Field label={t('master.types.sortOrder')}><NumberInput min={0} step={1} value={f.sortOrder} onChange={(e) => setF({ ...f, sortOrder: e.target.value })} /></Field>
            <label className="flex items-center gap-3 pt-6">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
              <span className="text-sm">{t('master.types.active')}</span>
            </label>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.code.trim() || !f.name.trim() || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
