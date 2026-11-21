/**
 * Komisi penjualan (padanan IFS "Commission Calculation"): pratinjau komisi s.d. tanggal per sales (komisi baru per baris
 * invoice + koreksi retur/invoice batal), posting ke Beban Komisi / Hutang Komisi, dan riwayat perhitungan (batal dengan
 * alasan).
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Calculator } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import { useIncentiveSettings, useSalespeople } from '../pricing/common';
import {
  POST_TONE,
  SI_BASE,
  errorMessage,
  num,
  percent,
  rupiah,
  todayIso,
  type CommissionLine,
  type CommissionPreview,
  type CommissionRun,
} from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const RUN_FILTERS = ['status'] as const;

interface Props {
  canPost: boolean;
  canCancel: boolean;
}

export default function CommissionTab({ canPost, canCancel }: Props) {
  const { t } = useTranslation('incentive');
  const queryClient = useQueryClient();
  const { data: settings } = useIncentiveSettings();
  const { data: salespeople } = useSalespeople();
  const [date, setDate] = useState(todayIso());
  const [salesperson, setSalesperson] = useState(NONE_VALUE);
  const [posting, setPosting] = useState(false);
  const [notes, setNotes] = useState('');
  const [openRun, setOpenRun] = useState<string | null>(null);
  const sp = salesperson === NONE_VALUE ? undefined : salesperson;
  const preview = useQuery({
    queryKey: ['sales-incentives', 'commission', 'preview', date, sp],
    queryFn: async () => (await api.get<CommissionPreview>(`${SI_BASE}/commission/preview`, { params: { date: date || undefined, salespersonId: sp } })).data,
    placeholderData: keepPreviousData,
  });
  const run = useMutation({
    mutationFn: async () => (await api.post<CommissionRun>(`${SI_BASE}/commission-runs`, { date, salespersonId: sp ?? null, notes: notes.trim() || null })).data,
    onSuccess: (r) => {
      toast.success(t('commission.posted', { number: r.runNumber }));
      setPosting(false);
      setNotes('');
      queryClient.invalidateQueries({ queryKey: ['sales-incentives'] });
      setOpenRun(r.id);
    },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setPosting(false); },
  });
  const p = preview.data;
  const accountsReady = !!settings?.commissionExpenseAccountId && !!settings?.commissionPayableAccountId;
  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">{t('commission.hint')}</p>
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('commission.date')} className="w-44"><DateInput value={date} onChange={(v) => setDate(v)} /></Field>
        <Field label={t('commission.salesperson')} className="w-60">
          {(control) => (
            <Select value={salesperson} onValueChange={setSalesperson}>
              <SelectTrigger {...control}><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectItem value={NONE_VALUE}>{t('commission.allSalespeople')}</SelectItem>
                {(salespeople ?? []).map((s) => <SelectItem key={s.id} value={s.id}>{s.code} · {s.name}</SelectItem>)}
              </SelectContent>
            </Select>
          )}
        </Field>
        <p className="pb-2 text-xs text-muted-foreground">
          {settings && t(`commission.basis.${settings.commissionBasis}`)}
          {settings && accountsReady && ` · ${t('commission.accounts', {
            expense: `${settings.commissionExpenseAccountNumber} ${settings.commissionExpenseAccountName}`,
            payable: `${settings.commissionPayableAccountNumber} ${settings.commissionPayableAccountName}`,
          })}`}
        </p>
      </div>
      {settings && !accountsReady && <p className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text">{t('commission.noAccounts')}</p>}

      {p && (
        <div className="grid gap-3 sm:grid-cols-3">
          <SummaryCard label={t('commission.summary.amount')} value={rupiah(p.totals.amount)} strong />
          <SummaryCard label={t('commission.summary.invoices')} value={String(p.totals.invoiceCount)} hint={t('commission.summary.lines', { count: p.totals.lineCount })} />
          <SummaryCard label={t('commission.summary.skipped')} value={String(p.totals.skippedNoRule)} hint={t('commission.summary.skippedHint')} />
        </div>
      )}
      {p && p.salespeople.length > 0 && (
        <ScrollRegion label={t('commission.bySalesperson')} className="relative border border-border">
          <table className="w-full min-w-[40rem] text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th scope="col" className={`${th} text-left`}>{t('commission.salesperson')}</th>
                <th scope="col" className={`${th} text-right`}>{t('commission.cols.invoices')}</th>
                <th scope="col" className={`${th} text-right`}>{t('commission.cols.base')}</th>
                <th scope="col" className={`${th} text-right`}>{t('commission.cols.new')}</th>
                <th scope="col" className={`${th} text-right`}>{t('commission.cols.adjustment')}</th>
                <th scope="col" className={`${th} text-right`}>{t('commission.cols.total')}</th>
              </tr>
            </thead>
            <tbody>
              {p.salespeople.map((s) => (
                <tr key={s.salespersonId} className="border-t border-border">
                  <th scope="row" className="px-2 py-1.5 text-left font-normal">
                    <span className="block">{s.salespersonName}</span>
                    <span className="block text-xs text-muted-foreground">{s.salespersonCode}{s.partyName ? ` · ${s.partyName}` : ''}</span>
                  </th>
                  <td className="num px-2 py-1.5 text-right">{s.invoiceCount ?? 0}</td>
                  <td className="num px-2 py-1.5 text-right">{rupiah(s.base)}</td>
                  <td className="num px-2 py-1.5 text-right">{rupiah(s.newAmount)}</td>
                  <td className={cn('num px-2 py-1.5 text-right', num(s.adjustment) < 0 && 'text-danger-text')}>{rupiah(s.adjustment)}</td>
                  <td className="num px-2 py-1.5 text-right font-medium">{rupiah(s.amount)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </ScrollRegion>
      )}
      {p && <LinesTable lines={p.lines} label={t('commission.linesLabel')} empty={t('commission.emptyPreview')} />}
      {canPost && (
        <div className="flex justify-end">
          <Button onClick={() => setPosting(true)} disabled={!p || p.lines.length === 0 || !accountsReady || run.isPending || preview.isFetching}>
            <Calculator aria-hidden />{t('commission.post')}
          </Button>
        </div>
      )}
      <ConfirmDialog open={posting} onOpenChange={setPosting} title={t('commission.postTitle', { amount: rupiah(p?.totals.amount), date: formatDate(date) })}
        description={t('commission.postDescription')} confirmLabel={t('commission.post')} loading={run.isPending} onConfirm={() => { run.mutate(); }}>
        <Field label={t('common.notes')}><Input value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
      </ConfirmDialog>

      <RunsSection onOpen={setOpenRun} />
      {openRun && <RunDialog id={openRun} canCancel={canCancel} onClose={() => setOpenRun(null)} />}
    </div>
  );
}

function SummaryCard({ label, value, hint, strong }: { label: string; value: string; hint?: string; strong?: boolean }) {
  return (
    <div className="rounded-md border border-border p-3">
      <p className="text-xs text-muted-foreground">{label}</p>
      <p className={cn('num text-lg', strong && 'font-semibold')}>{value}</p>
      {hint && <p className="text-xs text-muted-foreground">{hint}</p>}
    </div>
  );
}

function LinesTable({ lines, label, empty }: { lines: CommissionLine[]; label: string; empty: string }) {
  const { t } = useTranslation('incentive');
  if (lines.length === 0) return <p className="text-sm text-muted-foreground">{empty}</p>;
  return (
    <ScrollRegion label={label} className="relative border border-border">
      <table className="w-full min-w-[56rem] text-sm">
        <thead className="bg-muted/50">
          <tr>
            <th scope="col" className={`${th} text-left`}>{t('commission.cols.invoice')}</th>
            <th scope="col" className={`${th} text-left`}>{t('commission.cols.item')}</th>
            <th scope="col" className={`${th} text-left`}>{t('commission.salesperson')}</th>
            <th scope="col" className={`${th} text-right`}>{t('commission.cols.base')}</th>
            <th scope="col" className={`${th} text-right`}>{t('commission.cols.rate')}</th>
            <th scope="col" className={`${th} text-right`}>{t('commission.cols.previous')}</th>
            <th scope="col" className={`${th} text-right`}>{t('commission.cols.amount')}</th>
          </tr>
        </thead>
        <tbody>
          {lines.map((l, i) => (
            <tr key={`${l.lineId ?? l.invoiceId}-${i}`} className="border-t border-border align-top">
              <th scope="row" className="px-2 py-1.5 text-left font-normal">
                <span className="block font-mono text-xs">{l.invoiceNumber}</span>
                <span className="block text-xs text-muted-foreground">{formatDate(l.invoiceDate)} · {l.partyName}</span>
              </th>
              <td className="px-2 py-1.5">
                <span className="block">{l.itemName ?? '—'}</span>
                {l.kind === 'Adjustment' && <span className="block text-xs text-warning-text">{t('commission.adjustmentNote')}</span>}
              </td>
              <td className="px-2 py-1.5">{l.salespersonName ?? '—'}</td>
              <td className="num px-2 py-1.5 text-right">{rupiah(l.baseAmount)}</td>
              <td className="num px-2 py-1.5 text-right">{percent(l.ratePct)}</td>
              <td className="num px-2 py-1.5 text-right">{num(l.previous) ? rupiah(l.previous) : '—'}</td>
              <td className={cn('num px-2 py-1.5 text-right font-medium', num(l.amount) < 0 && 'text-danger-text')}>{rupiah(l.amount)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </ScrollRegion>
  );
}

function RunsSection({ onOpen }: { onOpen: (id: string) => void }) {
  const { t } = useTranslation('incentive');
  const list = useListState({ filters: RUN_FILTERS });
  const query = useQuery({
    queryKey: ['sales-incentives', 'commission-runs', list.params],
    queryFn: async () => (await api.get<Paginated<CommissionRun>>(`${SI_BASE}/commission-runs`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<CommissionRun>[]>(
    () => [
      {
        id: 'number', header: t('commission.runs.cols.number'),
        cell: ({ row }) => (
          <div className="flex flex-col items-start">
            <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.runNumber}</DocumentLink>
            <span className="text-xs text-muted-foreground">{row.original.journalNumber ?? '—'}</span>
          </div>
        ),
      },
      { id: 'date', header: t('common.date'), cell: ({ row }) => <span className="text-sm">{formatDate(row.original.date)}</span> },
      {
        id: 'scope', header: t('commission.salesperson'),
        cell: ({ row }) => <span className="text-sm">{row.original.salespersonName ?? t('commission.allSalespeople')}</span>,
      },
      {
        id: 'count', header: t('commission.cols.invoices'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{row.original.invoiceCount}</span>,
      },
      {
        id: 'amount', header: t('commission.cols.total'), meta: { align: 'right' },
        cell: ({ row }) => <span className={cn('num font-medium', num(row.original.totalAmount) < 0 && 'text-danger-text')}>{rupiah(row.original.totalAmount)}</span>,
      },
      {
        id: 'status', header: t('common.status'),
        cell: ({ row }) => <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={POST_TONE[row.original.status]} />,
      },
    ],
    [t, onOpen],
  );
  return (
    <div className="space-y-2 pt-2">
      <p className="text-sm font-medium">{t('commission.runs.title')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('commission.runs.searchPlaceholder')}
        status={{ key: 'status', label: t('common.status'), allLabel: t('common.allStatus'),
          options: (['Posted', 'Cancelled'] as const).map((v) => ({ value: v, label: t(`status.${v}`) })) }} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('commission.runs.title')}
        itemLabel={t('commission.runs.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)}
        empty={{ title: t('commission.runs.empty.title'), description: t('commission.runs.empty.description') }}
      />
    </div>
  );
}

function RunDialog({ id, canCancel, onClose }: { id: string; canCancel: boolean; onClose: () => void }) {
  const { t } = useTranslation('incentive');
  const queryClient = useQueryClient();
  const [cancelling, setCancelling] = useState(false);
  const { data: r } = useQuery({
    queryKey: ['sales-incentives', 'commission-run', id],
    queryFn: async () => (await api.get<CommissionRun>(`${SI_BASE}/commission-runs/${id}`)).data,
  });
  const cancel = useMutation({
    mutationFn: async (reason: string) => api.post(`${SI_BASE}/commission-runs/${id}/cancel`, { reason }),
    onSuccess: () => { toast.success(t('commission.cancelled')); queryClient.invalidateQueries({ queryKey: ['sales-incentives'] }); setCancelling(false); },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); throw err; },
  });
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{r?.runNumber ?? t('commission.runs.title')}</DialogTitle>
          <DialogDescription>{r ? `${formatDate(r.date)} · ${t(`commission.basis.${r.basis}`)} · ${r.salespersonName ?? t('commission.allSalespeople')}` : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {r && (
            <>
              <dl className="grid grid-cols-2 gap-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-4">
                <div><dt className="text-xs text-muted-foreground">{t('commission.cols.total')}</dt><dd className="num font-medium">{rupiah(r.totalAmount)}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('common.journal')}</dt><dd className="font-mono text-xs">{r.journalNumber ?? '—'}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('common.createdBy')}</dt><dd>{r.createdByName ?? '—'}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('common.status')}</dt><dd><StatusBadge status={r.status} label={t(`status.${r.status}`)} tone={POST_TONE[r.status]} /></dd></div>
              </dl>
              {r.status === 'Cancelled' && r.cancelReason && (
                <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('common.cancelledBecause', { reason: r.cancelReason, name: r.cancelledByName ?? '—' })}</p>
              )}
              {(r.salespeople ?? []).length > 0 && (
                <ul className="flex flex-wrap gap-2" aria-label={t('commission.bySalesperson')}>
                  {(r.salespeople ?? []).map((s) => (
                    <li key={s.salespersonId} className="rounded-md border border-border px-3 py-1.5 text-sm">
                      {s.salespersonName} · <span className="num font-medium">{rupiah(s.amount)}</span>
                    </li>
                  ))}
                </ul>
              )}
              <LinesTable lines={r.lines ?? []} label={t('commission.linesLabel')} empty={t('commission.emptyPreview')} />
              {r.notes && <p className="text-sm text-muted-foreground">{r.notes}</p>}
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          {r?.status === 'Posted' && canCancel && (
            <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setCancelling(true)}>{t('commission.cancel')}</Button>
          )}
          <Button onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
        {r && (
          <ConfirmDialog open={cancelling} onOpenChange={setCancelling} tone="danger" title={t('commission.cancelTitle', { number: r.runNumber })}
            description={t('commission.cancelDescription')} confirmLabel={t('commission.cancel')} requireReason={{ label: t('common.reason') }}
            loading={cancel.isPending} onConfirm={(reason) => cancel.mutateAsync(reason ?? '')} />
        )}
      </DialogContent>
    </Dialog>
  );
}
