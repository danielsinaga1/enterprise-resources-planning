/**
 * Faktur Pajak Masukan: catat faktur dari pemasok (per invoice pembelian ber-PPN atau lepas), unggah berkasnya,
 * lalu putuskan dikreditkan pada masa tertentu (masa faktur s.d. 3 masa berikutnya) atau tidak.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { CheckCircle2, Clock, FilePlus2, Lock, Paperclip, Pencil, Receipt, RotateCcw, Ban, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { useTableDensity } from '@/hooks/useTableDensity';
import { Button } from '@/components/ui/button';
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
  CREDIT_STATUSES,
  STATUS_TONE,
  TAX_BASE,
  errorMessage,
  money,
  num,
  todayIso,
  type Candidate,
  type FakturInRow,
} from './common';

const FILTER_KEYS = ['creditStatus', 'period'] as const;

interface Summary {
  total: number;
  pending: number;
  pendingVat: number;
  credited: number;
  vat: number;
}

/** Masa yang boleh dipakai mengkreditkan faktur bertanggal `fakturDate`: masa faktur + 3 masa berikutnya. */
function creditPeriods(fakturDate: string): string[] {
  if (!/^\d{4}-\d{2}/.test(fakturDate)) return [];
  const [y, m] = fakturDate.split('-').map(Number);
  return [0, 1, 2, 3].map((i) => {
    const d = new Date(y, m - 1 + i, 1);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
  });
}

