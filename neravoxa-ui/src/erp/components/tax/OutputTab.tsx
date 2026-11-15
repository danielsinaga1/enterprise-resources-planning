/**
 * Faktur Pajak Keluaran: buat dari invoice penjualan ber-PPN, koreksi data pembeli, ekspor XML impor Coretax,
 * lalu catat nomor faktur pajak yang diterbitkan Coretax.
 */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, CheckCircle2, Eye, FileDown, FilePlus2, FileText, Hash, Receipt, RefreshCw, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { useTableDensity } from '@/hooks/useTableDensity';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import {
  ConfirmDialog,
  DataTable,
  DateInput,
  DocumentLink,
  Field,
  FilterBar,
  RowActions,
  StatCard,
  StatusBadge,
  listTableProps,
  type Paginated,
} from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import {
  ID_TYPES,
  OUT_STATUSES,
  STATUS_TONE,
  TAX_BASE,
  TRX_CODES,
  downloadText,
  errorMessage,
  groupDigits,
  money,
  num,
  type Candidate,
  type ExportResult,
  type FakturOutRow,
} from './common';

const FILTER_KEYS = ['status', 'period'] as const;

interface Summary {
  total: number;
  draft: number;
  exported: number;
  approved: number;
  dpp: number;
  vat: number;
}

