/**
 * Bukti Potong PPh.
 *  - Dipotong oleh kita (Out): dari invoice pembelian ber-PPh → ekspor XML BPPU Coretax → catat nomor bukti potong.
 *  - Dipotong pelanggan (In): dari invoice penjualan ber-PPh → tunggu bukti potong pelanggan → tandai diterima.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, FileDown, FilePlus2, Hash, Paperclip, Pencil, Plus, Receipt, Scale, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatNumber } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { useTableDensity } from '@/hooks/useTableDensity';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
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
import AttachmentUpload from '../AttachmentUpload';
import AttachmentPreview from '../AttachmentPreview';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import {
  ARTICLES,
  DOCUMENT_TYPES,
  STATUS_TONE,
  TAX_BASE,
  WHT_IN_STATUSES,
  WHT_OUT_STATUSES,
  downloadText,
  errorMessage,
  money,
  num,
  pct,
  todayIso,
  useWhtCodes,
  type Candidate,
  type ExportResult,
  type WithholdingRow,
} from './common';

const FILTER_KEYS = ['direction', 'status', 'period'] as const;
type Direction = 'Out' | 'In';

interface Summary {
  total: number;
  taxBase: number;
  amount: number;
  open: number;
  byArticle: Array<{ article: string; count: number; taxBase: number; amount: number }>;
}

export default function WithholdingTab({ canEdit, canCancel }: { canEdit: boolean; canCancel: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const list = useListState({ filters: FILTER_KEYS });
  const direction: Direction = list.filters.direction === 'In' ? 'In' : 'Out';
  const [density, setDensity] = useTableDensity();
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [candidatesOpen, setCandidatesOpen] = useState(false);
  const [form, setForm] = useState<{ open: boolean; row: WithholdingRow | null }>({ open: false, row: null });
  const [issueTarget, setIssueTarget] = useState<WithholdingRow | null>(null);
  const [cancelTarget, setCancelTarget] = useState<WithholdingRow | null>(null);

  const params = { ...list.params, direction };
  const query = useQuery({
    queryKey: ['tax', 'wht', 'list', params],
    queryFn: async () =>
      (await api.get<Paginated<WithholdingRow> & { summary: Summary }>(`${TAX_BASE}/withholdings`, { params })).data,
    placeholderData: keepPreviousData,
  });
  const rows = query.data?.data;
  const exportable = useMemo(
    () => (direction === 'Out' ? (rows ?? []).filter((r) => r.status === 'Draft' || r.status === 'Exported') : []),
    [rows, direction],
  );
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['tax'] });

  const exportMutation = useMutation({
    mutationFn: async (ids: string[]) => (await api.post<ExportResult>(`${TAX_BASE}/withholdings/export`, { ids })).data,
    onSuccess: (res) => {
      downloadText(res.fileName, res.xml, 'application/xml');
      toast.success(t('withholding.exported', { count: res.count, file: res.fileName }));
      setSelected(new Set());
      refresh();
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const cancelMutation = useMutation({
    mutationFn: (id: string) => api.post(`${TAX_BASE}/withholdings/${id}/cancel`),
    onSuccess: () => {
      toast.success(t('withholding.cancelDialog.done'));
      refresh();
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });

  const switchDirection = (d: Direction) => {
    setSelected(new Set());
    list.setFilters({ direction: d === 'Out' ? '' : d, status: '' });
  };
  const allSelected = exportable.length > 0 && exportable.every((r) => selected.has(r.id));

  const columns = useMemo<ColumnDef<WithholdingRow>[]>(
    () => [
      ...(direction === 'Out'
        ? [{
            id: 'select',
            header: () => (
              <Checkbox aria-label={t('common.selectAll')} checked={allSelected} disabled={!canEdit || exportable.length === 0}
                onCheckedChange={(on: boolean) => setSelected(on ? new Set(exportable.map((r) => r.id)) : new Set())} />
            ),
            meta: { headerClassName: 'w-9', cellClassName: 'w-9' },
            cell: ({ row }: { row: { original: WithholdingRow } }) =>
              row.original.status === 'Draft' || row.original.status === 'Exported' ? (
                <span onClick={(e) => e.stopPropagation()}>
                  <Checkbox aria-label={row.original.documentNumber ?? row.original.partyName} checked={selected.has(row.original.id)} disabled={!canEdit}
                    onCheckedChange={(on: boolean) => setSelected((prev) => {
                      const next = new Set(prev);
                      if (on) next.add(row.original.id); else next.delete(row.original.id);
                      return next;
                    })} />
                </span>
              ) : null,
          } as ColumnDef<WithholdingRow>]
        : []),
      {
        id: 'document',
        header: t('withholding.columns.document'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => setForm({ open: true, row: row.original })}>{row.original.documentNumber ?? t('withholding.noDocument')}</DocumentLink>
            <span className="max-w-56 truncate text-xs text-muted-foreground">{row.original.partyName}</span>
          </div>
        ),
      },
      { id: 'date', header: t('withholding.columns.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.withholdingDate) },
      {
        id: 'code',
        header: t('withholding.columns.code'),
        meta: { hideBelow: 'lg' },
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="num text-sm">{row.original.taxObjectCode ?? '—'}</p>
            <p className="max-w-48 truncate text-xs text-muted-foreground">{row.original.article}{row.original.codeName ? ` · ${row.original.codeName}` : ''}</p>
          </div>
        ),
      },
      { id: 'base', header: t('common.dpp'), meta: { align: 'right', hideBelow: 'sm' }, cell: ({ row }) => <span className="num">{money(row.original.taxBase)}</span> },
      { id: 'rate', header: t('withholding.columns.rate'), meta: { align: 'right', hideBelow: 'md' }, cell: ({ row }) => <span className="num">{pct(row.original.rate)}</span> },
      { id: 'amount', header: t('withholding.columns.amount'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-semibold">{money(row.original.amount)}</span> },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => (
          <span className="inline-flex items-center gap-1.5">
            <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />
            {row.original.slipNumber && <span className="num text-xs text-muted-foreground">{row.original.slipNumber}</span>}
            {row.original.issues.length > 0 && (row.original.status === 'Draft' || row.original.status === 'Exported') && (
              <span title={row.original.issues.join('\n')}>
                <AlertTriangle className="size-4 text-warning-text" aria-label={t('common.issuesCount', { count: row.original.issues.length })} />
              </span>
            )}
            {row.original.attachmentCount > 0 && <Paperclip className="size-3.5 text-muted-foreground" aria-hidden />}
          </span>
        ),
      },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => {
          const r = row.original;
          const active = r.status !== 'Cancelled';
          return (
            <RowActions
              label={r.documentNumber ?? r.partyName}
              actions={[
                { label: t('withholding.actions.edit'), icon: Pencil, onSelect: () => setForm({ open: true, row: r }) },
                { label: t('withholding.actions.export'), icon: FileDown, hidden: !canEdit || r.direction !== 'Out' || (r.status !== 'Draft' && r.status !== 'Exported'),
                  onSelect: () => exportMutation.mutate([r.id]) },
                { label: t(r.direction === 'Out' ? 'withholding.actions.issue' : 'withholding.actions.receive'), icon: Hash, hidden: !canEdit || !active,
                  onSelect: () => setIssueTarget(r) },
                { label: t('withholding.actions.cancel'), icon: XCircle, tone: 'danger', hidden: !canCancel || !active, onSelect: () => setCancelTarget(r) },
              ]}
            />
          );
        },
      },
    ],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [t, canEdit, canCancel, direction, selected, allSelected, exportable],
  );

  const s = query.data?.summary;
  const statuses = direction === 'Out' ? WHT_OUT_STATUSES : WHT_IN_STATUSES;
  return (
    <div className="space-y-3">
      <div className="inline-flex rounded-md border border-border p-0.5" role="group" aria-label={t('withholding.directionLabel')}>
        {(['Out', 'In'] as const).map((d) => (
          <button
            key={d}
            type="button"
            aria-pressed={direction === d}
            onClick={() => switchDirection(d)}
            className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors',
              direction === d ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}
          >
            {t(`withholding.direction.${d}`)}
          </button>
        ))}
      </div>
      <p className="text-sm text-muted-foreground">{t(`withholding.directionHint.${direction}`)}</p>
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <StatCard label={t('withholding.summary.count')} icon={Receipt} loading={!s} value={s ? formatNumber(s.total) : '—'} />
        <StatCard label={t(`withholding.summary.open.${direction}`)} icon={Hash} loading={!s} value={s ? formatNumber(s.open) : '—'} />
        <StatCard label={t('common.dpp')} icon={Scale} loading={!s} value={s ? money(s.taxBase) : '—'} />
        <StatCard label={t('withholding.columns.amount')} icon={Receipt} loading={!s} value={s ? money(s.amount) : '—'}
          hint={s && s.byArticle.length > 0 ? s.byArticle.map((a) => `${a.article} ${money(a.amount)}`).join(' · ') : undefined} />
      </section>
      <FilterBar
        list={list}
        searchLabel={t('common.search')}
        searchPlaceholder={t('withholding.searchPlaceholder')}
        status={{ options: statuses.map((v) => ({ value: v, label: t(`status.${v}`) })) }}
        actions={
          canEdit ? (
            <div className="flex flex-wrap gap-2">
              <Button variant="outline" onClick={() => setCandidatesOpen(true)}><FilePlus2 aria-hidden />{t('withholding.fromInvoices')}</Button>
              <Button variant="outline" onClick={() => setForm({ open: true, row: null })}><Plus aria-hidden />{t('withholding.manual')}</Button>
              {direction === 'Out' && (
                <Button disabled={selected.size === 0 || exportMutation.isPending} onClick={() => exportMutation.mutate([...selected])}>
                  <FileDown aria-hidden />{t('withholding.export', { count: selected.size })}
                </Button>
              )}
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
        label={t('withholding.tableLabel')}
        itemLabel={t('withholding.itemLabel')}
        columns={columns}
        data={rows}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setForm({ open: true, row: r })}
        rowClassName={(r) => (r.status === 'Cancelled' ? 'text-muted-foreground' : undefined)}
        density={density}
        onDensityChange={setDensity}
        empty={{ title: t('withholding.empty.title'), description: t(`withholding.empty.description.${direction}`) }}
      />

      {candidatesOpen && <WhtCandidatesDialog direction={direction} onClose={() => setCandidatesOpen(false)} />}
      {form.open && <WithholdingDialog row={form.row} direction={direction} canEdit={canEdit} onClose={() => setForm({ open: false, row: null })} />}
      {issueTarget && <IssueDialog target={issueTarget} onClose={() => setIssueTarget(null)} />}
      <ConfirmDialog
        open={cancelTarget !== null}
        onOpenChange={(o) => !o && setCancelTarget(null)}
        title={t('withholding.cancelDialog.title')}
        description={t(cancelTarget?.status === 'Issued' ? 'withholding.cancelDialog.descriptionIssued' : 'withholding.cancelDialog.description',
          { number: cancelTarget?.documentNumber ?? '', slip: cancelTarget?.slipNumber ?? '' })}
        confirmLabel={t('withholding.cancelDialog.confirm')}
        tone="danger"
        loading={cancelMutation.isPending}
        onConfirm={async () => {
          if (!cancelTarget) return;
          await cancelMutation.mutateAsync(cancelTarget.id);
          setCancelTarget(null);
        }}
      />
    </div>
  );
}

function WhtCandidatesDialog({ direction, onClose }: { direction: Direction; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [error, setError] = useState('');
  const { data, isLoading } = useQuery({
    queryKey: ['tax', 'wht', 'candidates', direction],
    queryFn: async () => (await api.get<Candidate[]>(`${TAX_BASE}/withholdings/candidates`, { params: { direction } })).data,
  });
  const mutation = useMutation({
    mutationFn: async () =>
      (await api.post<{ created: number; skipped: Array<{ invoiceNumber?: string; reason: string }> }>(
        `${TAX_BASE}/withholdings/generate`, { direction, ids: [...picked] })).data,
    onSuccess: (res) => {
      toast.success(t('withholding.generated', { count: res.created }));
      if (res.skipped.length > 0) toast.warning(res.skipped.map((s) => `${s.invoiceNumber ?? ''} ${s.reason}`.trim()).slice(0, 3).join(' · '));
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
          <DialogTitle>{t(`withholding.candidates.title.${direction}`)}</DialogTitle>
          <DialogDescription>{t(`withholding.candidates.description.${direction}`)}</DialogDescription>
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
                  <th className="px-2 py-1.5 text-left">{t('withholding.columns.document')}</th>
                  <th className="px-2 py-1.5 text-left">{t('common.date')}</th>
                  <th className="px-2 py-1.5 text-right">{t('common.dpp')}</th>
                  <th className="px-2 py-1.5 text-right">{t('withholding.columns.amount')}</th>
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
                    <td className="px-2 py-1.5"><span className="font-medium">{c.invoiceNumber}</span><span className="block text-xs text-muted-foreground">{c.partyName}</span></td>
                    <td className="num px-2 py-1.5 whitespace-nowrap">{formatDate(c.date)}</td>
                    <td className="num px-2 py-1.5 text-right">{money(c.taxBase)}</td>
                    <td className="num px-2 py-1.5 text-right font-semibold">{money(c.amount)}</td>
                  </tr>
                ))}
                {!isLoading && all.length === 0 && (
                  <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('withholding.candidates.empty')}</td></tr>
                )}
              </tbody>
            </table>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={mutation.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => mutation.mutate()} disabled={picked.size === 0 || mutation.isPending}>
            {t('withholding.candidates.generate', { count: picked.size })}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

interface WhtForm {
  partyId: string;
  codeId: string;
  article: string;
  taxObjectCode: string;
  docDate: string;
  withholdingDate: string;
  taxBase: string;
  rate: string;
  amount: string;
  documentType: string;
  documentNumber: string;
  notes: string;
}

function WithholdingDialog({ row, direction, canEdit, onClose }: {
  row: WithholdingRow | null; direction: Direction; canEdit: boolean; onClose: () => void;
}) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data: codes } = useWhtCodes(true);
  const [saved, setSaved] = useState<WithholdingRow | null>(row);
  const dir: Direction = saved?.direction ?? direction;
  const [f, setF] = useState<WhtForm>(() => ({
    partyId: row?.partyId ?? '',
    codeId: row?.codeId ?? '',
    article: row?.article ?? 'PPh23',
    taxObjectCode: row?.taxObjectCode ?? '',
    docDate: row?.docDate ?? todayIso(),
    withholdingDate: row?.withholdingDate ?? todayIso(),
    taxBase: row ? String(num(row.taxBase)) : '',
    rate: row ? String(num(row.rate)) : '',
    amount: row ? String(num(row.amount)) : '',
    documentType: row?.documentType ?? 'Invoice',
    documentNumber: row?.documentNumber ?? '',
    notes: row?.notes ?? '',
  }));
  const [error, setError] = useState('');
  const editable = canEdit && (!saved || ['Draft', 'Exported', 'Pending'].includes(saved.status));
  const manual = !saved || saved.sourceType === 'Manual';
  const set = <K extends keyof WhtForm>(key: K, value: WhtForm[K]) => setF((prev) => ({ ...prev, [key]: value }));
  const partyPicker = usePartyPicker({ type: dir === 'Out' ? 'Supplier' : 'Customer', selectedId: f.partyId || null, activeOnly: true, enabled: editable && !saved });

  const pickCode = (id: string) => {
    if (id === NONE_VALUE) {
      set('codeId', '');
      return;
    }
    const c = (codes ?? []).find((x) => x.id === id);
    setF((prev) => {
      const rate = c ? String(num(c.rate)) : prev.rate;
      const base = Number(prev.taxBase);
      return {
        ...prev,
        codeId: id,
        article: c?.article ?? prev.article,
        taxObjectCode: c?.code ?? prev.taxObjectCode,
        rate: manual ? rate : prev.rate,
        amount: manual && base > 0 ? String(Math.round(base * Number(rate)) / 100) : prev.amount,
      };
    });
  };
  const setBase = (v: string) => setF((prev) => ({
    ...prev,
    taxBase: v,
    amount: Number(v) > 0 && Number(prev.rate) > 0 ? String(Math.round(Number(v) * Number(prev.rate)) / 100) : prev.amount,
  }));

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        direction: dir,
        partyId: f.partyId,
        // String kosong (bukan null) agar server mengosongkan jenis PPh yang dihapus.
        codeId: f.codeId,
        article: f.article,
        taxObjectCode: f.taxObjectCode,
        docDate: f.docDate,
        withholdingDate: f.withholdingDate,
        taxBase: manual ? Number(f.taxBase) : undefined,
        rate: manual ? Number(f.rate) : undefined,
        amount: manual ? Number(f.amount) : undefined,
        documentType: f.documentType,
        documentNumber: f.documentNumber || null,
        notes: f.notes || null,
      };
      return saved
        ? (await api.put<WithholdingRow>(`${TAX_BASE}/withholdings/${saved.id}`, body)).data
        : (await api.post<WithholdingRow>(`${TAX_BASE}/withholdings`, body)).data;
    },
    onSuccess: (r) => {
      toast.success(t('withholding.saved'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      setSaved(r);
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = !!f.partyId && !!f.docDate && (!manual || (Number(f.taxBase) > 0 && Number(f.amount) > 0));

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{saved ? t('withholding.form.titleEdit', { number: saved.documentNumber ?? saved.partyName }) : t(`withholding.form.titleCreate.${dir}`)}</DialogTitle>
          <DialogDescription>{saved ? `${saved.partyName} · ${t(`status.${saved.status}`)}${saved.slipNumber ? ` · ${saved.slipNumber}` : ''}` : t(`withholding.directionHint.${dir}`)}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {saved && saved.issues.length > 0 && editable && (
            <div className="rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
              <p className="mb-1 flex items-center gap-1.5 font-medium"><AlertTriangle className="size-4" aria-hidden />{t('common.issues')}</p>
              <ul className="list-disc space-y-0.5 pl-5">{saved.issues.map((i) => <li key={i}>{i}</li>)}</ul>
            </div>
          )}
          <fieldset disabled={!editable} className="grid gap-3 sm:grid-cols-2">
            {saved ? (
              <p className="text-sm sm:col-span-2"><span className="text-muted-foreground">{t(`withholding.form.party.${dir}`)}:</span> {saved.partyName}</p>
            ) : (
              <div className="sm:col-span-2">
                <ComboboxField label={t(`withholding.form.party.${dir}`)} required {...partyPicker.pickerProps} value={f.partyId}
                  onChange={(v) => set('partyId', v)} placeholder={t('withholding.form.partyPlaceholder')} disabled={!editable} />
              </div>
            )}
            <Field label={t('withholding.form.code')} className="sm:col-span-2" hint={t('withholding.form.codeHint')}>
              {(control) => (
                <Select value={f.codeId || NONE_VALUE} onValueChange={(v) => pickCode(v ?? NONE_VALUE)} disabled={!editable}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('withholding.form.noCode')}</SelectItem>
                    {(codes ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name} ({pct(c.rate)})</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
            {!f.codeId && (
              <>
                <Field label={t('withholding.form.article')}>
                  {(control) => (
                    <Select value={f.article} onValueChange={(v) => set('article', v ?? f.article)} disabled={!editable}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{ARTICLES.map((a) => <SelectItem key={a} value={a}>{a}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
                <Field label={t('withholding.columns.code')}><Input value={f.taxObjectCode} onChange={(e) => set('taxObjectCode', e.target.value)} placeholder="24-104-01" /></Field>
              </>
            )}
            <Field label={t('withholding.form.docDate')} required><DateInput value={f.docDate} onChange={(v) => set('docDate', v)} /></Field>
            <Field label={t('withholding.columns.date')} hint={t('withholding.form.dateHint')}><DateInput value={f.withholdingDate} onChange={(v) => set('withholdingDate', v)} /></Field>
            <Field label={t('withholding.form.docType')}>
              {(control) => (
                <Select value={f.documentType} onValueChange={(v) => set('documentType', v ?? f.documentType)} disabled={!editable}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{DOCUMENT_TYPES.map((d) => <SelectItem key={d} value={d}>{t(`documentTypes.${d}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('withholding.form.docNumber')}><Input value={f.documentNumber} onChange={(e) => set('documentNumber', e.target.value)} /></Field>
            <fieldset disabled={!editable || !manual} className="contents">
              <Field label={t('common.dpp')} required={manual} hint={manual ? undefined : t('withholding.form.fromInvoice')}>
                <NumberInput min={0} step="any" value={f.taxBase} onChange={(e) => setBase(e.target.value)} />
              </Field>
              <Field label={t('withholding.columns.rate')}><NumberInput min={0} max={100} step="any" value={f.rate} onChange={(e) => set('rate', e.target.value)} /></Field>
              <Field label={t('withholding.columns.amount')} required={manual}><NumberInput min={0} step="any" value={f.amount} onChange={(e) => set('amount', e.target.value)} /></Field>
            </fieldset>
            <Field label={t('common.notes')}><Input value={f.notes} onChange={(e) => set('notes', e.target.value)} /></Field>
          </fieldset>
          {saved ? (
            <div className="space-y-2">
              <p className="text-sm font-medium">{t('withholding.form.files')}</p>
              <AttachmentPreview referenceType="tax_withholding" referenceId={saved.id} canDelete={canEdit && saved.status !== 'Cancelled'} />
              {canEdit && saved.status !== 'Cancelled' && <AttachmentUpload referenceType="tax_withholding" referenceId={saved.id} />}
            </div>
          ) : (
            <p className="text-xs text-muted-foreground">{t('input.form.filesAfterSave')}</p>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.close')}</Button>
          {editable && <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function IssueDialog({ target, onClose }: { target: WithholdingRow; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const [number, setNumber] = useState(target.slipNumber ?? '');
  const [error, setError] = useState('');
  const mutation = useMutation({
    mutationFn: () => api.post(`${TAX_BASE}/withholdings/${target.id}/issue`, { number }),
    onSuccess: () => {
      toast.success(t('withholding.issueDialog.done'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !mutation.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t(`withholding.issueDialog.title.${target.direction}`)}</DialogTitle>
          <DialogDescription>{t('withholding.issueDialog.description', { party: target.partyName, amount: money(target.amount) })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <Field label={t('withholding.issueDialog.label')} required>
            <Input autoFocus value={number} onChange={(e) => setNumber(e.target.value)} />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={mutation.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => mutation.mutate()} disabled={!number.trim() || mutation.isPending}>{t('withholding.issueDialog.submit')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
