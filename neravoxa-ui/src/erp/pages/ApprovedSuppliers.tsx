/**
 * Pemasok Disetujui / ASL (/approved-suppliers); tab di ?tab= (list | settings).
 * Pemasok per barang dengan status & masa berlaku; diperiksa saat PO diajukan. Hak akses modul Pesanan Pembelian.
 */
import { useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { can } from '@/lib/permissions';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, PageHeader, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { OptionPicker } from '@/components/purchase-cash/OptionPicker';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { useInventoryItemOptions } from '@/components/toll/common';
import { ASL_BASE, ASL_MODES, ASL_STATUSES, EFFECTIVE_TONE, errorMessage, useAslSettings, type AslMode, type AslRow, type AslStatus } from '@/components/supplier/common';

const TABS = ['list', 'settings'] as const;
type Tab = (typeof TABS)[number];
const FILTERS = ['status'] as const;

export default function ApprovedSuppliers() {
  const { t } = useTranslation('supplier');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'list';
  const canEdit = can('purchase_order', 'edit');
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'list' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="list" className="mt-0">{tab === 'list' && <ListTab canEdit={canEdit} />}</TabsContent>
      <TabsContent value="settings" className="mt-0">{tab === 'settings' && <SettingsCard canEdit={canEdit} />}</TabsContent>
    </Tabs>
  );
}

function validity(r: AslRow, t: (k: string, o?: Record<string, unknown>) => string): string {
  if (r.validFrom && r.validTo) return `${formatDate(r.validFrom)} – ${formatDate(r.validTo)}`;
  if (r.validFrom) return t('list.from', { date: formatDate(r.validFrom) });
  if (r.validTo) return t('list.until', { date: formatDate(r.validTo) });
  return t('list.always');
}

function ListTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('supplier');
  const list = useListState({ filters: FILTERS });
  const [editing, setEditing] = useState<{ open: boolean; row: AslRow | null }>({ open: false, row: null });
  const query = useQuery({
    queryKey: ['approved-suppliers', 'list', list.params],
    queryFn: async () => (await api.get<Paginated<AslRow>>(ASL_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<AslRow>[]>(() => [
    {
      id: 'item', header: t('list.cols.item'),
      cell: ({ row }) => (
        <div className="flex min-w-0 flex-col items-start gap-0.5">
          {canEdit ? <DocumentLink className="font-sans text-sm" onClick={() => setEditing({ open: true, row: row.original })}>{row.original.itemName}</DocumentLink>
            : <span className="font-medium">{row.original.itemName}</span>}
          <span className="text-xs text-muted-foreground">{row.original.itemCode}</span>
        </div>
      ),
    },
    {
      id: 'supplier', header: t('list.cols.supplier'),
      cell: ({ row }) => <div className="min-w-0">{row.original.partyName}
        {row.original.supplierItemCode && <span className="block text-xs text-muted-foreground">{t('list.supplierCode', { code: row.original.supplierItemCode })}</span>}</div>,
    },
    { id: 'validity', header: t('list.cols.validity'), cell: ({ row }) => <span className="text-sm">{validity(row.original, t)}</span> },
    { id: 'lead', header: t('list.cols.lead'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.leadTimeDays ?? '—'}</span> },
    {
      id: 'status', header: t('list.cols.status'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start gap-0.5">
          <StatusBadge status={row.original.effectiveStatus} label={t(`status.${row.original.effectiveStatus}`)} tone={EFFECTIVE_TONE[row.original.effectiveStatus]} />
          {row.original.notes && <span className="max-w-56 truncate text-xs text-muted-foreground" title={row.original.notes}>{row.original.notes}</span>}
        </div>
      ),
    },
  ], [t, canEdit]);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('list.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('list.searchPlaceholder')}
        status={{ key: 'status', label: t('list.cols.status'), allLabel: t('list.allStatuses'), options: ASL_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) })) }}
        actions={canEdit ? <Button onClick={() => setEditing({ open: true, row: null })}><Plus aria-hidden />{t('list.create')}</Button> : undefined} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('list.tableLabel')} itemLabel={t('list.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing({ open: true, row: r }) : undefined}
        empty={{ title: t('list.empty.title'), description: t('list.empty.description') }} />
      {editing.open && <EntryDialog row={editing.row} onClose={() => setEditing({ open: false, row: null })} />}
    </div>
  );
}