export default function OutputTab({ canEdit, canCancel }: { canEdit: boolean; canCancel: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const list = useListState({ filters: FILTER_KEYS });
  const [density, setDensity] = useTableDensity();
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [candidatesOpen, setCandidatesOpen] = useState(false);
  const [detailId, setDetailId] = useState<string | null>(null);
  const [approveTarget, setApproveTarget] = useState<FakturOutRow | null>(null);
  const [cancelTarget, setCancelTarget] = useState<FakturOutRow | null>(null);

  const query = useQuery({
    queryKey: ['tax', 'out', 'list', list.params],
    queryFn: async () =>
      (await api.get<Paginated<FakturOutRow> & { summary: Summary }>(`${TAX_BASE}/invoices-out`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const rows = query.data?.data;
  const exportable = useMemo(() => (rows ?? []).filter((r) => r.status === 'Draft' || r.status === 'Exported'), [rows]);
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['tax'] });

  const exportMutation = useMutation({
    mutationFn: async (ids: string[]) => (await api.post<ExportResult>(`${TAX_BASE}/invoices-out/export`, { ids })).data,
    onSuccess: (res) => {
      downloadText(res.fileName, res.xml, 'application/xml');
      toast.success(t('output.exported', { count: res.count, file: res.fileName }));
      setSelected(new Set());
      refresh();
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const cancelMutation = useMutation({
    mutationFn: ({ id, reason }: { id: string; reason?: string }) => api.post(`${TAX_BASE}/invoices-out/${id}/cancel`, { reason }),
    onSuccess: () => {
      toast.success(t('output.cancelDialog.done'));
      refresh();
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });

  const toggle = (id: string, on: boolean) =>
    setSelected((prev) => {
      const next = new Set(prev);
      if (on) next.add(id);
      else next.delete(id);
      return next;
    });
  const allSelected = exportable.length > 0 && exportable.every((r) => selected.has(r.id));

  const columns = useMemo<ColumnDef<FakturOutRow>[]>(
    () => [
      {
        id: 'select',
        header: () => (
          <Checkbox
            aria-label={t('common.selectAll')}
            checked={allSelected}
            disabled={!canEdit || exportable.length === 0}
            onCheckedChange={(on: boolean) => setSelected(on ? new Set(exportable.map((r) => r.id)) : new Set())}
          />
        ),
        meta: { headerClassName: 'w-9', cellClassName: 'w-9' },
        cell: ({ row }) =>
          row.original.status === 'Draft' || row.original.status === 'Exported' ? (
            <span onClick={(e) => e.stopPropagation()}>
              <Checkbox
                aria-label={row.original.invoiceNumber}
                checked={selected.has(row.original.id)}
                disabled={!canEdit}
                onCheckedChange={(on: boolean) => toggle(row.original.id, on)}
              />
            </span>
          ) : null,
      },
      {
        id: 'invoice',
        header: t('output.columns.invoice'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => setDetailId(row.original.id)}>{row.original.invoiceNumber}</DocumentLink>
            <span className="max-w-56 truncate text-xs text-muted-foreground">{row.original.buyerName}</span>
          </div>
        ),
      },
      { id: 'fakturDate', header: t('output.columns.fakturDate'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.fakturDate) },
      { id: 'trx', header: t('output.columns.trx'), meta: { hideBelow: 'lg' }, cell: ({ row }) => <span className="num">{row.original.trxCode}</span> },
      { id: 'dpp', header: t('common.dpp'), meta: { align: 'right', hideBelow: 'sm' }, cell: ({ row }) => <span className="num">{money(row.original.dpp)}</span> },
      { id: 'vat', header: t('common.vat'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-semibold">{money(row.original.vat)}</span> },
      { id: 'fakturNumber', header: t('output.columns.fakturNumber'), meta: { hideBelow: 'lg' },
        cell: ({ row }) => <span className="num text-sm">{row.original.fakturNumber ?? '—'}</span> },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => (
          <span className="inline-flex items-center gap-1.5">
            <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />
            {row.original.issues.length > 0 && row.original.status !== 'Cancelled' && row.original.status !== 'Approved' && (
              <span title={row.original.issues.join('\n')}>
                <AlertTriangle className="size-4 text-warning-text" aria-label={t('common.issuesCount', { count: row.original.issues.length })} />
              </span>
            )}
          </span>
        ),
      },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => {
          const r = row.original;
          return (
            <RowActions
              label={r.invoiceNumber}
              actions={[
                { label: t('output.actions.view'), icon: Eye, onSelect: () => setDetailId(r.id) },
                { label: t('output.actions.export'), icon: FileDown, hidden: !canEdit || (r.status !== 'Draft' && r.status !== 'Exported'),
                  onSelect: () => exportMutation.mutate([r.id]) },
                { label: t('output.actions.approve'), icon: Hash, hidden: !canEdit || r.status === 'Cancelled', onSelect: () => setApproveTarget(r) },
                { label: t('output.actions.cancel'), icon: XCircle, tone: 'danger', hidden: !canCancel || r.status === 'Cancelled',
                  onSelect: () => setCancelTarget(r) },
              ]}
            />
          );
        },
      },
    ],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [t, canEdit, canCancel, selected, allSelected, exportable],
  );

  const s = query.data?.summary;
  return (
    <div className="space-y-3">
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <StatCard label={t('output.summary.draft')} icon={FileText} loading={!s} value={s ? formatNumber(s.draft) : '—'} />
        <StatCard label={t('output.summary.exported')} icon={FileDown} loading={!s} value={s ? formatNumber(s.exported) : '—'} />
        <StatCard label={t('output.summary.approved')} icon={CheckCircle2} loading={!s} value={s ? formatNumber(s.approved) : '—'} />
        <StatCard label={t('output.summary.vat')} icon={Receipt} loading={!s} value={s ? money(s.vat) : '—'} />
      </section>
      <FilterBar
        list={list}
        searchLabel={t('common.search')}
        searchPlaceholder={t('output.searchPlaceholder')}
        status={{ options: OUT_STATUSES.map((v) => ({ value: v, label: t(`status.${v}`) })) }}
        actions={
          canEdit ? (
            <div className="flex flex-wrap gap-2">
              <Button variant="outline" onClick={() => setCandidatesOpen(true)}><FilePlus2 aria-hidden />{t('output.create')}</Button>
              <Button disabled={selected.size === 0 || exportMutation.isPending} onClick={() => exportMutation.mutate([...selected])}>
                <FileDown aria-hidden />{t('output.export', { count: selected.size })}
              </Button>
            </div>
          ) : undefined
        }
      >
        <Field label={t('common.period')} hideLabel className="w-[calc(50%-0.25rem)] sm:w-44">
          <Input type="month" value={list.filters.period} onChange={(e) => list.setFilter('period', e.target.value)} />
        </Field>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('output.tableLabel')}
        itemLabel={t('output.itemLabel')}
        columns={columns}
        data={rows}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setDetailId(r.id)}
        rowClassName={(r) => (r.status === 'Cancelled' ? 'text-muted-foreground' : undefined)}
        density={density}
        onDensityChange={setDensity}
        empty={{
          title: t('output.empty.title'),
          description: t('output.empty.description'),
          action: canEdit ? (
            <Button size="sm" onClick={() => setCandidatesOpen(true)}><FilePlus2 aria-hidden />{t('output.create')}</Button>
          ) : undefined,
        }}
      />

      {candidatesOpen && <CandidatesDialog onClose={() => setCandidatesOpen(false)} />}
      {detailId && <DetailDialog id={detailId} canEdit={canEdit} onClose={() => setDetailId(null)} onApprove={setApproveTarget} />}
      {approveTarget && <ApproveDialog target={approveTarget} onClose={() => setApproveTarget(null)} />}
      <ConfirmDialog
        open={cancelTarget !== null}
        onOpenChange={(o) => !o && setCancelTarget(null)}
        title={t('output.cancelDialog.title')}
        description={t(cancelTarget?.status === 'Approved' ? 'output.cancelDialog.descriptionApproved' : 'output.cancelDialog.description',
          { number: cancelTarget?.invoiceNumber ?? '', faktur: cancelTarget?.fakturNumber ?? '' })}
        confirmLabel={t('output.cancelDialog.confirm')}
        tone="danger"
        requireReason
        loading={cancelMutation.isPending}
        onConfirm={async (reason) => {
          if (!cancelTarget) return;
          await cancelMutation.mutateAsync({ id: cancelTarget.id, reason });
          setCancelTarget(null);
        }}
      />
    </div>
  );
}

function CandidatesDialog({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [date, setDate] = useState('');
  const [error, setError] = useState('');
  const { data, isLoading } = useQuery({
    queryKey: ['tax', 'out', 'candidates'],
    queryFn: async () => (await api.get<Candidate[]>(`${TAX_BASE}/invoices-out/candidates`)).data,
  });
  const mutation = useMutation({
    mutationFn: async () =>
      (await api.post<{ created: number; skipped: Array<{ invoiceNumber?: string; reason: string }> }>(
        `${TAX_BASE}/invoices-out/generate`, { ids: [...picked], date: date || undefined })).data,
    onSuccess: (res) => {
      toast.success(t('output.generated', { count: res.created }));
      if (res.skipped.length > 0) {
        toast.warning(res.skipped.map((s) => `${s.invoiceNumber ?? ''} ${s.reason}`.trim()).slice(0, 3).join(' · '));
      }
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const all = data ?? [];
  const allPicked = all.length > 0 && all.every((c) => picked.has(c.id));

  return (
    <Dialog open onOpenChange={(o) => !o && !mutation.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('output.candidates.title')}</DialogTitle>
          <DialogDescription>{t('output.candidates.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <thead className="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th className="w-9 px-2 py-1.5">
                    <Checkbox aria-label={t('common.selectAll')} checked={allPicked} disabled={all.length === 0}
                      onCheckedChange={(on: boolean) => setPicked(on ? new Set(all.map((c) => c.id)) : new Set())} />
                  </th>
                  <th className="px-2 py-1.5 text-left">{t('output.columns.invoice')}</th>
                  <th className="px-2 py-1.5 text-left">{t('common.date')}</th>
                  <th className="px-2 py-1.5 text-right">{t('common.dpp')}</th>
                  <th className="px-2 py-1.5 text-right">{t('common.vat')}</th>
                </tr>
              </thead>
              <tbody>
                {all.map((c) => (
                  <tr key={c.id} className="border-t border-border">
                    <td className="px-2 py-1.5">
                      <Checkbox aria-label={c.invoiceNumber} checked={picked.has(c.id)}
                        onCheckedChange={(on: boolean) => setPicked((prev) => {
                          const next = new Set(prev);
                          if (on) next.add(c.id); else next.delete(c.id);
                          return next;
                        })} />
                    </td>
                    <td className="px-2 py-1.5">
                      <span className="font-medium">{c.invoiceNumber}</span>
                      <span className="block text-xs text-muted-foreground">{c.partyName}</span>
                      {(c.issues ?? []).length > 0 && (
                        <span className="flex items-start gap-1 text-xs text-warning-text">
                          <AlertTriangle className="mt-0.5 size-3 shrink-0" aria-hidden />{(c.issues ?? []).join(' ')}
                        </span>
                      )}
                    </td>
                    <td className="num px-2 py-1.5 whitespace-nowrap">{formatDate(c.date)}</td>
                    <td className="num px-2 py-1.5 text-right">{money(c.dpp)}</td>
                    <td className="num px-2 py-1.5 text-right font-semibold">{money(c.vat)}</td>
                  </tr>
                ))}
                {!isLoading && all.length === 0 && (
                  <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('output.candidates.empty')}</td></tr>
                )}
              </tbody>
            </table>
          </div>
          <Field label={t('output.candidates.dateOverride')} hint={t('output.candidates.dateOverrideHint')} className="max-w-xs">
            <DateInput value={date} onChange={setDate} />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={mutation.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => mutation.mutate()} disabled={picked.size === 0 || mutation.isPending}>
            {t('output.candidates.generate', { count: picked.size })}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

interface EditForm {
  fakturDate: string;
  trxCode: string;
  addInfo: string;
  facilityStamp: string;
  buyerDocType: string;
  buyerTin: string;
  buyerDocNumber: string;
  buyerCountry: string;
  buyerName: string;
  buyerAddress: string;
  buyerEmail: string;
  buyerIdtku: string;
  notes: string;
}

function toForm(d: FakturOutRow): EditForm {
  return {
    fakturDate: d.fakturDate,
    trxCode: d.trxCode,
    addInfo: d.addInfo ?? '',
    facilityStamp: d.facilityStamp ?? '',
    buyerDocType: d.buyerDocType,
    buyerTin: d.buyerTin ?? '',
    buyerDocNumber: d.buyerDocNumber ?? '',
    buyerCountry: d.buyerCountry,
    buyerName: d.buyerName,
    buyerAddress: d.buyerAddress ?? '',
    buyerEmail: d.buyerEmail ?? '',
    buyerIdtku: d.buyerIdtku ?? '',
    notes: d.notes ?? '',
  };
}

function DetailDialog({ id, canEdit, onClose, onApprove }: {
  id: string; canEdit: boolean; onClose: () => void; onApprove: (row: FakturOutRow) => void;
}) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const [form, setForm] = useState<EditForm | null>(null);
  const [error, setError] = useState('');
  const { data } = useQuery({
    queryKey: ['tax', 'out', 'detail', id],
    queryFn: async () => (await api.get<FakturOutRow>(`${TAX_BASE}/invoices-out/${id}`)).data,
    refetchOnWindowFocus: false,
  });
  // Isi form sekali saat data pertama tiba; muat ulang tidak menimpa ketikan pengguna.
  useEffect(() => {
    if (data && form === null) setForm(toForm(data));
  }, [data, form]);
  const editable = canEdit && (data?.status === 'Draft' || data?.status === 'Exported');
  const done = (d: FakturOutRow) => {
    queryClient.setQueryData(['tax', 'out', 'detail', id], d);
    setForm(toForm(d));
    queryClient.invalidateQueries({ queryKey: ['tax', 'out', 'list'] });
    setError('');
  };
  const save = useMutation({
    mutationFn: async () => (await api.put<FakturOutRow>(`${TAX_BASE}/invoices-out/${id}`, form)).data,
    onSuccess: (d) => {
      done(d);
      toast.success(t('output.detail.saved'));
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const refreshMut = useMutation({
    mutationFn: async () => (await api.post<FakturOutRow>(`${TAX_BASE}/invoices-out/${id}/refresh`)).data,
    onSuccess: (d) => {
      done(d);
      toast.success(t('output.detail.refreshed'));
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const set = <K extends keyof EditForm>(key: K, value: EditForm[K]) => setForm((f) => (f ? { ...f, [key]: value } : f));
  const isTin = form?.buyerDocType === 'TIN';
  const diff = data ? num(data.vat) - num(data.invoiceVat) : 0;

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('output.detail.title', { number: data?.invoiceNumber ?? '…' })}</DialogTitle>
          <DialogDescription>
            {data ? `${data.partyName} · ${t(`status.${data.status}`)}${data.fakturNumber ? ` · ${data.fakturNumber}` : ''}` : ''}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {data && data.issues.length > 0 && data.status !== 'Cancelled' && (
            <div className="rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
              <p className="mb-1 flex items-center gap-1.5 font-medium"><AlertTriangle className="size-4" aria-hidden />{t('common.issues')}</p>
              <ul className="list-disc space-y-0.5 pl-5">{data.issues.map((i) => <li key={i}>{i}</li>)}</ul>
            </div>
          )}
          {form && (
            <fieldset disabled={!editable} className="grid gap-3 sm:grid-cols-2">
              <Field label={t('output.detail.fakturDate')}><DateInput value={form.fakturDate} onChange={(v) => set('fakturDate', v)} /></Field>
              <Field label={t('output.detail.trx')}>
                {(control) => (
                  <Select value={form.trxCode} onValueChange={(v) => set('trxCode', v ?? form.trxCode)} disabled={!editable}>
                    <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                    <SelectContent>{TRX_CODES.map((c) => <SelectItem key={c} value={c}>{c} · {t(`trxCodes.${c}`)}</SelectItem>)}</SelectContent>
                  </Select>
                )}
              </Field>
              {(form.trxCode === '07' || form.trxCode === '08') && (
                <>
                  <Field label={t('output.detail.addInfo')} hint="TD.005xx"><Input value={form.addInfo} onChange={(e) => set('addInfo', e.target.value)} /></Field>
                  <Field label={t('output.detail.facility')} hint="TD.011xx"><Input value={form.facilityStamp} onChange={(e) => set('facilityStamp', e.target.value)} /></Field>
                </>
              )}
              <Field label={t('output.detail.name')} className="sm:col-span-2"><Input value={form.buyerName} onChange={(e) => set('buyerName', e.target.value)} /></Field>
              <Field label={t('output.detail.docType')}>
                {(control) => (
                  <Select value={form.buyerDocType} onValueChange={(v) => set('buyerDocType', v ?? form.buyerDocType)} disabled={!editable}>
                    <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                    <SelectContent>{ID_TYPES.map((c) => <SelectItem key={c} value={c}>{t(`idTypes.${c}`)}</SelectItem>)}</SelectContent>
                  </Select>
                )}
              </Field>
              {isTin ? (
                <Field label={t('output.detail.tin')} hint={t('output.detail.tinHint')}><Input inputMode="numeric" value={form.buyerTin} onChange={(e) => set('buyerTin', e.target.value)} /></Field>
              ) : (
                <Field label={t('output.detail.docNumber')}><Input value={form.buyerDocNumber} onChange={(e) => set('buyerDocNumber', e.target.value)} /></Field>
              )}
              {isTin && (
                <Field label={t('output.detail.idtku')} hint={t('output.detail.idtkuHint')}><Input inputMode="numeric" value={form.buyerIdtku} onChange={(e) => set('buyerIdtku', e.target.value)} /></Field>
              )}
              <Field label={t('output.detail.country')}><Input maxLength={3} value={form.buyerCountry} onChange={(e) => set('buyerCountry', e.target.value.toUpperCase())} /></Field>
              <Field label={t('output.detail.address')} className="sm:col-span-2"><Input value={form.buyerAddress} onChange={(e) => set('buyerAddress', e.target.value)} /></Field>
              <Field label={t('output.detail.email')}><Input type="email" value={form.buyerEmail} onChange={(e) => set('buyerEmail', e.target.value)} /></Field>
              <Field label={t('common.notes')}><Input value={form.notes} onChange={(e) => set('notes', e.target.value)} /></Field>
            </fieldset>
          )}
          <div>
            <p className="mb-1.5 text-sm font-medium">{t('output.detail.lines')}</p>
            <div className="overflow-x-auto rounded-md border border-border">
              <table className="w-full text-sm">
                <thead className="bg-muted/50 text-xs text-muted-foreground">
                  <tr>
                    <th className="px-2 py-1.5 text-left">{t('output.detail.cols.name')}</th>
                    <th className="px-2 py-1.5 text-right">{t('output.detail.cols.qty')}</th>
                    <th className="px-2 py-1.5 text-right">{t('output.detail.cols.price')}</th>
                    <th className="px-2 py-1.5 text-right">{t('common.dpp')}</th>
                    <th className="px-2 py-1.5 text-right">{t('output.detail.cols.otherTaxBase')}</th>
                    <th className="px-2 py-1.5 text-right">{t('common.vat')}</th>
                  </tr>
                </thead>
                <tbody>
                  {(data?.items ?? []).map((i) => (
                    <tr key={i.lineNo} className="border-t border-border">
                      <td className="px-2 py-1.5">
                        {i.name}
                        <span className="block text-xs text-muted-foreground">{i.opt === 'B' ? t('output.detail.service') : t('output.detail.goods')} · {i.code} · {i.unitCode}</span>
                      </td>
                      <td className="num px-2 py-1.5 text-right">{formatNumber(num(i.qty), { maxDecimals: 3 })}</td>
                      <td className="num px-2 py-1.5 text-right">{money(i.price)}</td>
                      <td className="num px-2 py-1.5 text-right">{money(i.taxBase)}</td>
                      <td className="num px-2 py-1.5 text-right">{money(i.otherTaxBase)}</td>
                      <td className="num px-2 py-1.5 text-right">{money(i.vat)} <span className="text-xs text-muted-foreground">({formatNumber(num(i.vatRate))}%)</span></td>
                    </tr>
                  ))}
                  <tr className="border-t border-border bg-muted/40 font-semibold">
                    <td className="px-2 py-1.5" colSpan={3}>{t('common.total')}</td>
                    <td className="num px-2 py-1.5 text-right">{money(data?.dpp)}</td>
                    <td className="num px-2 py-1.5 text-right">{money(data?.otherTaxBase)}</td>
                    <td className="num px-2 py-1.5 text-right">{money(data?.vat)}</td>
                  </tr>
                </tbody>
              </table>
            </div>
            {data && Math.abs(diff) >= 0.005 && (
              <p className="mt-1.5 text-xs text-muted-foreground">{t('output.detail.diffNote', { invoiceVat: money(data.invoiceVat), diff: money(diff) })}</p>
            )}
            {data?.buyerIdtku && <p className="mt-1.5 text-xs text-muted-foreground">NITKU: <span className="num">{groupDigits(data.buyerIdtku)}</span></p>}
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {editable && (
            <Button variant="outline" className="mr-auto" onClick={() => refreshMut.mutate()} disabled={refreshMut.isPending || save.isPending}
              title={t('output.detail.refreshHint')}>
              <RefreshCw aria-hidden />{t('output.actions.refresh')}
            </Button>
          )}
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
          {canEdit && data && data.status !== 'Cancelled' && (
            <Button variant="outline" onClick={() => onApprove(data)}><Hash aria-hidden />{t('output.actions.approve')}</Button>
          )}
          {editable && <Button onClick={() => save.mutate()} disabled={save.isPending || !form}>{save.isPending ? t('common.saving') : t('common.save')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function ApproveDialog({ target, onClose }: { target: FakturOutRow; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const [number, setNumber] = useState(target.fakturNumber ?? '');
  const [error, setError] = useState('');
  const mutation = useMutation({
    mutationFn: () => api.post(`${TAX_BASE}/invoices-out/${target.id}/approve`, { number }),
    onSuccess: () => {
      toast.success(t('output.approve.done'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const digits = number.replace(/\D/g, '');

  return (
    <Dialog open onOpenChange={(o) => !o && !mutation.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('output.approve.title')}</DialogTitle>
          <DialogDescription>{t('output.approve.description', { number: target.invoiceNumber })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <Field label={t('output.approve.label')} hint={t('output.approve.hint')} required>
            <Input autoFocus inputMode="numeric" value={number} onChange={(e) => setNumber(e.target.value)} placeholder="04002600000000001" />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={mutation.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => mutation.mutate()} disabled={(digits.length !== 16 && digits.length !== 17) || mutation.isPending}>
            {t('output.approve.submit')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
