/** Daftar harga jual: harga per barang/jasa bertingkat menurut kuantitas minimum, masa berlaku, dan daftar bawaan. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus, Star, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions } from '../toll/common';
import { SP_BASE, STATUS_TONE, errorMessage, num, type PriceListDetail, type PriceListRow } from './common';

function useServiceItemOptions() {
  return useQuery({
    queryKey: ['service-items', 'price-list-options'],
    queryFn: async () => {
      const res = await api.get('/service-items', { params: { limit: 500 } });
      const all = (res.data.data ?? res.data) as Array<{ id: string; code: string; name: string; isActive?: boolean }>;
      return all.filter((s) => s.isActive !== false).map((s) => ({ value: s.id, label: `${s.code} · ${s.name}` }));
    },
    staleTime: 60_000,
  });
}

function validity(row: PriceListRow, t: (k: string, o?: Record<string, unknown>) => string): string {
  if (row.validFrom && row.validTo) return `${formatDate(row.validFrom)} – ${formatDate(row.validTo)}`;
  if (row.validFrom) return t('lists.from', { date: formatDate(row.validFrom) });
  if (row.validTo) return t('lists.until', { date: formatDate(row.validTo) });
  return t('lists.always');
}

export default function PriceListsTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('pricing');
  const list = useListState();
  const [editing, setEditing] = useState<{ open: boolean; id: string | null }>({ open: false, id: null });
  const query = useQuery({
    queryKey: ['sales-pricing', 'price-lists', list.params],
    queryFn: async () => (await api.get<Paginated<PriceListRow>>(`${SP_BASE}/price-lists`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<PriceListRow>[]>(
    () => [
      {
        id: 'name',
        header: t('lists.cols.name'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <span className="flex items-center gap-1.5">
              {canEdit ? <DocumentLink className="font-sans text-sm" onClick={() => setEditing({ open: true, id: row.original.id })}>{row.original.name}</DocumentLink>
                : <span className="font-medium">{row.original.name}</span>}
              {row.original.isDefault && <Star className="size-3.5 fill-warning text-warning" aria-label={t('lists.default')} />}
            </span>
            <span className="font-mono text-xs text-muted-foreground">{row.original.code}</span>
          </div>
        ),
      },
      { id: 'validity', header: t('lists.cols.validity'), cell: ({ row }) => <span className="text-sm">{validity(row.original, t)}</span> },
      { id: 'items', header: t('lists.cols.items'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.itemCount}</span> },
      {
        id: 'customers',
        header: t('lists.cols.customers'),
        meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{row.original.isDefault ? t('lists.allOthers') : row.original.customerCount}</span>,
      },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`lists.status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />,
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('lists.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('lists.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing({ open: true, id: null })}><Plus aria-hidden />{t('lists.create')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('lists.tableLabel')}
        itemLabel={t('lists.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing({ open: true, id: r.id }) : undefined}
        empty={{ title: t('lists.empty.title'), description: t('lists.empty.description') }}
      />
      {editing.open && <PriceListModal id={editing.id} onClose={() => setEditing({ open: false, id: null })} />}
    </div>
  );
}

interface RowForm {
  key: string;
  type: 'product' | 'service';
  targetId: string;
  minQty: string;
  price: string;
  discountPct: string;
}

const newRow = (): RowForm => ({ key: Math.random().toString(36).slice(2), type: 'product', targetId: '', minQty: '', price: '', discountPct: '' });

function PriceListModal({ id, onClose }: { id: string | null; onClose: () => void }) {
  const { t } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions();
  const { data: services } = useServiceItemOptions();
  const { data: existing } = useQuery({
    queryKey: ['sales-pricing', 'price-list', id],
    queryFn: async () => (await api.get<PriceListDetail>(`${SP_BASE}/price-lists/${id}`)).data,
    enabled: !!id,
  });
  const [f, setF] = useState({ code: '', name: '', validFrom: '', validTo: '', isActive: true, isDefault: false, notes: '' });
  const [rows, setRows] = useState<RowForm[]>([newRow()]);
  const [loadedId, setLoadedId] = useState<string | null>(null);
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  if (existing && loadedId !== existing.id) {
    setLoadedId(existing.id);
    setF({
      code: existing.code, name: existing.name, validFrom: existing.validFrom ?? '', validTo: existing.validTo ?? '',
      isActive: existing.isActive, isDefault: existing.isDefault, notes: existing.notes ?? '',
    });
    setRows(existing.items.length ? existing.items.map((it) => ({
      key: it.id,
      type: it.serviceItemId ? 'service' : 'product',
      targetId: it.serviceItemId ?? it.inventoryItemId ?? '',
      minQty: num(it.minQty) ? String(num(it.minQty)) : '',
      price: String(num(it.price)),
      discountPct: num(it.discountPct) ? String(num(it.discountPct)) : '',
    })) : [newRow()]);
  }
  const setRow = (key: string, patch: Partial<RowForm>) => setRows((prev) => prev.map((r) => (r.key === key ? { ...r, ...patch } : r)));
  const filled = rows.filter((r) => r.targetId || r.price !== '');
  const save = useMutation({
    mutationFn: async () => {
      const body = {
        code: f.code.trim(),
        name: f.name.trim(),
        validFrom: f.validFrom || null,
        validTo: f.validTo || null,
        isActive: f.isActive,
        isDefault: f.isDefault,
        notes: f.notes.trim() || null,
        items: filled.map((r) => ({
          inventoryItemId: r.type === 'product' ? r.targetId : null,
          serviceItemId: r.type === 'service' ? r.targetId : null,
          minQty: r.minQty === '' ? 0 : Number(r.minQty),
          price: Number(r.price),
          discountPct: r.discountPct === '' ? 0 : Number(r.discountPct),
        })),
      };
      return id ? api.put(`${SP_BASE}/price-lists/${id}`, body) : api.post(`${SP_BASE}/price-lists`, body);
    },
    onSuccess: () => { toast.success(t('lists.saved')); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${SP_BASE}/price-lists/${id}`),
    onSuccess: () => { toast.success(t('lists.deleted')); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); onClose(); },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const valid = f.code.trim() !== '' && f.name.trim() !== '' && filled.every((r) => r.targetId && r.price !== '' && Number(r.price) >= 0);

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{id ? t('lists.editTitle') : t('lists.create')}</DialogTitle>
          <DialogDescription>{t('lists.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
            <Field label={t('lists.fields.code')} required><Input value={f.code} maxLength={30} onChange={(e) => setF({ ...f, code: e.target.value })} /></Field>
            <Field label={t('lists.fields.name')} required className="sm:col-span-3"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
            <Field label={t('lists.fields.validFrom')}><DateInput value={f.validFrom} onChange={(v) => setF({ ...f, validFrom: v })} /></Field>
            <Field label={t('lists.fields.validTo')}><DateInput value={f.validTo} onChange={(v) => setF({ ...f, validTo: v })} /></Field>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
              <span className="text-sm">{t('lists.fields.active')}</span>
            </label>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.isDefault} onCheckedChange={(v: boolean) => setF({ ...f, isDefault: v })} />
              <span className="text-sm">{t('lists.fields.default')}</span>
            </label>
            <p className="text-xs text-muted-foreground sm:col-span-4">{t('lists.fields.defaultHint')}</p>
            <Field label={t('lists.fields.notes')} className="sm:col-span-4"><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          </div>

          <div className="min-w-0 space-y-2">
            <div>
              <p className="text-sm font-medium">{t('lists.rows.title')}</p>
              <p className="text-xs text-muted-foreground">{t('lists.rows.hint')}</p>
            </div>
            {rows.map((r, idx) => (
              <div key={r.key} className="grid grid-cols-1 items-end gap-3 rounded-md border border-border p-3 sm:grid-cols-[minmax(0,1.2fr)_minmax(0,2.8fr)_minmax(0,1.5fr)_minmax(0,1.6fr)_minmax(0,1.1fr)_auto]">
                <Field label={t('lists.rows.type')}>
                  {(control) => (
                    <Select value={r.type} onValueChange={(v) => setRow(r.key, { type: v as RowForm['type'], targetId: '' })}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>
                        <SelectItem value="product">{t('lists.rows.product')}</SelectItem>
                        <SelectItem value="service">{t('lists.rows.service')}</SelectItem>
                      </SelectContent>
                    </Select>
                  )}
                </Field>
                <ComboboxField label={t('lists.rows.item', { n: idx + 1 })} required value={r.targetId}
                  options={(r.type === 'product' ? items : services) ?? []} onChange={(v) => setRow(r.key, { targetId: v })}
                  placeholder={t(r.type === 'product' ? 'lists.rows.itemPlaceholder' : 'lists.rows.servicePlaceholder')} />
                <Field label={t('lists.rows.minQty')}>
                  <NumberInput min={0} step="any" value={r.minQty} placeholder="0" onChange={(e) => setRow(r.key, { minQty: e.target.value })} />
                </Field>
                <Field label={t('lists.rows.price')} required>
                  <NumberInput min={0} step="any" value={r.price} onChange={(e) => setRow(r.key, { price: e.target.value })} />
                </Field>
                <Field label={t('lists.rows.discount')}>
                  <NumberInput min={0} max={100} step="any" value={r.discountPct} placeholder="0" onChange={(e) => setRow(r.key, { discountPct: e.target.value })} />
                </Field>
                <div className="flex justify-end">
                  <Button variant="ghost" size="icon" aria-label={t('lists.rows.remove', { n: idx + 1 })} disabled={rows.length <= 1}
                    onClick={() => setRows((prev) => prev.filter((x) => x.key !== r.key))}><Trash2 aria-hidden /></Button>
                </div>
              </div>
            ))}
            <Button variant="outline" size="sm" onClick={() => setRows((prev) => [...prev, newRow()])}><Plus aria-hidden />{t('lists.rows.add')}</Button>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {id && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('lists.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('lists.deleteConfirm')}
          description={t('lists.deleteHint')} confirmLabel={t('lists.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}
