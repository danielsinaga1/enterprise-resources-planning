/**
 * Master Pajak → PPh pemasok × barang (padanan IFS "PPh Supplier for Purchase Part"): aturan jenis PPh per pasangan pemasok ×
 * barang, dengan tarif khusus opsional atau "tidak dipotong". Mengisi PPh % baris faktur pembelian otomatis dan menentukan
 * jenis PPh bukti potong; menimpa jenis PPh default barang.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, Field, FilterBar, RowActions, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions } from '../toll/common';
import { TAX_BASE, errorMessage, pct, useWhtCodes, type Num } from './common';

export interface PphRule {
  id: string;
  partyId: string;
  partyName: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  pphCodeId: string | null;
  pphCode: string | null;
  pphName: string | null;
  article: string | null;
  codeRate: Num;
  codeActive: boolean | null;
  rateOverride: Num;
  notes: string | null;
  updatedAt: string;
  updatedByName: string | null;
  exempt: boolean;
  rate: Num;
}

const FILTERS = [] as const;

export default function PphRulesSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const list = useListState({ filters: FILTERS });
  const [editing, setEditing] = useState<PphRule | 'new' | null>(null);
  const [deleting, setDeleting] = useState<PphRule | null>(null);
  const query = useQuery({
    queryKey: ['tax', 'pph-rules', list.params],
    queryFn: async () => (await api.get<Paginated<PphRule>>(`${TAX_BASE}/pph-rules`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const remove = useMutation({
    mutationFn: async (r: PphRule) => api.delete(`${TAX_BASE}/pph-rules/${r.id}`),
    onSuccess: () => { setDeleting(null); toast.success(t('master.pphRules.deleted')); queryClient.invalidateQueries({ queryKey: ['tax', 'pph-rules'] }); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const columns = useMemo<ColumnDef<PphRule>[]>(
    () => [
      { id: 'party', header: t('master.pphRules.party'), cell: ({ row }) => <span className="block min-w-0 truncate font-medium">{row.original.partyName}</span> },
      {
        id: 'item',
        header: t('master.pphRules.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate">{row.original.itemName}</p>
            <p className="text-xs text-muted-foreground">{row.original.itemCode}</p>
          </div>
        ),
      },
      {
        id: 'pph',
        header: t('master.pphRules.pph'),
        cell: ({ row }) => row.original.exempt
          ? <span className="text-muted-foreground">{t('master.pphRules.exempt')}</span>
          : (
            <div className="min-w-0">
              <p className={cn('truncate', row.original.codeActive === false && 'text-warning-text')}>{row.original.pphCode} · {row.original.pphName}</p>
              {row.original.codeActive === false && <p className="text-xs text-warning-text">{t('master.pphRules.inactiveCode')}</p>}
            </div>
          ),
      },
      {
        id: 'rate',
        header: t('master.pphRules.rate'),
        meta: { align: 'right', hideBelow: 'sm' },
        cell: ({ row }) => (
          <div className="text-right">
            <span className="num">{pct(row.original.rate)}</span>
            {row.original.rateOverride != null && <span className="block text-xs text-muted-foreground">{t('master.pphRules.special')}</span>}
          </div>
        ),
      },
      { id: 'notes', header: t('common.notes'), meta: { hideBelow: 'md' }, cell: ({ row }) => <span className="block truncate">{row.original.notes ?? '—'}</span> },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => (
          <RowActions label={`${row.original.partyName} · ${row.original.itemName}`} actions={[
            { label: t('master.pphRules.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing(row.original) },
            { label: t('master.pphRules.delete'), icon: Trash2, tone: 'danger', hidden: !canEdit, onSelect: () => setDeleting(row.original) },
          ]} />
        ),
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('master.pphRules.description')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('master.pphRules.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('master.pphRules.add')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('master.pphRules.tableLabel')}
        itemLabel={t('master.pphRules.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('master.pphRules.empty'), description: t('master.pphRules.emptyHint') }}
      />
      {editing && <RuleDialog rule={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
      <ConfirmDialog open={!!deleting} onOpenChange={(o) => !o && setDeleting(null)} tone="danger"
        title={t('master.pphRules.deleteTitle', { party: deleting?.partyName ?? '', item: deleting?.itemName ?? '' })}
        description={t('master.pphRules.deleteDescription')} confirmLabel={t('master.pphRules.delete')} loading={remove.isPending}
        onConfirm={() => { if (deleting) remove.mutate(deleting); }} />
    </div>
  );
}

function RuleDialog({ rule, onClose }: { rule: PphRule | null; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data: codes } = useWhtCodes(true);
  const { data: items } = useInventoryItemOptions();
  const [f, setF] = useState({
    partyId: rule?.partyId ?? '', itemId: rule?.itemId ?? '', mode: rule?.exempt ? 'exempt' : 'withhold',
    pphCodeId: rule?.pphCodeId ?? '', rateOverride: rule?.rateOverride != null ? String(rule.rateOverride) : '', notes: rule?.notes ?? '',
  });
  const party = usePartyPicker({ type: 'Supplier', selectedId: f.partyId || null, enabled: !rule });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async () => (await api.put<PphRule>(`${TAX_BASE}/pph-rules`, {
      partyId: f.partyId, itemId: f.itemId, pphCodeId: f.mode === 'withhold' ? f.pphCodeId : null,
      rateOverride: f.mode === 'withhold' && f.rateOverride.trim() !== '' ? Number(f.rateOverride) : null, notes: f.notes || null,
    })).data,
    onSuccess: () => {
      toast.success(t('master.pphRules.saved'));
      queryClient.invalidateQueries({ queryKey: ['tax', 'pph-rules'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const code = (codes ?? []).find((c) => c.id === f.pphCodeId);
  const ok = !!f.partyId && !!f.itemId && (f.mode === 'exempt' || !!f.pphCodeId);
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{rule ? t('master.pphRules.editTitle') : t('master.pphRules.addTitle')}</DialogTitle>
          <DialogDescription>{rule ? `${rule.partyName} · ${rule.itemName}` : t('master.pphRules.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {rule ? (
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <Field label={t('master.pphRules.party')}><Input value={rule.partyName} disabled /></Field>
              <Field label={t('master.pphRules.item')}><Input value={`${rule.itemCode} · ${rule.itemName}`} disabled /></Field>
            </div>
          ) : (
            <>
              <ComboboxField label={t('master.pphRules.party')} required {...party.pickerProps} value={f.partyId}
                onChange={(v) => setF({ ...f, partyId: v })} placeholder={t('master.pphRules.partyPlaceholder')} />
              <ComboboxField label={t('master.pphRules.item')} required value={f.itemId} onChange={(v) => setF({ ...f, itemId: v })}
                options={(items ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('master.pphRules.itemPlaceholder')} />
            </>
          )}
          <div className="flex gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('master.pphRules.mode')}>
            {(['withhold', 'exempt'] as const).map((m) => (
              <button key={m} type="button" aria-pressed={f.mode === m} onClick={() => setF({ ...f, mode: m })}
                className={cn('flex-1 rounded-sm px-3 py-1.5 text-sm', f.mode === m ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
                {t(`master.pphRules.modes.${m}`)}
              </button>
            ))}
          </div>
          {f.mode === 'withhold' ? (
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-[minmax(0,1fr)_10rem]">
              <Field label={t('master.pphRules.pph')} required>
                {(control) => (
                  <Select value={f.pphCodeId} onValueChange={(v) => setF({ ...f, pphCodeId: v })}>
                    <SelectTrigger {...control}><SelectValue placeholder={t('withholding.form.noCode')} /></SelectTrigger>
                    <SelectContent>
                      {(codes ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name} ({pct(c.rate)})</SelectItem>)}
                    </SelectContent>
                  </Select>
                )}
              </Field>
              <Field label={t('master.pphRules.rateOverride')} hint={code ? t('master.pphRules.rateOverrideHint', { rate: pct(code.rate) }) : undefined}>
                <NumberInput min={0} max={100} step="any" value={f.rateOverride} onChange={(e) => setF({ ...f, rateOverride: e.target.value })} />
              </Field>
            </div>
          ) : (
            <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('master.pphRules.exemptHint')}</p>
          )}
          <Field label={t('common.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!ok || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
