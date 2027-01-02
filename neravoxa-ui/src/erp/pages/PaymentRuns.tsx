/**
 * Usulan Pembayaran (/payment-runs); ?run=<id> membuka detail. Pembayaran massal ke pemasok yang jatuh tempo:
 * buat → setujui (bukan pembuatnya) → proses (pembayaran FIFO per pemasok) → file bank. Hak akses modul Transaksi Bank/Kas.
 */
import { useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Download, Landmark, Plus } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatRupiah } from '@/lib/format';
import { can, cap } from '@/lib/permissions';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, DateInput, DocumentLink, Field, FilterBar, PageHeader, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import PartyBankDialog from '@/components/paymentrun/PartyBankDialog';
import {
  PR_BASE, RUN_STATUSES, RUN_TONE, errorMessage, num, todayIso, useCashAccounts,
  type Candidate, type RunDetail, type RunRow,
} from '@/components/paymentrun/common';

const FILTERS = ['status'] as const;
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export default function PaymentRuns() {
  const { t } = useTranslation('paymentrun');
  const [searchParams, setSearchParams] = useSearchParams();
  const openId = searchParams.get('run');
  const canEdit = can('payment', 'edit');
  const list = useListState({ filters: FILTERS });
  const [creating, setCreating] = useState(false);
  const query = useQuery({
    queryKey: ['payment-runs', 'list', list.params],
    queryFn: async () => (await api.get<Paginated<RunRow>>(PR_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const open = (id: string | null) => setSearchParams(id ? { run: id } : {});
  const columns = useMemo<ColumnDef<RunRow>[]>(() => [
    {
      id: 'number', header: t('list.cols.number'),
      cell: ({ row }) => <div className="flex flex-col items-start"><DocumentLink onClick={() => open(row.original.id)}>{row.original.runNumber}</DocumentLink>
        <span className="text-xs text-muted-foreground">{t('list.payOn', { date: formatDate(row.original.paymentDate) })}</span></div>,
    },
    { id: 'account', header: t('list.cols.account'), cell: ({ row }) => <span className="text-sm">{row.original.accountNumber} · {row.original.accountName}</span> },
    { id: 'lines', header: t('list.cols.suppliers'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.lineCount}</span> },
    { id: 'total', header: t('list.cols.total'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-medium">{formatRupiah(row.original.totalAmount)}</span> },
    { id: 'status', header: t('list.cols.status'), cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={RUN_TONE[row.original.status]} /> },
  ], [t]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="space-y-3 pb-8">
      <PageHeader title={t('page.title')} description={t('page.description')} />
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('list.searchPlaceholder')}
        status={{ key: 'status', label: t('list.cols.status'), allLabel: t('list.allStatuses'), options: RUN_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) })) }}
        actions={canEdit ? <Button onClick={() => setCreating(true)}><Plus aria-hidden />{t('list.create')}</Button> : undefined} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('list.tableLabel')} itemLabel={t('list.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        onRowClick={(r) => open(r.id)} empty={{ title: t('list.empty.title'), description: t('list.empty.description') }} />
      {creating && <CreateDialog onClose={() => setCreating(false)} onCreated={(id) => { setCreating(false); open(id); }} />}
      {openId && <RunDialog id={openId} canEdit={canEdit} onClose={() => open(null)} />}
    </div>
  );
}

function CreateDialog({ onClose, onCreated }: { onClose: () => void; onCreated: (id: string) => void }) {
  const { t } = useTranslation('paymentrun');
  const queryClient = useQueryClient();
  const { data: accounts } = useCashAccounts();
  const [f, setF] = useState({ paymentDate: todayIso(), dueUntil: todayIso(), accountId: '', notes: '' });
  const [amounts, setAmounts] = useState<Record<string, string>>({});
  const [picked, setPicked] = useState<Set<string> | null>(null);
  const [bankFor, setBankFor] = useState<Candidate | null>(null);
  const [error, setError] = useState('');
  const { data: candidates, isLoading } = useQuery({
    queryKey: ['payment-runs', 'candidates', f.dueUntil],
    queryFn: async () => (await api.get<Candidate[]>(`${PR_BASE}/candidates`, { params: { dueUntil: f.dueUntil } })).data,
    enabled: !!f.dueUntil,
  });
  const selected = picked ?? new Set((candidates ?? []).map((c) => c.partyId));
  const amountOf = (c: Candidate) => (amounts[c.partyId] !== undefined ? Number(amounts[c.partyId] || 0) : num(c.dueAmount));
  const total = (candidates ?? []).filter((c) => selected.has(c.partyId)).reduce((s, c) => s + amountOf(c), 0);
  const accountId = f.accountId || accounts?.[0]?.id || '';
  const create = useMutation({
    mutationFn: async () => (await api.post<RunDetail>(PR_BASE, {
      ...f, accountId, notes: f.notes.trim() || null,
      lines: (candidates ?? []).filter((c) => selected.has(c.partyId) && amountOf(c) > 0).map((c) => ({ partyId: c.partyId, amount: amountOf(c) })),
    })).data,
    onSuccess: (run) => { toast.success(t('create.created', { number: run.runNumber })); queryClient.invalidateQueries({ queryKey: ['payment-runs'] }); onCreated(run.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const toggle = (id: string, on: boolean) => { const n = new Set(selected); if (on) n.add(id); else n.delete(id); setPicked(n); };
  return (
    <Dialog open onOpenChange={(o) => !o && !create.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('list.create')}</DialogTitle>
          <DialogDescription>{t('create.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('create.dueUntil')} required><DateInput value={f.dueUntil} onChange={(v) => { setF({ ...f, dueUntil: v }); setPicked(null); setAmounts({}); }} /></Field>
            <Field label={t('create.paymentDate')} required><DateInput value={f.paymentDate} onChange={(v) => setF({ ...f, paymentDate: v })} /></Field>
            <Field label={t('create.account')} required>
              {(control) => (
                <Select value={accountId} onValueChange={(v) => setF({ ...f, accountId: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{(accounts ?? []).map((a) => <SelectItem key={a.id} value={a.id}>{a.accountNumber} · {a.name}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <ScrollRegion label={t('create.tableLabel')} className="border border-border">
            <table className="w-full min-w-[680px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} w-10`}><span className="sr-only">{t('create.pick')}</span></th>
                  <th className={`${th} text-left`}>{t('create.cols.supplier')}</th>
                  <th className={`${th} text-right`}>{t('create.cols.due')}</th>
                  <th className={`${th} w-40 text-right`}>{t('create.cols.amount')}</th>
                  <th className={`${th} text-left`}>{t('create.cols.bank')}</th>
                </tr>
              </thead>
              <tbody>
                {(candidates ?? []).map((c) => (
                  <tr key={c.partyId} className="border-t border-border align-top">
                    <td className="px-2 py-1.5"><Checkbox aria-label={t('create.pickFor', { name: c.partyName })} checked={selected.has(c.partyId)} onCheckedChange={(v) => toggle(c.partyId, v === true)} /></td>
                    <td className="px-2 py-1.5">
                      <span className="font-medium">{c.partyName}</span>
                      <span className="block text-xs text-muted-foreground">
                        {t('create.invoices', { count: c.invoices.length })} · {c.invoices.map((i) => i.invoiceNumber).slice(0, 3).join(', ')}{c.invoices.length > 3 ? '…' : ''}
                      </span>
                    </td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(c.dueAmount)}
                      {num(c.totalOutstanding) > num(c.dueAmount) && <span className="block text-xs text-muted-foreground">{t('create.totalOpen', { amount: formatRupiah(c.totalOutstanding) })}</span>}
                    </td>
                    <td className="px-2 py-1.5">
                      <NumberInput aria-label={t('create.amountFor', { name: c.partyName })} min={0} step="any" className="num text-right" disabled={!selected.has(c.partyId)}
                        value={amounts[c.partyId] ?? String(num(c.dueAmount))} onChange={(e) => setAmounts((a) => ({ ...a, [c.partyId]: e.target.value }))} />
                    </td>
                    <td className="px-2 py-1.5 text-xs">
                      {c.bank ? <>{c.bank.bankName} <span className="font-mono">{c.bank.accountNumber}</span></> : <span className="text-warning-text">{t('create.noBank')}</span>}
                      <button type="button" className="ml-1 text-primary underline-offset-2 hover:underline" onClick={() => setBankFor(c)}>{t(c.bank ? 'create.editBank' : 'create.addBank')}</button>
                    </td>
                  </tr>
                ))}
                {!isLoading && (candidates?.length ?? 0) === 0 && <tr><td colSpan={5} className="px-2 py-8 text-center text-muted-foreground">{t('create.empty')}</td></tr>}
              </tbody>
            </table>
          </ScrollRegion>
          <div className="flex flex-wrap items-center justify-between gap-2 text-sm">
            <span className="text-muted-foreground">{t('create.fifo')}</span>
            <span className="font-medium">{t('create.total', { count: selected.size, amount: formatRupiah(total) })}</span>
          </div>
          <Field label={t('create.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={create.isPending || selected.size === 0 || !accountId || total <= 0}>{t('create.submit')}</Button>
        </OverlayFooter>
        {bankFor && <PartyBankDialog partyId={bankFor.partyId} partyName={bankFor.partyName} onClose={() => setBankFor(null)} />}
      </DialogContent>
    </Dialog>
  );
}

function RunDialog({ id, canEdit, onClose }: { id: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('paymentrun');
  const queryClient = useQueryClient();
  const { data: run } = useQuery({ queryKey: ['payment-runs', 'run', id], queryFn: async () => (await api.get<RunDetail>(`${PR_BASE}/${id}`)).data });
  const [bankFor, setBankFor] = useState<{ partyId: string; partyName: string } | null>(null);
  const [cancelReason, setCancelReason] = useState<string | null>(null);
  const [error, setError] = useState('');
  const decide = cap('approval.decide');
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['payment-runs'] });
  const act = useMutation({
    mutationFn: async (action: 'approve' | 'reopen' | 'pay' | 'cancel' | 'resave') => {
      if (action === 'resave' && run) {
        return api.put(`${PR_BASE}/${id}`, { paymentDate: run.paymentDate, dueUntil: run.dueUntil, accountId: run.accountId, notes: run.notes,
          lines: run.lines.map((l) => ({ partyId: l.partyId, amount: num(l.amount), notes: l.notes })) });
      }
      return api.post(`${PR_BASE}/${id}/${action}`, action === 'cancel' ? { reason: cancelReason } : {});
    },
    onSuccess: (_d, action) => { toast.success(t(`detail.done.${action}`)); setError(''); setCancelReason(null); refresh(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const download = async () => {
    try {
      const res = await api.get(`${PR_BASE}/${id}/bank-file`, { responseType: 'blob' });
      const url = URL.createObjectURL(res.data as Blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `${run?.runNumber ?? 'usulan'}.csv`;
      a.click();
      URL.revokeObjectURL(url);
    } catch {
      toast.error(t('detail.downloadFailed'));
    }
  };
  const missingBank = (run?.lines ?? []).some((l) => !l.bankAccountNumber);
  return (
    <Dialog open onOpenChange={(o) => !o && !act.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">
            {run?.runNumber ?? t('detail.loading')}
            {run && <StatusBadge status={run.status} label={t(`status.${run.status}`)} tone={RUN_TONE[run.status]} />}
          </DialogTitle>
          <DialogDescription>
            {run ? t('detail.summary', { date: formatDate(run.paymentDate), account: `${run.accountNumber} · ${run.accountName}`, due: formatDate(run.dueUntil) }) : ' '}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {run?.status === 'Draft' && missingBank && <p className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text">{t('detail.missingBank')}</p>}
          {run?.cancelReason && <p className="rounded-md bg-muted px-3 py-2 text-sm">{t('detail.cancelled', { reason: run.cancelReason })}</p>}
          <ScrollRegion label={t('detail.tableLabel')} className="border border-border">
            <table className="w-full min-w-[680px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} text-left`}>{t('create.cols.supplier')}</th>
                  <th className={`${th} text-left`}>{t('create.cols.bank')}</th>
                  <th className={`${th} text-right`}>{t('create.cols.amount')}</th>
                  <th className={`${th} text-left`}>{t('detail.payment')}</th>
                </tr>
              </thead>
              <tbody>
                {(run?.lines ?? []).map((l) => (
                  <tr key={l.id} className="border-t border-border align-top">
                    <td className="px-2 py-1.5"><span className="font-medium">{l.partyName}</span>
                      <span className="block text-xs text-muted-foreground">{t('detail.open', { amount: formatRupiah(l.openOutstanding) })}</span></td>
                    <td className="px-2 py-1.5 text-xs">
                      {l.bankAccountNumber ? <>{l.bankName} <span className="font-mono">{l.bankAccountNumber}</span><span className="block text-muted-foreground">{l.bankAccountName}</span></>
                        : <span className="text-warning-text">{t('create.noBank')}</span>}
                      {run?.status === 'Draft' && canEdit && (
                        <button type="button" className="block text-primary underline-offset-2 hover:underline" onClick={() => setBankFor({ partyId: l.partyId, partyName: l.partyName })}>
                          {t(l.bankAccountNumber ? 'create.editBank' : 'create.addBank')}
                        </button>
                      )}
                    </td>
                    <td className={cn('num px-2 py-1.5 text-right font-medium', num(l.amount) > num(l.openOutstanding) + 0.005 && run?.status !== 'Paid' && 'text-danger-text')}>{formatRupiah(l.amount)}</td>
                    <td className="px-2 py-1.5 text-xs">{l.paymentNumber ? <span className="font-mono">{l.paymentNumber}</span> : '—'}</td>
                  </tr>
                ))}
              </tbody>
              <tfoot>
                <tr className="border-t border-border font-semibold">
                  <td colSpan={2} className="px-2 py-1.5">{t('list.cols.total')}</td>
                  <td className="num px-2 py-1.5 text-right">{formatRupiah(run?.totalAmount ?? 0)}</td>
                  <td />
                </tr>
              </tfoot>
            </table>
          </ScrollRegion>
          {run && (
            <p className="text-xs text-muted-foreground">
              {t('detail.audit', { created: run.createdByName ?? '—' })}{run.approvedByName ? ` · ${t('detail.approvedBy', { name: run.approvedByName })}` : ''}
            </p>
          )}
          {cancelReason !== null && (
            <Field label={t('detail.cancelReason')} required><Input value={cancelReason} onChange={(e) => setCancelReason(e.target.value)} /></Field>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {run && (run.status === 'Approved' || run.status === 'Paid') && (
            <Button variant="ghost" className="mr-auto" onClick={download}><Download aria-hidden />{t('detail.bankFile')}</Button>
          )}
          {canEdit && run && (run.status === 'Draft' || run.status === 'Approved') && cancelReason === null && (
            <Button variant="ghost" className="text-danger-text" onClick={() => setCancelReason('')}>{t('detail.cancel')}</Button>
          )}
          {cancelReason !== null && (
            <>
              <Button variant="outline" onClick={() => setCancelReason(null)}>{t('common.back')}</Button>
              <Button variant="destructive" disabled={cancelReason.trim().length < 3 || act.isPending} onClick={() => act.mutate('cancel')}>{t('detail.cancelConfirm')}</Button>
            </>
          )}
          {cancelReason === null && canEdit && run?.status === 'Draft' && missingBank && (
            <Button variant="outline" onClick={() => act.mutate('resave')} disabled={act.isPending}><Landmark aria-hidden />{t('detail.refreshBanks')}</Button>
          )}
          {cancelReason === null && decide && run?.status === 'Draft' && <Button onClick={() => act.mutate('approve')} disabled={act.isPending}>{t('detail.approve')}</Button>}
          {cancelReason === null && decide && run?.status === 'Approved' && <Button variant="outline" onClick={() => act.mutate('reopen')} disabled={act.isPending}>{t('detail.reopen')}</Button>}
          {cancelReason === null && canEdit && run?.status === 'Approved' && <Button onClick={() => act.mutate('pay')} disabled={act.isPending}>{t('detail.pay')}</Button>}
        </OverlayFooter>
        {bankFor && <PartyBankDialog partyId={bankFor.partyId} partyName={bankFor.partyName} onClose={() => setBankFor(null)} />}
      </DialogContent>
    </Dialog>
  );
}
