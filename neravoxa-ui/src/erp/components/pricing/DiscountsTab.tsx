/**
 * Diskon penjualan (padanan IFS "Discount Agreement" + "Customer/Sales Part Discount Group"): aturan diskon pelanggan /
 * grup pelanggan × barang / grup barang dengan kuantitas minimum dan masa berlaku, cara gabung dengan diskon daftar
 * harga, serta master grup pelanggan dan grup barang beserta anggotanya.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2, X } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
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
import ScopeFields, { customerScopeLabel, emptyScope, itemScopeLabel, scopeBody, scopeComplete, scopeFromRow, type ScopeForm } from './ScopeFields';
import {
  SP_BASE,
  STATUS_TONE,
  errorMessage,
  num,
  useIncentiveSettings,
  useServiceItemOptions,
  type CustomerGroup,
  type DiscountMode,
  type DiscountRule,
  type ItemGroup,
  type Membership,
} from './common';

const SECTIONS = ['rules', 'customerGroups', 'itemGroups'] as const;
type Section = (typeof SECTIONS)[number];

export default function DiscountsTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('pricing');
  const [section, setSection] = useState<Section>('rules');
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('discounts.sectionsLabel')}>
        {SECTIONS.map((s) => (
          <button key={s} type="button" aria-pressed={section === s} onClick={() => setSection(s)}
            className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors',
              section === s ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
            {t(`discounts.sections.${s}`)}
          </button>
        ))}
      </div>
      {section === 'rules' && <RulesSection canEdit={canEdit} />}
      {section === 'customerGroups' && <CustomerGroupsSection canEdit={canEdit} />}
      {section === 'itemGroups' && <ItemGroupsSection canEdit={canEdit} />}
    </div>
  );
}

function validityText(from: string | null, to: string | null, t: (k: string, o?: Record<string, unknown>) => string): string {
  if (from && to) return `${formatDate(from)} – ${formatDate(to)}`;
  if (from) return t('lists.from', { date: formatDate(from) });
  if (to) return t('lists.until', { date: formatDate(to) });
  return t('lists.always');
}

// ───────────────────────────── aturan diskon ─────────────────────────────

const RULE_FILTERS = ['status'] as const;

function ModeSwitch({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data } = useIncentiveSettings();
  const mode: DiscountMode = data?.discountMode ?? 'Cascade';
  const save = useMutation({
    mutationFn: (m: DiscountMode) => api.put(`${SP_BASE}/incentive-settings`, { discountMode: m }),
    onSuccess: () => { toast.success(t('discounts.mode.saved')); queryClient.invalidateQueries({ queryKey: ['sales-pricing', 'incentive-settings'] }); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  return (
    <div className="rounded-md border border-border p-3">
      <p className="text-sm font-medium">{t('discounts.mode.title')}</p>
      <p className="mb-2 text-xs text-muted-foreground">{t('discounts.mode.hint')}</p>
      <div role="radiogroup" aria-label={t('discounts.mode.title')} className="grid gap-2 sm:grid-cols-2">
        {(['Cascade', 'Additive'] as const).map((m) => (
          <label key={m} className={cn('flex cursor-pointer flex-col gap-0.5 rounded-md border p-2.5 text-sm',
            mode === m ? 'border-primary bg-primary-subtle/40' : 'border-border', !canEdit && 'cursor-default opacity-80')}>
            <span className="flex items-center gap-2 font-medium">
              <input type="radio" name="discount-mode" value={m} checked={mode === m} disabled={!canEdit || save.isPending}
                onChange={() => save.mutate(m)} className="accent-primary" />
              {t(`discounts.mode.${m}.label`)}
            </span>
            <span className="text-xs text-muted-foreground">{t(`discounts.mode.${m}.hint`)}</span>
          </label>
        ))}
      </div>
    </div>
  );
}

function RulesSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('pricing');
  const list = useListState({ filters: RULE_FILTERS });
  const [editing, setEditing] = useState<DiscountRule | 'new' | null>(null);
  const query = useQuery({
    queryKey: ['sales-pricing', 'discount-rules', list.params],
    queryFn: async () => (await api.get<Paginated<DiscountRule>>(`${SP_BASE}/discount-rules`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<DiscountRule>[]>(
    () => [
      {
        id: 'name',
        header: t('discounts.rules.cols.rule'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            {canEdit ? <DocumentLink className="font-sans text-sm" onClick={() => setEditing(row.original)}>{row.original.name}</DocumentLink>
              : <span className="font-medium">{row.original.name}</span>}
            <span className="font-mono text-xs text-muted-foreground">{row.original.code}</span>
          </div>
        ),
      },
      { id: 'customer', header: t('discounts.rules.cols.customer'), cell: ({ row }) => <span className="text-sm">{customerScopeLabel(row.original, t)}</span> },
      { id: 'item', header: t('discounts.rules.cols.item'), cell: ({ row }) => <span className="text-sm">{itemScopeLabel(row.original, t)}</span> },
      {
        id: 'minQty', header: t('discounts.rules.cols.minQty'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{num(row.original.minQty) ? num(row.original.minQty).toLocaleString('id-ID') : '—'}</span>,
      },
      { id: 'pct', header: t('discounts.rules.cols.discount'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-medium">{num(row.original.discountPct)}%</span> },
      { id: 'validity', header: t('lists.cols.validity'), cell: ({ row }) => <span className="text-sm">{validityText(row.original.validFrom, row.original.validTo, t)}</span> },
      {
        id: 'status', header: t('common.status'),
        cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`lists.status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />,
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <ModeSwitch canEdit={canEdit} />
      <p className="text-sm text-muted-foreground">{t('discounts.rules.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('discounts.rules.searchPlaceholder')}
        status={{ key: 'status', label: t('common.status'), allLabel: t('discounts.allStatus'),
          options: (['Active', 'Scheduled', 'Expired', 'Inactive'] as const).map((v) => ({ value: v, label: t(`lists.status.${v}`) })) }}
        actions={canEdit ? <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('discounts.rules.create')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('discounts.rules.tableLabel')}
        itemLabel={t('discounts.rules.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('discounts.rules.empty.title'), description: t('discounts.rules.empty.description') }}
      />
      {editing && <RuleDialog rule={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function RuleDialog({ rule, onClose }: { rule: DiscountRule | null; onClose: () => void }) {
  const { t } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const [f, setF] = useState({
    code: rule?.code ?? '', name: rule?.name ?? '', minQty: rule && num(rule.minQty) ? String(num(rule.minQty)) : '',
    discountPct: rule ? String(num(rule.discountPct)) : '', validFrom: rule?.validFrom ?? '', validTo: rule?.validTo ?? '',
    isActive: rule?.isActive ?? true, notes: rule?.notes ?? '',
  });
  const [scope, setScope] = useState<ScopeForm>(rule ? scopeFromRow(rule) : emptyScope());
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const done = (msg: string) => { toast.success(msg); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); onClose(); };
  const save = useMutation({
    mutationFn: async () => {
      const body = {
        code: f.code.trim(), name: f.name.trim(), ...scopeBody(scope), minQty: f.minQty === '' ? 0 : Number(f.minQty),
        discountPct: Number(f.discountPct), validFrom: f.validFrom || null, validTo: f.validTo || null, isActive: f.isActive, notes: f.notes.trim() || null,
      };
      return rule ? api.put(`${SP_BASE}/discount-rules/${rule.id}`, body) : api.post(`${SP_BASE}/discount-rules`, body);
    },
    onSuccess: () => done(t('discounts.rules.saved')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${SP_BASE}/discount-rules/${rule?.id}`),
    onSuccess: () => done(t('discounts.rules.deleted')),
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const pct = Number(f.discountPct);
  const valid = f.code.trim() !== '' && f.name.trim() !== '' && f.discountPct !== '' && pct > 0 && pct <= 100 && scopeComplete(scope);
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{rule ? t('discounts.rules.editTitle') : t('discounts.rules.create')}</DialogTitle>
          <DialogDescription>{t('discounts.rules.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
            <Field label={t('lists.fields.code')} required><Input value={f.code} maxLength={30} onChange={(e) => setF({ ...f, code: e.target.value })} /></Field>
            <Field label={t('lists.fields.name')} required className="sm:col-span-3"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          </div>
          <ScopeFields value={scope} onChange={setScope} knownPartyName={rule?.partyName} />
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
            <Field label={t('discounts.rules.fields.discount')} required>
              <NumberInput min={0} max={100} step="any" value={f.discountPct} onChange={(e) => setF({ ...f, discountPct: e.target.value })} />
            </Field>
            <Field label={t('discounts.rules.fields.minQty')} hint={t('discounts.rules.fields.minQtyHint')}>
              <NumberInput min={0} step="any" value={f.minQty} placeholder="0" onChange={(e) => setF({ ...f, minQty: e.target.value })} />
            </Field>
            <Field label={t('lists.fields.validFrom')}><DateInput value={f.validFrom} onChange={(v) => setF({ ...f, validFrom: v })} /></Field>
            <Field label={t('lists.fields.validTo')}><DateInput value={f.validTo} onChange={(v) => setF({ ...f, validTo: v })} /></Field>
          </div>
          <label className="flex items-center gap-3">
            <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
            <span className="text-sm">{t('lists.fields.active')}</span>
          </label>
          <Field label={t('lists.fields.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <p className="rounded-md bg-muted/50 px-3 py-2 text-xs text-muted-foreground">{t('discounts.rules.priorityNote')}</p>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {rule && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('discounts.rules.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('discounts.rules.deleteConfirm')}
          description={t('discounts.rules.deleteHint')} confirmLabel={t('discounts.rules.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── grup pelanggan ─────────────────────────────

function useGroupColumns<T extends CustomerGroup | ItemGroup>(canEdit: boolean, onOpen: (g: T) => void, memberHeader: string) {
  const { t } = useTranslation('pricing');
  return useMemo<ColumnDef<T>[]>(
    () => [
      {
        id: 'name',
        header: t('discounts.groups.cols.group'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            {canEdit ? <DocumentLink className="font-sans text-sm" onClick={() => onOpen(row.original)}>{row.original.name}</DocumentLink>
              : <span className="font-medium">{row.original.name}</span>}
            <span className="font-mono text-xs text-muted-foreground">{row.original.code}</span>
          </div>
        ),
      },
      { id: 'members', header: memberHeader, meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.memberCount}</span> },
      { id: 'rules', header: t('discounts.groups.cols.rules'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.discountRuleCount}</span> },
      { id: 'rebates', header: t('discounts.groups.cols.rebates'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.rebateCount}</span> },
      {
        id: 'status', header: t('common.status'),
        cell: ({ row }) => row.original.isActive ? <StatusBadge status="Active" label={t('discounts.groups.active')} tone="success" />
          : <StatusBadge status="Inactive" label={t('lists.status.Inactive')} tone="neutral" />,
      },
    ],
    [t, canEdit, onOpen, memberHeader],
  );
}

function CustomerGroupsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('pricing');
  const list = useListState();
  const [editing, setEditing] = useState<{ id: string | null } | null>(null);
  const query = useQuery({
    queryKey: ['sales-pricing', 'customer-groups', list.params],
    queryFn: async () => (await api.get<Paginated<CustomerGroup>>(`${SP_BASE}/customer-groups`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useGroupColumns<CustomerGroup>(canEdit, (g) => setEditing({ id: g.id }), t('discounts.groups.cols.customers'));
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('discounts.groups.customerHint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('discounts.groups.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing({ id: null })}><Plus aria-hidden />{t('discounts.groups.createCustomer')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('discounts.sections.customerGroups')}
        itemLabel={t('discounts.groups.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing({ id: r.id }) : undefined}
        empty={{ title: t('discounts.groups.emptyCustomer.title'), description: t('discounts.groups.emptyCustomer.description') }}
      />
      {editing && <CustomerGroupDialog id={editing.id} onClose={() => setEditing(null)} />}
    </div>
  );
}

function GroupHeaderFields({ f, setF }: { f: { code: string; name: string; notes: string; isActive: boolean }; setF: (v: { code: string; name: string; notes: string; isActive: boolean }) => void }) {
  const { t } = useTranslation('pricing');
  return (
    <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
      <Field label={t('lists.fields.code')} required><Input value={f.code} maxLength={30} onChange={(e) => setF({ ...f, code: e.target.value })} /></Field>
      <Field label={t('lists.fields.name')} required className="sm:col-span-3"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
      <Field label={t('lists.fields.notes')} className="sm:col-span-3"><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
      <label className="flex items-center gap-3 sm:pt-6">
        <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
        <span className="text-sm">{t('lists.fields.active')}</span>
      </label>
    </div>
  );
}

function CustomerGroupDialog({ id, onClose }: { id: string | null; onClose: () => void }) {
  const { t } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data: existing } = useQuery({
    queryKey: ['sales-pricing', 'customer-group', id],
    queryFn: async () => (await api.get<CustomerGroup>(`${SP_BASE}/customer-groups/${id}`)).data,
    enabled: !!id,
  });
  const { data: memberships } = useQuery({
    queryKey: ['sales-pricing', 'customer-groups', 'members'],
    queryFn: async () => (await api.get<Membership[]>(`${SP_BASE}/customer-groups/members`)).data,
  });
  const [f, setF] = useState({ code: '', name: '', notes: '', isActive: true });
  const [members, setMembers] = useState<Array<{ partyId: string; partyName: string }>>([]);
  const [pick, setPick] = useState('');
  const [loaded, setLoaded] = useState<string | null>(null);
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const party = usePartyPicker({ type: 'Customer', selectedId: pick || null });
  if (existing && loaded !== existing.id) {
    setLoaded(existing.id);
    setF({ code: existing.code, name: existing.name, notes: existing.notes ?? '', isActive: existing.isActive });
    setMembers((existing.members ?? []).map((m) => ({ partyId: m.partyId, partyName: m.partyName })));
  }
  const otherGroup = (partyId: string) => (memberships ?? []).find((m) => m.partyId === partyId && m.groupId !== id);
  const addMember = (partyId: string) => {
    setPick('');
    if (!partyId || members.some((m) => m.partyId === partyId)) return;
    const option = party.pickerProps.options.find((o) => o.value === partyId);
    setMembers((prev) => [...prev, { partyId, partyName: option?.label ?? partyId }]);
  };
  const done = (msg: string) => { toast.success(msg); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); onClose(); };
  const save = useMutation({
    mutationFn: async () => {
      const body = { code: f.code.trim(), name: f.name.trim(), notes: f.notes.trim() || null, isActive: f.isActive, memberIds: members.map((m) => m.partyId) };
      return id ? api.put(`${SP_BASE}/customer-groups/${id}`, body) : api.post(`${SP_BASE}/customer-groups`, body);
    },
    onSuccess: () => done(t('discounts.groups.saved')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${SP_BASE}/customer-groups/${id}`),
    onSuccess: () => done(t('discounts.groups.deleted')),
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const valid = f.code.trim() !== '' && f.name.trim() !== '';
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{id ? t('discounts.groups.editCustomer') : t('discounts.groups.createCustomer')}</DialogTitle>
          <DialogDescription>{t('discounts.groups.customerDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <GroupHeaderFields f={f} setF={setF} />
          <div className="min-w-0 space-y-2">
            <p className="text-sm font-medium">{t('discounts.groups.members', { count: members.length })}</p>
            <ComboboxField label={t('discounts.groups.addCustomer')} {...party.pickerProps} value={pick} onChange={addMember}
              placeholder={t('scope.partyPlaceholder')} />
            {members.length === 0 ? <p className="text-sm text-muted-foreground">{t('discounts.groups.noMembers')}</p> : (
              <ul className="divide-y divide-border rounded-md border border-border" aria-label={t('discounts.groups.memberList')}>
                {members.map((m) => {
                  const other = otherGroup(m.partyId);
                  return (
                    <li key={m.partyId} className="flex items-center justify-between gap-2 px-3 py-1.5">
                      <span className="min-w-0">
                        <span className="block truncate text-sm">{m.partyName}</span>
                        {other && <span className="block text-xs text-warning-text">{t('discounts.groups.moveFrom', { code: other.groupCode })}</span>}
                      </span>
                      <Button variant="ghost" size="icon" aria-label={t('discounts.groups.removeMember', { name: m.partyName })}
                        onClick={() => setMembers((prev) => prev.filter((x) => x.partyId !== m.partyId))}><X aria-hidden /></Button>
                    </li>
                  );
                })}
              </ul>
            )}
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {id && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('discounts.groups.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('discounts.groups.deleteConfirm')}
          description={t('discounts.groups.deleteHint')} confirmLabel={t('discounts.groups.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── grup barang ─────────────────────────────

function ItemGroupsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('pricing');
  const list = useListState();
  const [editing, setEditing] = useState<{ id: string | null } | null>(null);
  const query = useQuery({
    queryKey: ['sales-pricing', 'item-groups', list.params],
    queryFn: async () => (await api.get<Paginated<ItemGroup>>(`${SP_BASE}/item-groups`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useGroupColumns<ItemGroup>(canEdit, (g) => setEditing({ id: g.id }), t('discounts.groups.cols.items'));
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('discounts.groups.itemHint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('discounts.groups.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing({ id: null })}><Plus aria-hidden />{t('discounts.groups.createItem')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('discounts.sections.itemGroups')}
        itemLabel={t('discounts.groups.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing({ id: r.id }) : undefined}
        empty={{ title: t('discounts.groups.emptyItem.title'), description: t('discounts.groups.emptyItem.description') }}
      />
      {editing && <ItemGroupDialog id={editing.id} onClose={() => setEditing(null)} />}
    </div>
  );
}

interface ItemMember {
  type: 'product' | 'service';
  id: string;
  label: string;
}

function ItemGroupDialog({ id, onClose }: { id: string | null; onClose: () => void }) {
  const { t } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions();
  const { data: services } = useServiceItemOptions();
  const { data: existing } = useQuery({
    queryKey: ['sales-pricing', 'item-group', id],
    queryFn: async () => (await api.get<ItemGroup>(`${SP_BASE}/item-groups/${id}`)).data,
    enabled: !!id,
  });
  const { data: memberships } = useQuery({
    queryKey: ['sales-pricing', 'item-groups', 'members'],
    queryFn: async () => (await api.get<Membership[]>(`${SP_BASE}/item-groups/members`)).data,
  });
  const [f, setF] = useState({ code: '', name: '', notes: '', isActive: true });
  const [members, setMembers] = useState<ItemMember[]>([]);
  const [pickType, setPickType] = useState<'product' | 'service'>('product');
  const [loaded, setLoaded] = useState<string | null>(null);
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  if (existing && loaded !== existing.id) {
    setLoaded(existing.id);
    setF({ code: existing.code, name: existing.name, notes: existing.notes ?? '', isActive: existing.isActive });
    setMembers((existing.members ?? []).map((m) => ({
      type: m.serviceItemId ? 'service' : 'product', id: m.serviceItemId ?? m.inventoryItemId ?? '', label: `${m.code} · ${m.name}`,
    })));
  }
  const options = (pickType === 'product' ? items : services) ?? [];
  const otherGroup = (m: ItemMember) => (memberships ?? []).find((x) => (m.type === 'product' ? x.inventoryItemId : x.serviceItemId) === m.id && x.groupId !== id);
  const addMember = (value: string) => {
    if (!value || members.some((m) => m.type === pickType && m.id === value)) return;
    const o = options.find((x) => x.value === value);
    setMembers((prev) => [...prev, { type: pickType, id: value, label: o?.label ?? value }]);
  };
  const done = (msg: string) => { toast.success(msg); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); onClose(); };
  const save = useMutation({
    mutationFn: async () => {
      const body = {
        code: f.code.trim(), name: f.name.trim(), notes: f.notes.trim() || null, isActive: f.isActive,
        members: members.map((m) => (m.type === 'product' ? { inventoryItemId: m.id } : { serviceItemId: m.id })),
      };
      return id ? api.put(`${SP_BASE}/item-groups/${id}`, body) : api.post(`${SP_BASE}/item-groups`, body);
    },
    onSuccess: () => done(t('discounts.groups.saved')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${SP_BASE}/item-groups/${id}`),
    onSuccess: () => done(t('discounts.groups.deleted')),
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const valid = f.code.trim() !== '' && f.name.trim() !== '';
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{id ? t('discounts.groups.editItem') : t('discounts.groups.createItem')}</DialogTitle>
          <DialogDescription>{t('discounts.groups.itemDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <GroupHeaderFields f={f} setF={setF} />
          <div className="min-w-0 space-y-2">
            <p className="text-sm font-medium">{t('discounts.groups.members', { count: members.length })}</p>
            <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-[10rem_minmax(0,1fr)]">
              <Field label={t('lists.rows.type')}>
                {(control) => (
                  <Select value={pickType} onValueChange={(v) => setPickType(v as 'product' | 'service')}>
                    <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                    <SelectContent>
                      <SelectItem value="product">{t('lists.rows.product')}</SelectItem>
                      <SelectItem value="service">{t('lists.rows.service')}</SelectItem>
                    </SelectContent>
                  </Select>
                )}
              </Field>
              <ComboboxField label={t('discounts.groups.addItem')} value="" onChange={addMember}
                options={options.map((o) => ({ value: o.value, label: o.label }))}
                placeholder={t(pickType === 'product' ? 'lists.rows.itemPlaceholder' : 'lists.rows.servicePlaceholder')} />
            </div>
            {members.length === 0 ? <p className="text-sm text-muted-foreground">{t('discounts.groups.noMembers')}</p> : (
              <ul className="divide-y divide-border rounded-md border border-border" aria-label={t('discounts.groups.memberList')}>
                {members.map((m) => {
                  const other = otherGroup(m);
                  return (
                    <li key={`${m.type}:${m.id}`} className="flex items-center justify-between gap-2 px-3 py-1.5">
                      <span className="min-w-0">
                        <span className="block truncate text-sm">{m.label}</span>
                        <span className="block text-xs text-muted-foreground">
                          {t(m.type === 'product' ? 'lists.rows.product' : 'lists.rows.service')}
                          {other && <span className="text-warning-text"> · {t('discounts.groups.moveFrom', { code: other.groupCode })}</span>}
                        </span>
                      </span>
                      <Button variant="ghost" size="icon" aria-label={t('discounts.groups.removeMember', { name: m.label })}
                        onClick={() => setMembers((prev) => prev.filter((x) => !(x.type === m.type && x.id === m.id)))}><X aria-hidden /></Button>
                    </li>
                  );
                })}
              </ul>
            )}
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {id && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('discounts.groups.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('discounts.groups.deleteConfirm')}
          description={t('discounts.groups.deleteHint')} confirmLabel={t('discounts.groups.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}
