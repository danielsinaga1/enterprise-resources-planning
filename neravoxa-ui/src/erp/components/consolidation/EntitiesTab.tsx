/**
 * Entitas grup: induk (buku ERP ini; hanya kode/nama/catatan) dan entitas anak — mata uang fungsional, kepemilikan, metode
 * (penuh/proporsional), pihak tertaut di buku induk (antar perusahaan), data akuisisi (eliminasi investasi), aktif; pemetaan akun.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Link2, Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatNumber } from '@/lib/format';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, Field, RowActions, StatusBadge } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useCurrencies } from '../fx/common';
import MappingDialog from './MappingDialog';
import { KON_BASE, METHODS, amt, errorMessage, useEntities, useGroupAccounts, type Entity, type Method } from './common';

export default function EntitiesTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const query = useEntities();
  const [editing, setEditing] = useState<Entity | 'new' | null>(null);
  const [mapping, setMapping] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<Entity | null>(null);
  const remove = useMutation({
    mutationFn: async (e: Entity) => api.delete(`${KON_BASE}/entities/${e.id}`),
    onSuccess: () => { setDeleting(null); queryClient.invalidateQueries({ queryKey: ['consolidation'] }); toast.success(t('entities.deleted')); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const columns = useMemo<ColumnDef<Entity>[]>(() => [
    {
      id: 'code', header: t('entities.cols.code'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start gap-0.5">
          <span className="font-medium">{row.original.code}</span>
          {row.original.isParent && <StatusBadge status="parent" label={t('entities.parent')} tone="info" />}
        </div>
      ),
    },
    { id: 'name', header: t('entities.cols.name'), cell: ({ row }) => <span className="block min-w-0 truncate">{row.original.name}</span> },
    { id: 'currency', header: t('entities.cols.currency'), meta: { hideBelow: 'sm' }, cell: ({ row }) => row.original.currencyCode },
    { id: 'ownership', header: t('entities.cols.ownership'), meta: { align: 'right', hideBelow: 'sm' },
      cell: ({ row }) => <span className="num">{formatNumber(row.original.ownershipPct, { maxDecimals: 4 })}%</span> },
    { id: 'method', header: t('entities.cols.method'), meta: { hideBelow: 'md' }, cell: ({ row }) => t(`method.${row.original.method}`) },
    { id: 'party', header: t('entities.cols.party'), meta: { hideBelow: 'lg' }, cell: ({ row }) => row.original.partyName ?? '—' },
    {
      id: 'acquisition', header: t('entities.cols.acquisition'), meta: { hideBelow: 'lg' },
      cell: ({ row }) => row.original.isParent ? '—' : row.original.investmentAccountId
        ? <span className="num">{t('entities.acquisitionSet', { cost: amt(row.original.investmentCost) })}</span>
        : <span className="text-warning-text">{t('entities.acquisitionMissing')}</span>,
    },
    {
      id: 'status', header: t('entities.cols.status'),
      cell: ({ row }) => <StatusBadge status={row.original.isActive ? 'active' : 'inactive'} label={t(row.original.isActive ? 'entities.active' : 'entities.inactive')}
        tone={row.original.isActive ? 'success' : 'neutral'} />,
    },
    {
      id: 'actions', header: '', meta: { align: 'right' },
      cell: ({ row }) => (
        <RowActions label={t('common.actionsFor', { name: row.original.code })} actions={[
          { label: t('entities.edit'), icon: Pencil, onSelect: () => setEditing(row.original), hidden: !canEdit },
          { label: t('entities.map'), icon: Link2, onSelect: () => setMapping(row.original.id), hidden: row.original.isParent },
          { label: t('entities.delete'), icon: Trash2, tone: 'danger', onSelect: () => setDeleting(row.original), hidden: !canEdit || row.original.isParent },
        ]} />
      ),
    },
  ], [t, canEdit]);
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <p className="max-w-3xl text-sm text-muted-foreground">{t('entities.hint')}</p>
        {canEdit && <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('entities.add')}</Button>}
      </div>
      <DataTable label={t('entities.tableLabel')} columns={columns} data={query.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error}
        onRetry={() => query.refetch()} onRowClick={canEdit ? (r) => setEditing(r) : undefined} empty={{ title: t('entities.empty'), description: '' }} />
      {editing && <EntityDialog entity={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
      {mapping && <MappingDialog entityId={mapping} canEdit={canEdit} onClose={() => setMapping(null)} />}
      <ConfirmDialog open={!!deleting} onOpenChange={(o) => !o && setDeleting(null)} tone="danger" title={t('entities.deleteTitle', { code: deleting?.code ?? '' })}
        description={t('entities.deleteDescription')} confirmLabel={t('entities.delete')} loading={remove.isPending}
        onConfirm={() => { if (deleting) remove.mutate(deleting); }} />
    </div>
  );
}

const str = (v: unknown) => (v == null ? '' : String(v));

function EntityDialog({ entity, onClose }: { entity: Entity | null; onClose: () => void }) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const isParent = !!entity?.isParent;
  const [f, setF] = useState({
    code: entity?.code ?? '', name: entity?.name ?? '', currencyCode: entity?.currencyCode ?? 'IDR', ownershipPct: str(entity?.ownershipPct ?? 100),
    method: (entity?.method ?? 'Full') as Method, partyId: entity?.partyId ?? '', investmentAccountId: entity?.investmentAccountId ?? '',
    investmentCost: str(entity?.investmentCost), acquisitionDate: entity?.acquisitionDate ?? '', acquisitionEquity: str(entity?.acquisitionEquity),
    equityRate: str(entity?.equityRate), isActive: entity?.isActive ?? true, notes: entity?.notes ?? '',
  });
  const currencies = useCurrencies();
  const currencyOptions = useMemo(() => {
    const list = (currencies.data ?? []).filter((c) => c.isActive || c.code === f.currencyCode).map((c) => ({ code: c.code, name: c.name }));
    return list.length > 0 ? list : [{ code: f.currencyCode, name: f.currencyCode === 'IDR' ? 'Rupiah' : '' }];
  }, [currencies.data, f.currencyCode]);
  const party = usePartyPicker({ selectedId: f.partyId || null, activeOnly: false, enabled: !isParent });
  const accounts = useGroupAccounts();
  const assetOptions = useMemo(() => (accounts.data ?? []).filter((a) => a.rootType === 'ASSET')
    .map((a) => ({ value: a.id, label: `${a.accountNumber} ${a.name}` })), [accounts.data]);
  const [error, setError] = useState('');
  const numOrNull = (s: string) => (s.trim() === '' ? null : Number(s));
  const save = useMutation({
    mutationFn: async () => {
      const body = isParent ? { code: f.code, name: f.name, notes: f.notes || null } : {
        code: f.code, name: f.name, currencyCode: f.currencyCode, ownershipPct: Number(f.ownershipPct), method: f.method, partyId: f.partyId || null,
        investmentAccountId: f.investmentAccountId || null, investmentCost: numOrNull(f.investmentCost), acquisitionDate: f.acquisitionDate || null,
        acquisitionEquity: numOrNull(f.acquisitionEquity), equityRate: f.currencyCode === 'IDR' ? null : numOrNull(f.equityRate), isActive: f.isActive,
        notes: f.notes || null,
      };
      return (entity ? await api.put<Entity>(`${KON_BASE}/entities/${entity.id}`, body) : await api.post<Entity>(`${KON_BASE}/entities`, body)).data;
    },
    onSuccess: (e) => {
      queryClient.invalidateQueries({ queryKey: ['consolidation'] });
      toast.success(entity ? t('entities.saved', { code: e.code }) : t('entities.created', { code: e.code }));
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const ok = f.code.trim() && f.name.trim() && (isParent || (Number(f.ownershipPct) > 0 && Number(f.ownershipPct) <= 100));
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{entity ? t('entities.editTitle', { code: entity.code }) : t('entities.addTitle')}</DialogTitle>
          <DialogDescription>{isParent ? t('entities.parentHint') : t('entities.fields.methodHint')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('entities.fields.code')} required hint={t('entities.fields.codeHint')}>
              <Input value={f.code} maxLength={20} onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} />
            </Field>
            <Field label={t('entities.fields.name')} required><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          </div>
          {!isParent && (
            <>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <Field label={t('entities.fields.currency')} required>
                  {(control) => (
                    <Select value={f.currencyCode} onValueChange={(v) => setF({ ...f, currencyCode: v })}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>
                        {currencyOptions.map((c) => <SelectItem key={c.code} value={c.code}>{c.name ? `${c.code} · ${c.name}` : c.code}</SelectItem>)}
                      </SelectContent>
                    </Select>
                  )}
                </Field>
                <Field label={t('entities.fields.ownership')} required>
                  <NumberInput min={0} max={100} step="any" value={f.ownershipPct} onChange={(e) => setF({ ...f, ownershipPct: e.target.value })} />
                </Field>
                <Field label={t('entities.fields.method')} required>
                  {(control) => (
                    <Select value={f.method} onValueChange={(v) => setF({ ...f, method: v as Method })}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{METHODS.map((m) => <SelectItem key={m} value={m}>{t(`method.${m}`)}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
              </div>
              <ComboboxField label={t('entities.fields.party')} {...party.pickerProps} value={f.partyId} onChange={(v) => setF({ ...f, partyId: v })}
                placeholder={t('entities.fields.partyPlaceholder')} hint={t('entities.fields.partyHint')} />
              <fieldset className="space-y-3 rounded-md border border-border p-3">
                <legend className="px-1 text-sm font-medium">{t('entities.fields.acquisitionTitle')}</legend>
                <p className="text-xs text-muted-foreground">{t('entities.fields.acquisitionHint')}</p>
                <ComboboxField label={t('entities.fields.investmentAccount')} value={f.investmentAccountId} options={assetOptions}
                  onChange={(v) => setF({ ...f, investmentAccountId: v })} placeholder={t('entities.fields.accountPlaceholder')} loading={accounts.isLoading} />
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                  <Field label={t('entities.fields.investmentCost')}>
                    <NumberInput min={0} step="any" value={f.investmentCost} onChange={(e) => setF({ ...f, investmentCost: e.target.value })} />
                  </Field>
                  <Field label={t('entities.fields.acquisitionDate')}>
                    <DateInput value={f.acquisitionDate} onChange={(v) => setF({ ...f, acquisitionDate: v })} />
                  </Field>
                  <Field label={t('entities.fields.acquisitionEquity', { currency: f.currencyCode })}>
                    <NumberInput step="any" value={f.acquisitionEquity} onChange={(e) => setF({ ...f, acquisitionEquity: e.target.value })} />
                  </Field>
                  {f.currencyCode !== 'IDR' && (
                    <Field label={t('entities.fields.equityRate')} hint={t('entities.fields.equityRateHint')}>
                      <NumberInput min={0} step="any" value={f.equityRate} onChange={(e) => setF({ ...f, equityRate: e.target.value })} />
                    </Field>
                  )}
                </div>
              </fieldset>
              <label className="flex items-center gap-2 text-sm">
                <Checkbox checked={f.isActive} onCheckedChange={(v) => setF({ ...f, isActive: v === true })} />
                {t('entities.fields.active')}
              </label>
            </>
          )}
          <Field label={t('entities.fields.notes')}><Textarea rows={2} value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!ok || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