function EntryDialog({ row, onClose }: { row: AslRow | null; onClose: () => void }) {
  const { t } = useTranslation('supplier');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions();
  const [f, setF] = useState({
    itemId: row?.itemId ?? '', partyId: row?.partyId ?? '', status: (row?.status ?? 'Approved') as AslStatus,
    validFrom: row?.validFrom ?? '', validTo: row?.validTo ?? '', supplierItemCode: row?.supplierItemCode ?? '',
    leadTimeDays: row?.leadTimeDays != null ? String(row.leadTimeDays) : '', notes: row?.notes ?? '',
  });
  const partyPicker = usePartyPicker({ type: 'Supplier', selectedId: f.partyId || null, known: row ? { id: row.partyId, name: row.partyName } : null });
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const done = (msg: string) => { toast.success(msg); queryClient.invalidateQueries({ queryKey: ['approved-suppliers'] }); onClose(); };
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, validFrom: f.validFrom || null, validTo: f.validTo || null, supplierItemCode: f.supplierItemCode.trim() || null,
        leadTimeDays: f.leadTimeDays === '' ? null : Number(f.leadTimeDays), notes: f.notes.trim() || null };
      return row ? api.put(`${ASL_BASE}/${row.id}`, body) : api.post(ASL_BASE, body);
    },
    onSuccess: () => done(t('dialog.saved')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: () => api.delete(`${ASL_BASE}/${row?.id}`),
    onSuccess: () => done(t('dialog.deleted')),
    onError: (err) => { setConfirmDelete(false); setError(errorMessage(err, t('common.failed'))); },
  });
  const valid = !!f.itemId && !!f.partyId && (f.status !== 'Blocked' || f.notes.trim() !== '');
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row ? t('dialog.editTitle') : t('list.create')}</DialogTitle>
          <DialogDescription>{t('dialog.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {row ? (
            <p className="rounded-md bg-muted/50 px-3 py-2 text-sm"><span className="font-medium">{row.itemName}</span> · {row.partyName}</p>
          ) : (
            <>
              <ComboboxField label={t('list.cols.item')} required value={f.itemId} options={items ?? []} onChange={(v) => setF({ ...f, itemId: v })}
                placeholder={t('dialog.itemPlaceholder')} />
              <Field label={t('list.cols.supplier')} required>
                <OptionPicker {...partyPicker.pickerProps} value={f.partyId} onChange={(v: string) => setF({ ...f, partyId: v })} placeholder={t('dialog.supplierPlaceholder')} />
              </Field>
            </>
          )}
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('list.cols.status')} required>
              {(control) => (
                <Select value={f.status} onValueChange={(v) => setF({ ...f, status: v as AslStatus })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{ASL_STATUSES.map((s) => <SelectItem key={s} value={s}>{t(`status.${s}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('dialog.leadTime')}><NumberInput min={0} step={1} value={f.leadTimeDays} onChange={(e) => setF({ ...f, leadTimeDays: e.target.value })} /></Field>
            <Field label={t('dialog.validFrom')}><DateInput value={f.validFrom} onChange={(v) => setF({ ...f, validFrom: v })} /></Field>
            <Field label={t('dialog.validTo')}><DateInput value={f.validTo} onChange={(v) => setF({ ...f, validTo: v })} /></Field>
          </div>
          <Field label={t('dialog.supplierItemCode')}><Input value={f.supplierItemCode} onChange={(e) => setF({ ...f, supplierItemCode: e.target.value })} /></Field>
          <Field label={t('dialog.notes')} required={f.status === 'Blocked'} hint={t(`dialog.notesHint.${f.status}`)}>
            <Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {row && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('dialog.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('dialog.deleteConfirm')}
          description={t('dialog.deleteHint')} confirmLabel={t('dialog.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}

function SettingsCard({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('supplier');
  const queryClient = useQueryClient();
  const { data } = useAslSettings();
  const [mode, setMode] = useState<AslMode>('Off');
  const [error, setError] = useState('');
  useEffect(() => { if (data) setMode(data.mode); }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${ASL_BASE}/settings`, { mode }),
    onSuccess: () => { toast.success(t('settings.saved')); queryClient.invalidateQueries({ queryKey: ['approved-suppliers'] }); setError(''); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('settings.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-4">
        <fieldset disabled={!canEdit}>
          <legend className="sr-only">{t('settings.mode')}</legend>
          <div role="radiogroup" aria-label={t('settings.mode')} className="grid gap-2 sm:grid-cols-3">
            {ASL_MODES.map((m) => (
              <label key={m} className={`flex cursor-pointer flex-col gap-1 rounded-md border p-3 text-sm ${mode === m ? 'border-primary bg-primary-subtle/40' : 'border-border'}`}>
                <span className="flex items-center gap-2 font-medium">
                  <input type="radio" name="asl-mode" value={m} checked={mode === m} onChange={() => setMode(m)} className="accent-primary" />
                  {t(`settings.modes.${m}.label`)}
                </span>
                <span className="text-xs text-muted-foreground">{t(`settings.modes.${m}.hint`)}</span>
              </label>
            ))}
          </div>
        </fieldset>
        {data && <p className="text-sm text-muted-foreground">{t('settings.summary', { items: data.controlledItems, entries: data.entries })}</p>}
        <p className="text-xs text-muted-foreground">{t('settings.note')}</p>
        <FormError message={error} />
        {canEdit && <div className="flex justify-end"><Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button></div>}
      </CardContent>
    </Card>
  );
}
