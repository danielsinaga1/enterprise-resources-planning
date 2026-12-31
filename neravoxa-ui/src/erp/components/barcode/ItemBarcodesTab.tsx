/** Barcode pabrik & kemasan per barang. Barcode kemasan membawa isi per pindai (mis. dus isi 12). */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { useDebounce } from '@/hooks/useDebounce';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, Field, FilterBar, RowActions, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { BC_BASE, errorMessage, num, qty, type ItemBarcode } from './common';

export default function ItemBarcodesTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('barcode');
  const queryClient = useQueryClient();
  const list = useListState();
  const [editing, setEditing] = useState<ItemBarcode | 'new' | null>(null);
  const [deleting, setDeleting] = useState<ItemBarcode | null>(null);
  const query = useQuery({
    queryKey: ['barcodes', 'items', list.params],
    queryFn: async () => (await api.get<Paginated<ItemBarcode>>(`${BC_BASE}/items`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const remove = useMutation({
    mutationFn: (id: string) => api.delete(`${BC_BASE}/items/${id}`),
    onSuccess: () => {
      toast.success(t('codes.deleted'));
      queryClient.invalidateQueries({ queryKey: ['barcodes', 'items'] });
      setDeleting(null);
    },
    onError: (err) => {
      toast.error(errorMessage(err, t('common.failed')));
      setDeleting(null);
    },
  });
  const columns = useMemo<ColumnDef<ItemBarcode>[]>(() => [
    { id: 'barcode', header: t('codes.barcode'), cell: ({ row }) => <span className="break-all font-mono">{row.original.barcode}</span> },
    {
      id: 'item', header: t('types.item'),
      cell: ({ row }) => <div className="min-w-0">{row.original.itemName}<span className="block text-xs text-muted-foreground">{row.original.itemCode}</span></div>,
    },
    { id: 'label', header: t('codes.label'), meta: { hideBelow: 'sm' }, cell: ({ row }) => row.original.label ?? '—' },
    { id: 'pack', header: t('codes.packQty'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{qty(row.original.packQty)} {row.original.unit}</span> },
    {
      id: 'actions', header: () => <span className="sr-only">{t('common.actions')}</span>, meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
      cell: ({ row }) => (
        <RowActions label={row.original.barcode} actions={[
          { label: t('common.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing(row.original) },
          { label: t('common.delete'), icon: Trash2, hidden: !canEdit, onSelect: () => setDeleting(row.original) },
        ]} />
      ),
    },
  ], [t, canEdit]);
  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('codes.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('codes.add')}</Button> : undefined} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('codes.tableLabel')} itemLabel={t('codes.itemLabel')} columns={columns} data={query.data?.data}
        getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        empty={{ title: t('codes.empty'), description: t('codes.emptyHint') }} />
      {editing && <BarcodeDialog current={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
      <ConfirmDialog open={!!deleting} onOpenChange={(o) => !o && setDeleting(null)} tone="danger" title={t('codes.deleteTitle', { barcode: deleting?.barcode ?? '' })}
        description={t('codes.deleteDescription')} confirmLabel={t('common.delete')} loading={remove.isPending} onConfirm={() => { if (deleting) remove.mutate(deleting.id); }} />
    </div>
  );
}

interface ItemOption {
  id: string;
  code: string;
  name: string;
  unit: string;
}

function BarcodeDialog({ current, onClose }: { current: ItemBarcode | null; onClose: () => void }) {
  const { t } = useTranslation('barcode');
  const queryClient = useQueryClient();
  const [item, setItem] = useState<ItemOption | null>(current ? { id: current.itemId, code: current.itemCode, name: current.itemName, unit: current.unit } : null);
  const [search, setSearch] = useState('');
  const term = useDebounce(search, 300);
  const [f, setF] = useState({ barcode: current?.barcode ?? '', label: current?.label ?? '', packQty: current ? String(num(current.packQty)) : '1' });
  const [error, setError] = useState('');
  const items = useQuery({
    queryKey: ['inventory-items', 'barcode-options', term],
    queryFn: async () => (await api.get<Paginated<ItemOption>>('/inventory/items', { params: { search: term || undefined, page: 1, limit: 20 } })).data.data,
    enabled: !current,
    placeholderData: keepPreviousData,
  });
  // Pilihan tetap terlihat walau tidak ada di hasil pencarian terbaru.
  const options = [...(item && !items.data?.some((i) => i.id === item.id) ? [item] : []), ...(items.data ?? [])];
  const save = useMutation({
    mutationFn: () => {
      const body = { itemId: item!.id, barcode: f.barcode, label: f.label || null, packQty: Number(f.packQty) };
      return current ? api.put(`${BC_BASE}/items/${current.id}`, body) : api.post(`${BC_BASE}/items`, body);
    },
    onSuccess: () => {
      toast.success(t('codes.saved'));
      queryClient.invalidateQueries({ queryKey: ['barcodes', 'items'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t(current ? 'codes.editTitle' : 'codes.add')}</DialogTitle>
          <DialogDescription>{t('codes.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <ComboboxField label={t('types.item')} required value={item?.id ?? ''} disabled={!!current} placeholder={t('codes.itemPlaceholder')}
            options={options.map((i) => ({ value: i.id, label: `${i.code} · ${i.name}` }))} onSearchChange={setSearch} loading={items.isFetching}
            onChange={(v) => setItem(options.find((i) => i.id === v) ?? null)} />
          <Field label={t('codes.barcode')} required hint={t('codes.barcodeHint')}>
            <Input className="font-mono" autoComplete="off" value={f.barcode} onChange={(e) => setF({ ...f, barcode: e.target.value })}
              onKeyDown={(e) => { if (e.key === 'Enter') e.preventDefault(); }} />
          </Field>
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('codes.packQtyUnit', { unit: item?.unit ?? '' })} required hint={t('codes.packQtyHint')}>
              <NumberInput className="num text-right" min={0} step="any" value={f.packQty} onChange={(e) => setF({ ...f, packQty: e.target.value })} />
            </Field>
            <Field label={t('codes.label')}><Input value={f.label} placeholder={t('codes.labelPlaceholder')} onChange={(e) => setF({ ...f, label: e.target.value })} /></Field>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button disabled={!item || !f.barcode.trim() || !(Number(f.packQty) > 0) || save.isPending} onClick={() => save.mutate()}>{t(save.isPending ? 'common.saving' : 'common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
