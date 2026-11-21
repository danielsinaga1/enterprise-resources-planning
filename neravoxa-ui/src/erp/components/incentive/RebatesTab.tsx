/**
 * Rebate penjualan (padanan IFS "Rebate Agreement" + "Rebate Settlement"): perjanjian per pelanggan atau grup pelanggan
 * dengan tingkat retro/progresif, rebate berjalan per pelanggan s.d. tanggal, penyelesaian menjadi kredit (uang muka)
 * pelanggan, dan riwayat penyelesaian (batal dengan alasan).
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { CheckCircle2, Pencil, Plus, Trash2 } from 'lucide-react';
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
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import ScopeFields, { customerScopeLabel, emptyScope, itemScopeLabel, scopeBody, scopeComplete, scopeFromRow, type ScopeForm } from '../pricing/ScopeFields';
import { STATUS_TONE, useIncentiveSettings, usePostingAccounts } from '../pricing/common';
import {
  POST_TONE,
  SI_BASE,
  errorMessage,
  num,
  percent,
  quantity,
  rupiah,
  todayIso,
  type RebateAgreement,
  type RebateBasis,
  type RebateDetail,
  type RebateMethod,
  type RebateSettlement,
  type RebateStatement,
} from './common';

const FILTERS = ['status'] as const;
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

interface Props {
  canEdit: boolean;
  canPost: boolean;
  canCancel: boolean;
}

export default function RebatesTab({ canEdit, canPost, canCancel }: Props) {
  const { t } = useTranslation('incentive');
  const { t: tp } = useTranslation('pricing');
  const list = useListState({ filters: FILTERS });
  const [detailId, setDetailId] = useState<string | null>(null);
  const [editing, setEditing] = useState<RebateDetail | 'new' | null>(null);
  const query = useQuery({
    queryKey: ['sales-incentives', 'rebates', list.params],
    queryFn: async () => (await api.get<Paginated<RebateAgreement>>(`${SI_BASE}/rebates`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<RebateAgreement>[]>(
    () => [
      {
        id: 'name',
        header: t('rebates.cols.agreement'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink className="font-sans text-sm" onClick={() => setDetailId(row.original.id)}>{row.original.name}</DocumentLink>
            <span className="font-mono text-xs text-muted-foreground">{row.original.code}</span>
          </div>
        ),
      },
      {
        id: 'customer',
        header: t('rebates.cols.customer'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col">
            <span className="text-sm">{customerScopeLabel(row.original, tp)}</span>
            {row.original.memberCount != null && <span className="text-xs text-muted-foreground">{t('rebates.members', { count: row.original.memberCount })}</span>}
          </div>
        ),
      },
      { id: 'item', header: t('rebates.cols.item'), cell: ({ row }) => <span className="text-sm">{itemScopeLabel(row.original, tp)}</span> },
      {
        id: 'tiers',
        header: t('rebates.cols.tiers'),
        cell: ({ row }) => (
          <div className="flex flex-col">
            <span className="text-sm">{t('rebates.tierSummary', { count: row.original.tierCount, max: percent(row.original.maxRate) })}</span>
            <span className="text-xs text-muted-foreground">{t(`rebates.basis.${row.original.basis}`)} · {t(`rebates.method.${row.original.method}`)}</span>
          </div>
        ),
      },
      {
        id: 'validity', header: t('rebates.cols.validity'),
        cell: ({ row }) => <span className="text-sm">{formatDate(row.original.validFrom)} – {formatDate(row.original.validTo)}</span>,
      },
      {
        id: 'settled', header: t('rebates.cols.settled'), meta: { align: 'right' },
        cell: ({ row }) => (
          <span className="num">
            {rupiah(row.original.settledTotal)}
            {row.original.lastSettledTo && <span className="block text-xs text-muted-foreground">{t('rebates.until', { date: formatDate(row.original.lastSettledTo) })}</span>}
          </span>
        ),
      },
      {
        id: 'status', header: t('common.status'),
        cell: ({ row }) => <StatusBadge status={row.original.status} label={tp(`lists.status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />,
      },
    ],
    [t, tp],
  );
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('rebates.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('rebates.searchPlaceholder')}
        status={{ key: 'status', label: t('common.status'), allLabel: t('common.allStatus'),
          options: (['Active', 'Scheduled', 'Expired', 'Inactive'] as const).map((v) => ({ value: v, label: tp(`lists.status.${v}`) })) }}
        actions={canEdit ? <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('rebates.create')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('rebates.tableLabel')}
        itemLabel={t('rebates.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setDetailId(r.id)}
        empty={{ title: t('rebates.empty.title'), description: t('rebates.empty.description') }}
      />
      {detailId && !editing && (
        <AgreementDetailDialog id={detailId} canEdit={canEdit} canPost={canPost} canCancel={canCancel}
          onEdit={(d) => setEditing(d)} onClose={() => setDetailId(null)} />
      )}
      {editing && (
        <AgreementDialog agreement={editing === 'new' ? null : editing} onClose={() => setEditing(null)}
          onSaved={(id) => { setEditing(null); setDetailId(id); }} onDeleted={() => { setEditing(null); setDetailId(null); }} />
      )}
    </div>
  );
}

// ───────────────────────────── form perjanjian ─────────────────────────────

interface TierForm {
  key: string;
  threshold: string;
  ratePct: string;
}

const newTier = (threshold = '', ratePct = ''): TierForm => ({ key: Math.random().toString(36).slice(2), threshold, ratePct });

function AgreementDialog({ agreement, onClose, onSaved, onDeleted }: {
  agreement: RebateDetail | null; onClose: () => void; onSaved: (id: string) => void; onDeleted: () => void;
}) {
  const { t } = useTranslation('incentive');
  const { t: tp } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data: accounts } = usePostingAccounts();
  const { data: settings } = useIncentiveSettings();
  const locked = num(agreement?.settledTotal) > 0;
  const [f, setF] = useState({
    code: agreement?.code ?? '', name: agreement?.name ?? '', basis: (agreement?.basis ?? 'Value') as RebateBasis,
    method: (agreement?.method ?? 'Retro') as RebateMethod, validFrom: agreement?.validFrom ?? '', validTo: agreement?.validTo ?? '',
    accountId: agreement?.accountId ?? NONE_VALUE, isActive: agreement?.isActive ?? true, notes: agreement?.notes ?? '',
  });
  const [scope, setScope] = useState<ScopeForm>(agreement ? scopeFromRow(agreement) : emptyScope('party'));
  const [tiers, setTiers] = useState<TierForm[]>(agreement?.tiers.length
    ? agreement.tiers.map((x) => newTier(String(num(x.threshold)), String(num(x.ratePct)))) : [newTier('0', '')]);
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const setTier = (key: string, patch: Partial<TierForm>) => setTiers((prev) => prev.map((x) => (x.key === key ? { ...x, ...patch } : x)));
  const save = useMutation({
    mutationFn: async () => {
      const body = {
        code: f.code.trim(), name: f.name.trim(), ...scopeBody(scope), basis: f.basis, method: f.method, validFrom: f.validFrom || null,
        validTo: f.validTo || null, accountId: f.accountId === NONE_VALUE ? null : f.accountId, isActive: f.isActive, notes: f.notes.trim() || null,
        tiers: tiers.map((x) => ({ threshold: x.threshold === '' ? 0 : Number(x.threshold), ratePct: Number(x.ratePct) })),
      };
      return (agreement ? await api.put<RebateDetail>(`${SI_BASE}/rebates/${agreement.id}`, body) : await api.post<RebateDetail>(`${SI_BASE}/rebates`, body)).data;
    },
    onSuccess: (d) => { toast.success(t('rebates.saved')); queryClient.invalidateQueries({ queryKey: ['sales-incentives'] }); onSaved(d.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${SI_BASE}/rebates/${agreement?.id}`),
    onSuccess: () => { toast.success(t('rebates.deleted')); queryClient.invalidateQueries({ queryKey: ['sales-incentives'] }); onDeleted(); },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const tiersOk = tiers.length > 0 && tiers.every((x) => x.ratePct !== '' && Number(x.ratePct) > 0 && Number(x.ratePct) <= 100 && Number(x.threshold || 0) >= 0);
  const valid = f.code.trim() !== '' && f.name.trim() !== '' && !!f.validFrom && !!f.validTo && scopeComplete(scope) && tiersOk;
  const rebateAccounts = (accounts ?? []).filter((a) => a.rootType === 'REVENUE' || a.rootType === 'EXPENSE');
  const defaultAccount = settings?.rebateAccountNumber ? `${settings.rebateAccountNumber} ${settings.rebateAccountName ?? ''}`.trim() : t('rebates.form.noDefault');
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{agreement ? t('rebates.editTitle') : t('rebates.create')}</DialogTitle>
          <DialogDescription>{t('rebates.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
            <Field label={tp('lists.fields.code')} required><Input value={f.code} maxLength={30} onChange={(e) => setF({ ...f, code: e.target.value })} /></Field>
            <Field label={tp('lists.fields.name')} required className="sm:col-span-3"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          </div>
          {locked && <p className="rounded-md bg-warning-subtle px-3 py-2 text-xs text-warning-text">{t('rebates.form.lockedNote')}</p>}
          <fieldset disabled={locked} className="min-w-0 space-y-3">
            <legend className="sr-only">{t('rebates.form.scope')}</legend>
            <ScopeFields value={scope} onChange={setScope} requireCustomer knownPartyName={agreement?.partyName} />
            <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
              <Field label={t('rebates.form.basis')} required>
                {(control) => (
                  <Select value={f.basis} onValueChange={(v) => setF({ ...f, basis: v as RebateBasis })} disabled={locked}>
                    <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                    <SelectContent>
                      {(['Value', 'Quantity'] as const).map((b) => <SelectItem key={b} value={b}>{t(`rebates.basis.${b}`)}</SelectItem>)}
                    </SelectContent>
                  </Select>
                )}
              </Field>
              <Field label={t('rebates.form.method')} required>
                {(control) => (
                  <Select value={f.method} onValueChange={(v) => setF({ ...f, method: v as RebateMethod })} disabled={locked}>
                    <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                    <SelectContent>
                      {(['Retro', 'Progressive'] as const).map((m) => <SelectItem key={m} value={m}>{t(`rebates.method.${m}`)}</SelectItem>)}
                    </SelectContent>
                  </Select>
                )}
              </Field>
              <Field label={tp('lists.fields.validFrom')} required><DateInput value={f.validFrom} onChange={(v) => setF({ ...f, validFrom: v })} /></Field>
              <div aria-hidden className="hidden sm:block" />
            </div>
            <p className="text-xs text-muted-foreground">{t(`rebates.methodHint.${f.method}`)}</p>
          </fieldset>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
            <Field label={tp('lists.fields.validTo')} required><DateInput value={f.validTo} onChange={(v) => setF({ ...f, validTo: v })} /></Field>
            <Field label={t('rebates.form.account')} hint={t('rebates.form.accountHint', { account: defaultAccount })} className="sm:col-span-2">
              {(control) => (
                <Select value={f.accountId} onValueChange={(v) => setF({ ...f, accountId: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('rebates.form.defaultAccount')}</SelectItem>
                    {rebateAccounts.map((a) => <SelectItem key={a.id} value={a.id}>{a.accountNumber} {a.name}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
              <span className="text-sm">{tp('lists.fields.active')}</span>
            </label>
          </div>
          <div className="min-w-0 space-y-2">
            <div>
              <p className="text-sm font-medium">{t('rebates.form.tiers')}</p>
              <p className="text-xs text-muted-foreground">{t(f.basis === 'Quantity' ? 'rebates.form.tiersHintQty' : 'rebates.form.tiersHintValue')}</p>
            </div>
            {tiers.map((x, idx) => (
              <div key={x.key} className="grid grid-cols-[minmax(0,1fr)_minmax(0,8rem)_auto] items-end gap-3">
                <Field label={t(f.basis === 'Quantity' ? 'rebates.form.thresholdQty' : 'rebates.form.thresholdValue', { n: idx + 1 })}>
                  <NumberInput min={0} step="any" value={x.threshold} placeholder="0" onChange={(e) => setTier(x.key, { threshold: e.target.value })} />
                </Field>
                <Field label={t('rebates.form.rate', { n: idx + 1 })} required>
                  <NumberInput min={0} max={100} step="any" value={x.ratePct} onChange={(e) => setTier(x.key, { ratePct: e.target.value })} />
                </Field>
                <Button variant="ghost" size="icon" aria-label={t('rebates.form.removeTier', { n: idx + 1 })} disabled={tiers.length <= 1}
                  onClick={() => setTiers((prev) => prev.filter((y) => y.key !== x.key))}><Trash2 aria-hidden /></Button>
              </div>
            ))}
            <Button variant="outline" size="sm" onClick={() => setTiers((prev) => [...prev, newTier()])}><Plus aria-hidden />{t('rebates.form.addTier')}</Button>
          </div>
          <Field label={tp('lists.fields.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {agreement && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('rebates.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('rebates.deleteConfirm')}
          description={t('rebates.deleteHint')} confirmLabel={t('rebates.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── rebate berjalan & penyelesaian ─────────────────────────────

function AgreementDetailDialog({ id, canEdit, canPost, canCancel, onEdit, onClose }: {
  id: string; canEdit: boolean; canPost: boolean; canCancel: boolean; onEdit: (d: RebateDetail) => void; onClose: () => void;
}) {
  const { t } = useTranslation('incentive');
  const { t: tp } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const [asOf, setAsOf] = useState(todayIso());
  const [settling, setSettling] = useState(false);
  const [notes, setNotes] = useState('');
  const [openSettlement, setOpenSettlement] = useState<string | null>(null);
  const detail = useQuery({
    queryKey: ['sales-incentives', 'rebate', id],
    queryFn: async () => (await api.get<RebateDetail>(`${SI_BASE}/rebates/${id}`)).data,
  });
  const statement = useQuery({
    queryKey: ['sales-incentives', 'rebate', id, 'statement', asOf],
    queryFn: async () => (await api.get<RebateStatement>(`${SI_BASE}/rebates/${id}/statement`, { params: { date: asOf || undefined } })).data,
    placeholderData: keepPreviousData,
  });
  const settle = useMutation({
    mutationFn: async () => (await api.post<RebateSettlement>(`${SI_BASE}/rebates/${id}/settle`, { date: asOf, notes: notes.trim() || null })).data,
    onSuccess: (s) => {
      toast.success(t('rebates.settled', { number: s.settlementNumber }));
      setSettling(false);
      setNotes('');
      queryClient.invalidateQueries({ queryKey: ['sales-incentives'] });
      queryClient.invalidateQueries({ queryKey: ['customer-deposits'] });
      setOpenSettlement(s.id);
    },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setSettling(false); },
  });
  const d = detail.data;
  const st = statement.data;
  const due = num(st?.totals.due);
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{d ? `${d.name} · ${d.code}` : t('rebates.detailTitle')}</DialogTitle>
          <DialogDescription>
            {d ? `${customerScopeLabel(d, tp)} · ${itemScopeLabel(d, tp)} · ${t(`rebates.basis.${d.basis}`)} · ${t(`rebates.method.${d.method}`)}` : t('rebates.detailTitle')}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {d && (
            <dl className="grid grid-cols-2 gap-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-4">
              <div><dt className="text-xs text-muted-foreground">{t('rebates.cols.validity')}</dt><dd>{formatDate(d.validFrom)} – {formatDate(d.validTo)}</dd></div>
              <div>
                <dt className="text-xs text-muted-foreground">{t('rebates.cols.tiers')}</dt>
                <dd>{d.tiers.map((x) => `${t(d.basis === 'Quantity' ? 'rebates.fromQty' : 'rebates.fromValue', { v: d.basis === 'Quantity' ? quantity(x.threshold) : rupiah(x.threshold) })} ${percent(x.ratePct)}`).join(' · ')}</dd>
              </div>
              <div><dt className="text-xs text-muted-foreground">{t('rebates.cols.settled')}</dt><dd className="num">{rupiah(d.settledTotal)}</dd></div>
              <div>
                <dt className="text-xs text-muted-foreground">{t('common.status')}</dt>
                <dd><StatusBadge status={d.status} label={tp(`lists.status.${d.status}`)} tone={STATUS_TONE[d.status]} /></dd>
              </div>
            </dl>
          )}
          <div className="flex flex-wrap items-end gap-3">
            <Field label={t('rebates.asOf')} className="w-44"><DateInput value={asOf} onChange={(v) => setAsOf(v)} /></Field>
            {st && <p className="pb-2 text-sm text-muted-foreground">{t('rebates.period', { from: formatDate(st.periodFrom), to: formatDate(st.periodTo) })}</p>}
          </div>
          {st && !st.started ? <p className="text-sm text-muted-foreground">{t('rebates.notStarted')}</p> : st && st.lines.length === 0 ? (
            <p className="text-sm text-muted-foreground">{t('rebates.noVolume')}</p>
          ) : st && (
            <ScrollRegion label={t('rebates.statementLabel')} className="relative border border-border">
              <table className="w-full min-w-[54rem] text-sm">
                <thead className="bg-muted/50">
                  <tr>
                    <th scope="col" className={`${th} text-left`}>{t('rebates.cols.customer')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('rebates.st.volume')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('rebates.st.rate')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('rebates.st.earned')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('rebates.st.settled')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('rebates.st.due')}</th>
                  </tr>
                </thead>
                <tbody>
                  {st.lines.map((l) => (
                    <tr key={l.partyId} className="border-t border-border align-top">
                      <th scope="row" className="px-2 py-1.5 text-left font-normal">
                        <span className="block">{l.partyName}</span>
                        {l.nextThreshold != null && (
                          <span className="block text-xs text-muted-foreground">
                            {t('rebates.toNext', { gap: d?.basis === 'Quantity' ? quantity(l.toNextTier) : rupiah(l.toNextTier), rate: percent(l.nextRate) })}
                          </span>
                        )}
                      </th>
                      <td className="num px-2 py-1.5 text-right">
                        {rupiah(l.basisValue)}
                        {d?.basis === 'Quantity' && <span className="block text-xs text-muted-foreground">{quantity(l.basisQty)} {d.itemUnit ?? ''}</span>}
                      </td>
                      <td className="num px-2 py-1.5 text-right">{percent(l.ratePct)}</td>
                      <td className="num px-2 py-1.5 text-right">{rupiah(l.earned)}</td>
                      <td className="num px-2 py-1.5 text-right">{rupiah(l.previouslySettled)}</td>
                      <td className={cn('num px-2 py-1.5 text-right font-medium', num(l.overSettled) > 0 && 'text-warning-text')}>
                        {num(l.overSettled) > 0 ? t('rebates.over', { amount: rupiah(l.overSettled) }) : rupiah(l.due)}
                      </td>
                    </tr>
                  ))}
                </tbody>
                <tfoot>
                  <tr className="border-t border-border bg-muted/30 font-medium">
                    <th scope="row" className="px-2 py-1.5 text-left">{t('rebates.st.total')}</th>
                    <td className="num px-2 py-1.5 text-right">{rupiah(st.totals.basisValue)}</td>
                    <td />
                    <td className="num px-2 py-1.5 text-right">{rupiah(st.totals.earned)}</td>
                    <td className="num px-2 py-1.5 text-right">{rupiah(st.totals.previouslySettled)}</td>
                    <td className="num px-2 py-1.5 text-right">{rupiah(st.totals.due)}</td>
                  </tr>
                </tfoot>
              </table>
            </ScrollRegion>
          )}
          {st && num(st.totals.overSettled) > 0 && <p className="text-xs text-warning-text">{t('rebates.overNote')}</p>}
          <p className="text-xs text-muted-foreground">{t('rebates.settleNote')}</p>

          <div className="min-w-0 space-y-2">
            <p className="text-sm font-medium">{t('rebates.history')}</p>
            {!d?.settlements.length ? <p className="text-sm text-muted-foreground">{t('rebates.noSettlements')}</p> : (
              <ul className="divide-y divide-border rounded-md border border-border">
                {d.settlements.map((s) => (
                  <li key={s.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2">
                    <span className="min-w-0">
                      <DocumentLink onClick={() => setOpenSettlement(s.id)}>{s.settlementNumber}</DocumentLink>
                      <span className="block text-xs text-muted-foreground">
                        {formatDate(s.date)} · {t('rebates.partyCount', { count: s.partyCount })}{s.journalNumber ? ` · ${s.journalNumber}` : ''}
                      </span>
                    </span>
                    <span className="flex items-center gap-2">
                      <span className="num text-sm">{rupiah(s.totalAmount)}</span>
                      <StatusBadge status={s.status} label={t(`status.${s.status}`)} tone={POST_TONE[s.status]} />
                    </span>
                  </li>
                ))}
              </ul>
            )}
          </div>
        </OverlayBody>
        <OverlayFooter>
          {canEdit && d && <Button variant="ghost" className="mr-auto" onClick={() => onEdit(d)}><Pencil aria-hidden />{t('rebates.edit')}</Button>}
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
          {canPost && (
            <Button onClick={() => setSettling(true)} disabled={!d?.isActive || due <= 0 || settle.isPending || statement.isFetching}>
              <CheckCircle2 aria-hidden />{t('rebates.settle')}
            </Button>
          )}
        </OverlayFooter>
        <ConfirmDialog open={settling} onOpenChange={setSettling} title={t('rebates.settleTitle', { amount: rupiah(st?.totals.due), date: formatDate(asOf) })}
          description={t('rebates.settleDescription')} confirmLabel={t('rebates.settle')} loading={settle.isPending} onConfirm={() => { settle.mutate(); }}>
          <Field label={tp('lists.fields.notes')}><Input value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
        </ConfirmDialog>
        {openSettlement && <SettlementDialog id={openSettlement} canCancel={canCancel} onClose={() => setOpenSettlement(null)} />}
      </DialogContent>
    </Dialog>
  );
}

export function SettlementDialog({ id, canCancel, onClose }: { id: string; canCancel: boolean; onClose: () => void }) {
  const { t } = useTranslation('incentive');
  const queryClient = useQueryClient();
  const [cancelling, setCancelling] = useState(false);
  const { data: s } = useQuery({
    queryKey: ['sales-incentives', 'rebate-settlement', id],
    queryFn: async () => (await api.get<RebateSettlement>(`${SI_BASE}/rebate-settlements/${id}`)).data,
  });
  const cancel = useMutation({
    mutationFn: async (reason: string) => api.post(`${SI_BASE}/rebate-settlements/${id}/cancel`, { reason }),
    onSuccess: () => {
      toast.success(t('rebates.cancelled'));
      queryClient.invalidateQueries({ queryKey: ['sales-incentives'] });
      queryClient.invalidateQueries({ queryKey: ['customer-deposits'] });
      setCancelling(false);
    },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); throw err; },
  });
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{s?.settlementNumber ?? t('rebates.settlementTitle')}</DialogTitle>
          <DialogDescription>{s ? `${s.agreementName} · ${t('rebates.period', { from: formatDate(s.periodFrom), to: formatDate(s.periodTo) })}` : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {s && (
            <>
              <dl className="grid grid-cols-2 gap-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-4">
                <div><dt className="text-xs text-muted-foreground">{t('common.date')}</dt><dd>{formatDate(s.date)}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('rebates.st.total')}</dt><dd className="num font-medium">{rupiah(s.totalAmount)}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('common.journal')}</dt><dd className="font-mono text-xs">{s.journalNumber ?? '—'}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('common.status')}</dt><dd><StatusBadge status={s.status} label={t(`status.${s.status}`)} tone={POST_TONE[s.status]} /></dd></div>
              </dl>
              {s.status === 'Cancelled' && s.cancelReason && (
                <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('common.cancelledBecause', { reason: s.cancelReason, name: s.cancelledByName ?? '—' })}</p>
              )}
              <ScrollRegion label={t('rebates.settlementLines')} className="relative border border-border">
                <table className="w-full min-w-[46rem] text-sm">
                  <thead className="bg-muted/50">
                    <tr>
                      <th scope="col" className={`${th} text-left`}>{t('rebates.cols.customer')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('rebates.st.volume')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('rebates.st.rate')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('rebates.st.amount')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('rebates.st.credit')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {(s.lines ?? []).map((l) => (
                      <tr key={l.partyId} className="border-t border-border align-top">
                        <th scope="row" className="px-2 py-1.5 text-left font-normal">{l.partyName}</th>
                        <td className="num px-2 py-1.5 text-right">{rupiah(l.basisValue)}</td>
                        <td className="num px-2 py-1.5 text-right">{percent(l.ratePct)}</td>
                        <td className="num px-2 py-1.5 text-right font-medium">{rupiah(l.amount)}</td>
                        <td className="px-2 py-1.5">
                          <span className="block font-mono text-xs">{l.depositNumber ?? '—'}</span>
                          {num(l.applied) > 0 && <span className="block text-xs text-muted-foreground">{t('rebates.applied', { amount: rupiah(l.applied) })}</span>}
                          {num(l.refunded) > 0 && <span className="block text-xs text-muted-foreground">{t('rebates.refunded', { amount: rupiah(l.refunded) })}</span>}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </ScrollRegion>
              {s.notes && <p className="text-sm text-muted-foreground">{s.notes}</p>}
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          {s?.status === 'Posted' && canCancel && (
            <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setCancelling(true)}>{t('rebates.cancel')}</Button>
          )}
          <Button onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
        {s && (
          <ConfirmDialog open={cancelling} onOpenChange={setCancelling} tone="danger" title={t('rebates.cancelTitle', { number: s.settlementNumber })}
            description={t('rebates.cancelDescription')} confirmLabel={t('rebates.cancel')} requireReason={{ label: t('common.reason') }}
            loading={cancel.isPending} onConfirm={(reason) => cancel.mutateAsync(reason ?? '')} />
        )}
      </DialogContent>
    </Dialog>
  );
}