export default function InputTab({ canEdit, canCancel }: { canEdit: boolean; canCancel: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const list = useListState({ filters: FILTER_KEYS });
  const [density, setDensity] = useTableDensity();
  const [form, setForm] = useState<{ open: boolean; row: FakturInRow | null }>({ open: false, row: null });
  const [creditTarget, setCreditTarget] = useState<FakturInRow | null>(null);
  const [cancelTarget, setCancelTarget] = useState<FakturInRow | null>(null);

  const query = useQuery({
    queryKey: ['tax', 'in', 'list', list.params],
    queryFn: async () =>
      (await api.get<Paginated<FakturInRow> & { summary: Summary }>(`${TAX_BASE}/invoices-in`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['tax'] });

  const credit = useMutation({
    mutationFn: ({ id, status, period }: { id: string; status: string; period?: string }) =>
      api.post(`${TAX_BASE}/invoices-in/${id}/credit`, { status, period }),
    onSuccess: () => {
      toast.success(t('input.creditSaved'));
      refresh();
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const cancel = useMutation({
    mutationFn: (id: string) => api.post(`${TAX_BASE}/invoices-in/${id}/cancel`),
    onSuccess: () => {
      toast.success(t('input.cancelDialog.done'));
      refresh();
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });

  const columns = useMemo<ColumnDef<FakturInRow>[]>(
    () => [
      {
        id: 'number',
        header: t('input.columns.number'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => setForm({ open: true, row: row.original })}>
              <span className="num">{row.original.fakturNumber}</span>
            </DocumentLink>
            <span className="max-w-56 truncate text-xs text-muted-foreground">{row.original.sellerName}</span>
          </div>
        ),
      },
      { id: 'date', header: t('common.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.fakturDate) },
      { id: 'invoice', header: t('input.columns.invoice'), meta: { hideBelow: 'lg' }, cell: ({ row }) => row.original.invoiceNumber ?? '—' },
      { id: 'dpp', header: t('common.dpp'), meta: { align: 'right', hideBelow: 'sm' }, cell: ({ row }) => <span className="num">{money(row.original.dpp)}</span> },
      { id: 'vat', header: t('common.vat'), meta: { align: 'right' }, cell: ({ row }) => <span className="num font-semibold">{money(row.original.vat)}</span> },
      {
        id: 'credit',
        header: t('input.columns.credit'),
        cell: ({ row }) => {
          const r = row.original;
          if (r.isCancelled) return <StatusBadge status="Cancelled" label={t('status.Cancelled')} tone="danger" />;
          return (
            <span className="inline-flex items-center gap-1.5">
              <StatusBadge status={r.creditStatus} label={t(`status.${r.creditStatus}`)} tone={STATUS_TONE[r.creditStatus]} />
              {r.creditPeriod && <span className="num text-xs text-muted-foreground">{r.creditPeriod}</span>}
              {r.locked && <Lock className="size-3.5 text-muted-foreground" aria-label={t('input.locked')} />}
            </span>
          );
        },
      },
      { id: 'files', header: () => <span className="sr-only">{t('input.columns.files')}</span>, meta: { hideBelow: 'md', headerClassName: 'w-10' },
        cell: ({ row }) => row.original.attachmentCount > 0
          ? <span className="inline-flex items-center gap-0.5 text-xs text-muted-foreground"><Paperclip className="size-3.5" aria-hidden />{row.original.attachmentCount}</span>
          : null },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => {
          const r = row.original;
          const open = !r.isCancelled && !r.locked;
          return (
            <RowActions
              label={r.fakturNumber}
              actions={[
                { label: t('input.actions.edit'), icon: Pencil, onSelect: () => setForm({ open: true, row: r }) },
                { label: t('input.actions.credit'), icon: CheckCircle2, hidden: !canEdit || !open, onSelect: () => setCreditTarget(r) },
                { label: t('input.actions.notCredited'), icon: Ban, hidden: !canEdit || !open || r.creditStatus === 'NotCredited',
                  onSelect: () => credit.mutate({ id: r.id, status: 'NotCredited' }) },
                { label: t('input.actions.pending'), icon: RotateCcw, hidden: !canEdit || !open || r.creditStatus === 'Pending',
                  onSelect: () => credit.mutate({ id: r.id, status: 'Pending' }) },
                { label: t('input.actions.cancel'), icon: XCircle, tone: 'danger', hidden: !canCancel || !open, onSelect: () => setCancelTarget(r) },
              ]}
            />
          );
        },
      },
    ],
    [t, canEdit, canCancel, credit],
  );

  const s = query.data?.summary;
  return (
    <div className="space-y-3">
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <StatCard label={t('input.summary.pending')} icon={Clock} loading={!s} value={s ? formatNumber(s.pending) : '—'} />
        <StatCard label={t('input.summary.pendingVat')} icon={Receipt} loading={!s} value={s ? money(s.pendingVat) : '—'} />
        <StatCard label={t('input.summary.credited')} icon={CheckCircle2} loading={!s} value={s ? money(s.credited) : '—'} />
        <StatCard label={t('input.summary.total')} icon={Receipt} loading={!s} value={s ? money(s.vat) : '—'} />
      </section>
      <FilterBar
        list={list}
        searchLabel={t('common.search')}
        searchPlaceholder={t('input.searchPlaceholder')}
        status={{ key: 'creditStatus', options: CREDIT_STATUSES.map((v) => ({ value: v, label: t(`status.${v}`) })) }}
        actions={canEdit ? <Button onClick={() => setForm({ open: true, row: null })}><FilePlus2 aria-hidden />{t('input.create')}</Button> : undefined}
      >
        <Field label={t('common.period')} hideLabel className="w-[calc(50%-0.25rem)] sm:w-44">
          <Input type="month" value={list.filters.period} onChange={(e) => list.setFilter('period', e.target.value)} />
        </Field>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('input.tableLabel')}
        itemLabel={t('input.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setForm({ open: true, row: r })}
        rowClassName={(r) => (r.isCancelled ? 'text-muted-foreground' : undefined)}
        density={density}
        onDensityChange={setDensity}
        empty={{
          title: t('input.empty.title'),
          description: t('input.empty.description'),
          action: canEdit ? <Button size="sm" onClick={() => setForm({ open: true, row: null })}><FilePlus2 aria-hidden />{t('input.create')}</Button> : undefined,
        }}
      />

      {form.open && <FakturInDialog row={form.row} canEdit={canEdit} onClose={() => setForm({ open: false, row: null })} />}
      {creditTarget && (
        <CreditDialog
          target={creditTarget}
          loading={credit.isPending}
          onClose={() => setCreditTarget(null)}
          onSubmit={async (period) => {
            await credit.mutateAsync({ id: creditTarget.id, status: 'Credited', period });
            setCreditTarget(null);
          }}
        />
      )}
      <ConfirmDialog
        open={cancelTarget !== null}
        onOpenChange={(o) => !o && setCancelTarget(null)}
        title={t('input.cancelDialog.title')}
        description={t('input.cancelDialog.description', { number: cancelTarget?.fakturNumber ?? '' })}
        confirmLabel={t('input.cancelDialog.confirm')}
        tone="danger"
        loading={cancel.isPending}
        onConfirm={async () => {
          if (!cancelTarget) return;
          await cancel.mutateAsync(cancelTarget.id);
          setCancelTarget(null);
        }}
      />
    </div>
  );
}

function CreditDialog({ target, loading, onClose, onSubmit }: {
  target: FakturInRow; loading: boolean; onClose: () => void; onSubmit: (period: string) => Promise<void>;
}) {
  const { t } = useTranslation('tax');
  const periods = creditPeriods(target.fakturDate);
  const [period, setPeriod] = useState(target.creditPeriod ?? periods[0] ?? '');
  const [error, setError] = useState('');
  return (
    <Dialog open onOpenChange={(o) => !o && !loading && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('input.creditDialog.title')}</DialogTitle>
          <DialogDescription>{t('input.creditDialog.description', { number: target.fakturNumber, vat: money(target.vat) })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <Field label={t('input.creditDialog.period')} hint={t('input.creditDialog.hint')} required>
            {(control) => (
              <Select value={period} onValueChange={(v) => setPeriod(v ?? period)}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>{periods.map((p) => <SelectItem key={p} value={p}>{p}</SelectItem>)}</SelectContent>
              </Select>
            )}
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={loading}>{t('common.cancel')}</Button>
          <Button disabled={!period || loading} onClick={() => onSubmit(period).catch((err) => setError(errorMessage(err, t('common.failed'))))}>
            {t('input.creditDialog.submit')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

interface FormState {
  purchaseInvoiceId: string;
  partyId: string;
  sellerName: string;
  sellerTin: string;
  fakturNumber: string;
  fakturDate: string;
  dpp: string;
  vat: string;
  creditStatus: string;
  creditPeriod: string;
  notes: string;
}

function FakturInDialog({ row, canEdit, onClose }: { row: FakturInRow | null; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const [saved, setSaved] = useState<FakturInRow | null>(row);
  const [f, setF] = useState<FormState>(() => ({
    purchaseInvoiceId: row?.purchaseInvoiceId ?? '',
    partyId: row?.partyId ?? '',
    sellerName: row?.sellerName ?? '',
    sellerTin: row?.sellerTin ?? '',
    fakturNumber: row?.fakturNumber ?? '',
    fakturDate: row?.fakturDate ?? todayIso(),
    dpp: row ? String(num(row.dpp)) : '',
    vat: row ? String(num(row.vat)) : '',
    creditStatus: row?.creditStatus ?? 'Pending',
    creditPeriod: row?.creditPeriod ?? '',
    notes: row?.notes ?? '',
  }));
  const [error, setError] = useState('');
  const editable = canEdit && !(saved?.isCancelled || saved?.locked);
  const set = <K extends keyof FormState>(key: K, value: FormState[K]) => setF((prev) => ({ ...prev, [key]: value }));

  const candidates = useQuery({
    queryKey: ['tax', 'in', 'candidates'],
    queryFn: async () => (await api.get<Candidate[]>(`${TAX_BASE}/invoices-in/candidates`)).data,
    enabled: editable,
  });
  const partyPicker = usePartyPicker({ type: 'Supplier', selectedId: f.partyId || null, activeOnly: true, enabled: editable && !f.purchaseInvoiceId });

  const pickInvoice = (id: string) => {
    if (id === NONE_VALUE) {
      set('purchaseInvoiceId', '');
      return;
    }
    const c = (candidates.data ?? []).find((x) => x.id === id);
    setF((prev) => ({
      ...prev,
      purchaseInvoiceId: id,
      partyId: c?.partyId ?? prev.partyId,
      sellerName: c?.partyName ?? prev.sellerName,
      sellerTin: c?.partyNpwp ?? prev.sellerTin,
      dpp: c ? String(num(c.dpp)) : prev.dpp,
      vat: c ? String(num(c.vat)) : prev.vat,
    }));
  };

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        purchaseInvoiceId: f.purchaseInvoiceId || null,
        partyId: f.partyId || null,
        sellerName: f.sellerName || null,
        sellerTin: f.sellerTin || null,
        fakturNumber: f.fakturNumber,
        fakturDate: f.fakturDate,
        dpp: Number(f.dpp),
        vat: Number(f.vat),
        creditStatus: f.creditStatus,
        creditPeriod: f.creditStatus === 'Credited' ? f.creditPeriod || null : null,
        notes: f.notes || null,
      };
      return saved
        ? (await api.put<FakturInRow>(`${TAX_BASE}/invoices-in/${saved.id}`, body)).data
        : (await api.post<FakturInRow>(`${TAX_BASE}/invoices-in`, body)).data;
    },
    onSuccess: (r) => {
      toast.success(t('input.saved'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      setSaved(r);
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const vatHint = Number(f.dpp) > 0 ? t('input.form.vatHint', { pct: formatNumber((Number(f.vat) / Number(f.dpp)) * 100, { maxDecimals: 2 }) }) : undefined;
  const digits = f.fakturNumber.replace(/\D/g, '');
  const valid = (digits.length === 16 || digits.length === 17) && !!f.fakturDate && Number(f.dpp) > 0 && Number(f.vat) >= 0
    && (!!f.purchaseInvoiceId || !!f.partyId) && (f.creditStatus !== 'Credited' || !!f.creditPeriod);

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{saved ? t('input.form.titleEdit', { number: saved.fakturNumber }) : t('input.form.titleCreate')}</DialogTitle>
          <DialogDescription>{saved?.locked ? t('input.lockedHint') : t('input.form.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <fieldset disabled={!editable} className="grid gap-3 sm:grid-cols-2">
            <Field label={t('input.form.invoice')} className="sm:col-span-2" hint={t('input.form.invoiceHint')}>
              {(control) => (
                <Select value={f.purchaseInvoiceId || NONE_VALUE} onValueChange={(v) => pickInvoice(v ?? NONE_VALUE)} disabled={!editable}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('input.form.noInvoice')}</SelectItem>
                    {saved?.purchaseInvoiceId && saved.invoiceNumber && (
                      <SelectItem value={saved.purchaseInvoiceId}>{saved.invoiceNumber} · {saved.partyName}</SelectItem>
                    )}
                    {(candidates.data ?? []).map((c) => (
                      <SelectItem key={c.id} value={c.id}>{c.invoiceNumber} · {c.partyName} · {money(c.vat)}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              )}
            </Field>
            {!f.purchaseInvoiceId && (
              <div className="sm:col-span-2">
                <ComboboxField
                  label={t('input.form.supplier')}
                  required
                  {...partyPicker.pickerProps}
                  value={f.partyId}
                  onChange={(v) => set('partyId', v)}
                  placeholder={t('input.form.supplierPlaceholder')}
                  disabled={!editable}
                />
              </div>
            )}
            <Field label={t('input.form.sellerName')} hint={t('input.form.sellerNameHint')}><Input value={f.sellerName} onChange={(e) => set('sellerName', e.target.value)} /></Field>
            <Field label={t('input.form.sellerTin')} hint={t('input.form.sellerTinHint')}><Input inputMode="numeric" value={f.sellerTin} onChange={(e) => set('sellerTin', e.target.value)} /></Field>
            <Field label={t('input.form.number')} hint={t('input.form.numberHint')} required>
              <Input inputMode="numeric" value={f.fakturNumber} onChange={(e) => set('fakturNumber', e.target.value)} />
            </Field>
            <Field label={t('input.form.date')} required><DateInput value={f.fakturDate} onChange={(v) => set('fakturDate', v)} /></Field>
            <Field label={t('common.dpp')} required><NumberInput min={0} step="any" value={f.dpp} onChange={(e) => set('dpp', e.target.value)} /></Field>
            <Field label={t('common.vat')} hint={vatHint} required><NumberInput min={0} step="any" value={f.vat} onChange={(e) => set('vat', e.target.value)} /></Field>
            <Field label={t('input.columns.credit')}>
              {(control) => (
                <Select value={f.creditStatus} onValueChange={(v) => set('creditStatus', v ?? f.creditStatus)} disabled={!editable}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{CREDIT_STATUSES.map((c) => <SelectItem key={c} value={c}>{t(`status.${c}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            {f.creditStatus === 'Credited' && (
              <Field label={t('input.creditDialog.period')} required>
                {(control) => (
                  <Select value={f.creditPeriod} onValueChange={(v) => set('creditPeriod', v ?? '')} disabled={!editable}>
                    <SelectTrigger {...control}><SelectValue placeholder="YYYY-MM" /></SelectTrigger>
                    <SelectContent>{creditPeriods(f.fakturDate).map((p) => <SelectItem key={p} value={p}>{p}</SelectItem>)}</SelectContent>
                  </Select>
                )}
              </Field>
            )}
            <Field label={t('common.notes')} className="sm:col-span-2"><Input value={f.notes} onChange={(e) => set('notes', e.target.value)} /></Field>
          </fieldset>
          {saved ? (
            <div className="space-y-2">
              <p className="text-sm font-medium">{t('input.form.files')}</p>
              <AttachmentPreview referenceType="tax_invoice_in" referenceId={saved.id} canDelete={editable} />
              {editable && <AttachmentUpload referenceType="tax_invoice_in" referenceId={saved.id} />}
            </div>
          ) : (
            <p className="text-xs text-muted-foreground">{t('input.form.filesAfterSave')}</p>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.close')}</Button>
          {editable && (
            <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
          )}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
