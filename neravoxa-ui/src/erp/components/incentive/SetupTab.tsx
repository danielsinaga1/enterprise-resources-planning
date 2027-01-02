/**
 * Pengaturan rebate & komisi: master sales (mitra penerima komisi), aturan tarif komisi (sales × pelanggan × barang), serta
 * dasar komisi dan akun rebate / beban komisi / utang komisi.
 */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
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
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ComboboxFilter, ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import ScopeFields, { customerScopeLabel, emptyScope, itemScopeLabel, scopeBody, scopeComplete, scopeFromRow, type ScopeForm } from '../pricing/ScopeFields';
import { SP_BASE, STATUS_TONE, useIncentiveSettings, usePostingAccounts, useSalespeople, type Salesperson } from '../pricing/common';
import { SI_BASE, errorMessage, num, percent, type CommissionRule } from './common';

const SECTIONS = ['salespeople', 'rules', 'settings'] as const;
type Section = (typeof SECTIONS)[number];

export default function SetupTab({ canEdit, canPost }: { canEdit: boolean; canPost: boolean }) {
  const { t } = useTranslation('incentive');
  const [section, setSection] = useState<Section>('salespeople');
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('setup.sectionsLabel')}>
        {SECTIONS.map((s) => (
          <button key={s} type="button" aria-pressed={section === s} onClick={() => setSection(s)}
            className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors',
              section === s ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
            {t(`setup.sections.${s}`)}
          </button>
        ))}
      </div>
      {section === 'salespeople' && <SalespeopleSection canEdit={canEdit} />}
      {section === 'rules' && <RulesSection canEdit={canEdit} />}
      {section === 'settings' && <SettingsSection canPost={canPost} />}
    </div>
  );
}

// ───────────────────────────── sales ─────────────────────────────

function SalespeopleSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('incentive');
  const list = useListState();
  const [editing, setEditing] = useState<Salesperson | 'new' | null>(null);
  const query = useQuery({
    queryKey: ['sales-pricing', 'salespeople', list.params],
    queryFn: async () => (await api.get<Paginated<Salesperson>>(`${SP_BASE}/salespeople`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<Salesperson>[]>(
    () => [
      {
        id: 'name', header: t('setup.salespeople.cols.name'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            {canEdit ? <DocumentLink className="font-sans text-sm" onClick={() => setEditing(row.original)}>{row.original.name}</DocumentLink>
              : <span className="font-medium">{row.original.name}</span>}
            <span className="font-mono text-xs text-muted-foreground">{row.original.code}</span>
          </div>
        ),
      },
      { id: 'party', header: t('setup.salespeople.cols.party'), cell: ({ row }) => <span className="text-sm">{row.original.partyName ?? '—'}</span> },
      { id: 'contact', header: t('setup.salespeople.cols.contact'), cell: ({ row }) => <span className="text-sm">{[row.original.phone, row.original.email].filter(Boolean).join(' · ') || '—'}</span> },
      { id: 'customers', header: t('setup.salespeople.cols.customers'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.customerCount}</span> },
      { id: 'rules', header: t('setup.salespeople.cols.rules'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.ruleCount}</span> },
      {
        id: 'status', header: t('common.status'),
        cell: ({ row }) => row.original.isActive ? <StatusBadge status="Active" label={t('common.active')} tone="success" />
          : <StatusBadge status="Inactive" label={t('common.inactive')} tone="neutral" />,
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('setup.salespeople.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('setup.salespeople.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('setup.salespeople.create')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('setup.sections.salespeople')}
        itemLabel={t('setup.salespeople.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('setup.salespeople.empty.title'), description: t('setup.salespeople.empty.description') }}
      />
      {editing && <SalespersonDialog person={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function SalespersonDialog({ person, onClose }: { person: Salesperson | null; onClose: () => void }) {
  const { t } = useTranslation('incentive');
  const queryClient = useQueryClient();
  const [f, setF] = useState({
    code: person?.code ?? '', name: person?.name ?? '', partyId: person?.partyId ?? '', phone: person?.phone ?? '', email: person?.email ?? '',
    isActive: person?.isActive ?? true, notes: person?.notes ?? '',
  });
  const party = usePartyPicker({ selectedId: f.partyId || null, known: person?.partyId && person.partyName ? { id: person.partyId, name: person.partyName } : null });
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const done = (msg: string) => { toast.success(msg); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); onClose(); };
  const save = useMutation({
    mutationFn: async () => {
      const body = { code: f.code.trim(), name: f.name.trim(), partyId: f.partyId || null, phone: f.phone.trim() || null, email: f.email.trim() || null,
        isActive: f.isActive, notes: f.notes.trim() || null, userId: person?.userId ?? null };
      return person ? api.put(`${SP_BASE}/salespeople/${person.id}`, body) : api.post(`${SP_BASE}/salespeople`, body);
    },
    onSuccess: () => done(t('setup.salespeople.saved')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${SP_BASE}/salespeople/${person?.id}`),
    onSuccess: () => done(t('setup.salespeople.deleted')),
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const valid = f.code.trim() !== '' && f.name.trim() !== '';
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{person ? t('setup.salespeople.editTitle') : t('setup.salespeople.create')}</DialogTitle>
          <DialogDescription>{t('setup.salespeople.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('setup.salespeople.fields.code')} required><Input value={f.code} maxLength={30} onChange={(e) => setF({ ...f, code: e.target.value })} /></Field>
            <Field label={t('setup.salespeople.fields.name')} required className="sm:col-span-2"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          </div>
          <ComboboxField label={t('setup.salespeople.fields.party')} hint={t('setup.salespeople.fields.partyHint')} {...party.pickerProps} value={f.partyId}
            onChange={(v) => setF({ ...f, partyId: v })} placeholder={t('setup.salespeople.fields.partyPlaceholder')} />
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('setup.salespeople.fields.phone')}><Input value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} /></Field>
            <Field label={t('setup.salespeople.fields.email')}><Input type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} /></Field>
          </div>
          <label className="flex items-center gap-3">
            <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
            <span className="text-sm">{t('common.active')}</span>
          </label>
          <Field label={t('common.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {person && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('setup.salespeople.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('setup.salespeople.deleteConfirm')}
          description={t('setup.salespeople.deleteHint')} confirmLabel={t('setup.salespeople.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── aturan komisi ─────────────────────────────

const RULE_FILTERS = ['status', 'salespersonId'] as const;

function RulesSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('incentive');
  const { t: tp } = useTranslation('pricing');
  const list = useListState({ filters: RULE_FILTERS });
  const { data: salespeople } = useSalespeople();
  const [editing, setEditing] = useState<CommissionRule | 'new' | null>(null);
  const query = useQuery({
    queryKey: ['sales-incentives', 'commission-rules', list.params],
    queryFn: async () => (await api.get<Paginated<CommissionRule>>(`${SI_BASE}/commission-rules`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<CommissionRule>[]>(
    () => [
      {
        id: 'salesperson', header: t('commission.salesperson'),
        cell: ({ row }) => canEdit ? (
          <DocumentLink className="font-sans text-sm" onClick={() => setEditing(row.original)}>{row.original.salespersonName ?? t('commission.allSalespeople')}</DocumentLink>
        ) : <span className="text-sm">{row.original.salespersonName ?? t('commission.allSalespeople')}</span>,
      },
      { id: 'customer', header: t('rebates.cols.customer'), cell: ({ row }) => <span className="text-sm">{customerScopeLabel(row.original, tp)}</span> },
      { id: 'item', header: t('rebates.cols.item'), cell: ({ row }) => <span className="text-sm">{itemScopeLabel(row.original, tp)}</span> },
      { id: 'rate', header: t('commission.cols.rate'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-medium">{percent(row.original.ratePct)}</span> },
      {
        id: 'validity', header: t('rebates.cols.validity'),
        cell: ({ row }) => (
          <span className="text-sm">
            {row.original.validFrom || row.original.validTo
              ? `${row.original.validFrom ? formatDate(row.original.validFrom) : '…'} – ${row.original.validTo ? formatDate(row.original.validTo) : '…'}` : tp('lists.always')}
          </span>
        ),
      },
      {
        id: 'status', header: t('common.status'),
        cell: ({ row }) => <StatusBadge status={row.original.status} label={tp(`lists.status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />,
      },
    ],
    [t, tp, canEdit],
  );
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('setup.rules.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('setup.rules.searchPlaceholder')}
        status={{ key: 'status', label: t('common.status'), allLabel: t('common.allStatus'),
          options: (['Active', 'Scheduled', 'Expired', 'Inactive'] as const).map((v) => ({ value: v, label: tp(`lists.status.${v}`) })) }}
        actions={canEdit ? <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('setup.rules.create')}</Button> : undefined}>
        <ComboboxFilter label={t('commission.salesperson')} value={list.filters.salespersonId} allLabel={t('commission.allSalespeople')}
          options={(salespeople ?? []).map((s) => ({ value: s.id, label: s.name }))} onChange={(v) => list.setFilter('salespersonId', v)} className="w-full sm:w-56" />
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('setup.sections.rules')}
        itemLabel={t('setup.rules.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('setup.rules.empty.title'), description: t('setup.rules.empty.description') }}
      />
      {editing && <RuleDialog rule={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function RuleDialog({ rule, onClose }: { rule: CommissionRule | null; onClose: () => void }) {
  const { t } = useTranslation('incentive');
  const { t: tp } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data: salespeople } = useSalespeople();
  const [f, setF] = useState({
    salespersonId: rule?.salespersonId ?? NONE_VALUE, ratePct: rule ? String(num(rule.ratePct)) : '', validFrom: rule?.validFrom ?? '',
    validTo: rule?.validTo ?? '', isActive: rule?.isActive ?? true, notes: rule?.notes ?? '',
  });
  const [scope, setScope] = useState<ScopeForm>(rule ? scopeFromRow(rule) : emptyScope());
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const done = (msg: string) => { toast.success(msg); queryClient.invalidateQueries({ queryKey: ['sales-incentives'] }); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); onClose(); };
  const save = useMutation({
    mutationFn: async () => {
      const body = { salespersonId: f.salespersonId === NONE_VALUE ? null : f.salespersonId, ...scopeBody(scope), ratePct: Number(f.ratePct),
        validFrom: f.validFrom || null, validTo: f.validTo || null, isActive: f.isActive, notes: f.notes.trim() || null };
      return rule ? api.put(`${SI_BASE}/commission-rules/${rule.id}`, body) : api.post(`${SI_BASE}/commission-rules`, body);
    },
    onSuccess: () => done(t('setup.rules.saved')),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${SI_BASE}/commission-rules/${rule?.id}`),
    onSuccess: () => done(t('setup.rules.deleted')),
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const rate = Number(f.ratePct);
  const valid = f.ratePct !== '' && rate >= 0 && rate <= 100 && scopeComplete(scope);
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{rule ? t('setup.rules.editTitle') : t('setup.rules.create')}</DialogTitle>
          <DialogDescription>{t('setup.rules.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <Field label={t('commission.salesperson')} hint={t('setup.rules.salespersonHint')}>
            {(control) => (
              <Select value={f.salespersonId} onValueChange={(v) => setF({ ...f, salespersonId: v })}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value={NONE_VALUE}>{t('commission.allSalespeople')}</SelectItem>
                  {(salespeople ?? []).map((s) => <SelectItem key={s.id} value={s.id}>{s.code} · {s.name}</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          <ScopeFields value={scope} onChange={setScope} knownPartyName={rule?.partyName} />
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('setup.rules.rate')} required>
              <NumberInput min={0} max={100} step="any" value={f.ratePct} onChange={(e) => setF({ ...f, ratePct: e.target.value })} />
            </Field>
            <Field label={tp('lists.fields.validFrom')}><DateInput value={f.validFrom} onChange={(v) => setF({ ...f, validFrom: v })} /></Field>
            <Field label={tp('lists.fields.validTo')}><DateInput value={f.validTo} onChange={(v) => setF({ ...f, validTo: v })} /></Field>
          </div>
          <label className="flex items-center gap-3">
            <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
            <span className="text-sm">{t('common.active')}</span>
          </label>
          <Field label={t('common.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <p className="rounded-md bg-muted/50 px-3 py-2 text-xs text-muted-foreground">{t('setup.rules.priorityNote')}</p>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {rule && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('setup.rules.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('setup.rules.deleteConfirm')}
          description={t('setup.rules.deleteHint')} confirmLabel={t('setup.rules.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── pengaturan ─────────────────────────────

function SettingsSection({ canPost }: { canPost: boolean }) {
  const { t } = useTranslation('incentive');
  const queryClient = useQueryClient();
  const { data } = useIncentiveSettings();
  const { data: accounts } = usePostingAccounts();
  const [f, setF] = useState({ commissionBasis: 'Invoiced', rebateAccountId: NONE_VALUE, commissionExpenseAccountId: NONE_VALUE, commissionPayableAccountId: NONE_VALUE });
  const [error, setError] = useState('');
  useEffect(() => {
    if (data) {
      setF({
        commissionBasis: data.commissionBasis,
        rebateAccountId: data.rebateAccountId ?? NONE_VALUE,
        commissionExpenseAccountId: data.commissionExpenseAccountId ?? NONE_VALUE,
        commissionPayableAccountId: data.commissionPayableAccountId ?? NONE_VALUE,
      });
    }
  }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${SP_BASE}/incentive-settings`, {
      commissionBasis: f.commissionBasis,
      rebateAccountId: f.rebateAccountId === NONE_VALUE ? null : f.rebateAccountId,
      commissionExpenseAccountId: f.commissionExpenseAccountId === NONE_VALUE ? null : f.commissionExpenseAccountId,
      commissionPayableAccountId: f.commissionPayableAccountId === NONE_VALUE ? null : f.commissionPayableAccountId,
    }),
    onSuccess: () => { toast.success(t('setup.settings.saved')); setError(''); queryClient.invalidateQueries({ queryKey: ['sales-pricing', 'incentive-settings'] }); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const pick = (key: 'rebateAccountId' | 'commissionExpenseAccountId' | 'commissionPayableAccountId', types: string[], label: string, hint: string) => (
    <Field label={label} hint={hint}>
      {(control) => (
        <Select value={f[key]} onValueChange={(v) => setF({ ...f, [key]: v })}>
          <SelectTrigger {...control}><SelectValue /></SelectTrigger>
          <SelectContent>
            <SelectItem value={NONE_VALUE}>{t('setup.settings.notSet')}</SelectItem>
            {(accounts ?? []).filter((a) => types.includes(a.rootType)).map((a) => <SelectItem key={a.id} value={a.id}>{a.accountNumber} {a.name}</SelectItem>)}
          </SelectContent>
        </Select>
      )}
    </Field>
  );
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('setup.settings.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-4">
        <fieldset disabled={!canPost} className="space-y-4">
          <legend className="sr-only">{t('setup.settings.title')}</legend>
          <div role="radiogroup" aria-label={t('setup.settings.basis')} className="grid gap-2 sm:grid-cols-2">
            {(['Invoiced', 'Paid'] as const).map((b) => (
              <label key={b} className={cn('flex cursor-pointer flex-col gap-1 rounded-md border p-3 text-sm', f.commissionBasis === b ? 'border-primary bg-primary-subtle/40' : 'border-border')}>
                <span className="flex items-center gap-2 font-medium">
                  <input type="radio" name="commission-basis" value={b} checked={f.commissionBasis === b} onChange={() => setF({ ...f, commissionBasis: b })} className="accent-primary" />
                  {t(`commission.basis.${b}`)}
                </span>
                <span className="text-xs text-muted-foreground">{t(`setup.settings.basisHint.${b}`)}</span>
              </label>
            ))}
          </div>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-3">
            {pick('rebateAccountId', ['REVENUE', 'EXPENSE'], t('setup.settings.rebateAccount'), t('setup.settings.rebateAccountHint'))}
            {pick('commissionExpenseAccountId', ['EXPENSE'], t('setup.settings.expenseAccount'), t('setup.settings.expenseAccountHint'))}
            {pick('commissionPayableAccountId', ['LIABILITY'], t('setup.settings.payableAccount'), t('setup.settings.payableAccountHint'))}
          </div>
        </fieldset>
        {!canPost && <p className="text-xs text-muted-foreground">{t('setup.settings.noCap')}</p>}
        <FormError message={error} />
        {canPost && (
          <div className="flex justify-end">
            <Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
          </div>
        )}
      </CardContent>
    </Card>
  );
}
