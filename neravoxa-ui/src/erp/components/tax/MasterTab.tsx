/**
 * Master pajak: profil pajak perusahaan (PKP, NPWP, NITKU, tarif PPN, mode PPN Masukan terpisah), identitas pajak
 * mitra, jenis PPh (kode objek pajak), pemetaan satuan → kode satuan Coretax, kode barang/jasa per item, dan aturan PPh
 * pemasok × barang.
 */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Building2, CheckCircle2, Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, Field, FilterBar, RowActions, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import PphRulesSection from './PphRulesSection';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import {
  ARTICLES,
  ID_TYPES,
  TAX_BASE,
  TRX_CODES,
  errorMessage,
  groupDigits,
  num,
  pct,
  useCompanyProfile,
  useWhtCodes,
  type PartyTaxRow,
  type WhtCode,
} from './common';

const SECTIONS = ['company', 'parties', 'codes', 'units', 'items', 'pphRules'] as const;
type Section = (typeof SECTIONS)[number];

export default function MasterTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('tax');
  const [section, setSection] = useState<Section>('company');
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('master.sectionsLabel')}>
        {SECTIONS.map((s) => (
          <button
            key={s}
            type="button"
            aria-pressed={section === s}
            onClick={() => setSection(s)}
            className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors',
              section === s ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}
          >
            {t(`master.sections.${s}`)}
          </button>
        ))}
      </div>
      {section === 'company' && <CompanySection canEdit={canEdit} />}
      {section === 'parties' && <PartiesSection canEdit={canEdit} />}
      {section === 'codes' && <CodesSection canEdit={canEdit} />}
      {section === 'units' && <UnitsSection canEdit={canEdit} />}
      {section === 'items' && <ItemsSection canEdit={canEdit} />}
      {section === 'pphRules' && <PphRulesSection canEdit={canEdit} />}
    </div>
  );
}

// ───────────────────────────── perusahaan ─────────────────────────────

function CompanySection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data } = useCompanyProfile();
  const [f, setF] = useState({ isPkp: false, npwp: '', nitku: '', taxName: '', taxAddress: '', vatRate: '12', separatePurchaseTax: false });
  const [error, setError] = useState('');
  useEffect(() => {
    if (data) {
      setF({
        isPkp: data.isPkp,
        npwp: data.npwp ?? '',
        nitku: data.nitku ?? '',
        taxName: data.taxName ?? '',
        taxAddress: data.taxAddress ?? '',
        vatRate: String(num(data.vatRate)),
        separatePurchaseTax: data.separatePurchaseTax,
      });
    }
  }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${TAX_BASE}/company`, { ...f, vatRate: Number(f.vatRate) }),
    onSuccess: () => {
      toast.success(t('master.company.saved'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const set = <K extends keyof typeof f>(key: K, value: (typeof f)[K]) => setF((prev) => ({ ...prev, [key]: value }));

  return (
    <Card>
      <CardHeader><CardTitle className="flex items-center gap-2 text-base"><Building2 className="size-4" aria-hidden />{t('master.company.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-4">
        {data && data.issues.length > 0 ? (
          <div className="rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
            <p className="mb-1 flex items-center gap-1.5 font-medium"><AlertTriangle className="size-4" aria-hidden />{t('master.company.incomplete')}</p>
            <ul className="list-disc space-y-0.5 pl-5">{data.issues.map((i) => <li key={i}>{i}</li>)}</ul>
          </div>
        ) : data ? (
          <p className="flex items-center gap-1.5 text-sm text-success-text"><CheckCircle2 className="size-4" aria-hidden />{t('master.company.ready')}</p>
        ) : null}
        <fieldset disabled={!canEdit} className="grid gap-3 sm:grid-cols-2">
          <label className="flex items-center gap-3 sm:col-span-2">
            <Switch checked={f.isPkp} onCheckedChange={(v: boolean) => set('isPkp', v)} disabled={!canEdit} />
            <span className="text-sm">{t('master.company.isPkp')}</span>
          </label>
          <Field label={t('master.company.npwp')} hint={data?.npwp16 ? `16 digit: ${groupDigits(data.npwp16)}` : t('master.company.npwpHint')}>
            <Input inputMode="numeric" value={f.npwp} onChange={(e) => set('npwp', e.target.value)} />
          </Field>
          <Field label={t('master.company.nitku')} hint={data?.nitku22 ? `${t('master.company.nitkuUsed')}: ${groupDigits(data.nitku22)}` : t('master.company.nitkuHint')}>
            <Input inputMode="numeric" value={f.nitku} onChange={(e) => set('nitku', e.target.value)} />
          </Field>
          <Field label={t('master.company.taxName')}><Input value={f.taxName} onChange={(e) => set('taxName', e.target.value)} /></Field>
          <Field label={t('master.company.vatRate')} hint={t('master.company.vatRateHint')}>
            <NumberInput min={0} max={100} step="any" value={f.vatRate} onChange={(e) => set('vatRate', e.target.value)} />
          </Field>
          <Field label={t('master.company.taxAddress')} className="sm:col-span-2"><Input value={f.taxAddress} onChange={(e) => set('taxAddress', e.target.value)} /></Field>
          <div className="space-y-1 sm:col-span-2">
            <label className="flex items-center gap-3">
              <Switch checked={f.separatePurchaseTax} onCheckedChange={(v: boolean) => set('separatePurchaseTax', v)} disabled={!canEdit || !f.isPkp} />
              <span className="text-sm font-medium">{t('master.company.separate')}</span>
            </label>
            <p className="pl-12 text-xs text-muted-foreground">{t('master.company.separateHint')}</p>
          </div>
        </fieldset>
        <FormError message={error} />
        {canEdit && (
          <div className="flex justify-end">
            <Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
          </div>
        )}
      </CardContent>
    </Card>
  );
}

// ───────────────────────────── mitra ─────────────────────────────

const PARTY_FILTERS = ['type', 'incomplete'] as const;

function PartiesSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('tax');
  const list = useListState({ filters: PARTY_FILTERS });
  const [editing, setEditing] = useState<PartyTaxRow | null>(null);
  const query = useQuery({
    queryKey: ['tax', 'parties', list.params],
    queryFn: async () => (await api.get<Paginated<PartyTaxRow>>(`${TAX_BASE}/parties`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<PartyTaxRow>[]>(
    () => [
      {
        id: 'name',
        header: t('master.parties.columns.name'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.name}</p>
            <p className="text-xs text-muted-foreground">{t(`master.parties.types.${row.original.partyType}`, { defaultValue: row.original.partyType })}{row.original.isWapu ? ' · WAPU' : ''}</p>
          </div>
        ),
      },
      {
        id: 'id',
        header: t('master.parties.columns.id'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="num text-sm">{row.original.idType === 'TIN' ? groupDigits(row.original.npwp16) : row.original.idNumber ?? '—'}</p>
            <p className="text-xs text-muted-foreground">{t(`idTypes.${row.original.idType}`)}</p>
          </div>
        ),
      },
      { id: 'nitku', header: 'NITKU', meta: { hideBelow: 'lg' }, cell: ({ row }) => <span className="num text-xs">{groupDigits(row.original.nitku22)}</span> },
      { id: 'pph', header: t('master.parties.columns.pph'), meta: { hideBelow: 'md' }, cell: ({ row }) => row.original.pphCode ?? '—' },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => row.original.issues.length === 0
          ? <StatusBadge status="Approved" label={t('master.parties.complete')} tone="success" />
          : <span title={row.original.issues.join('\n')}><StatusBadge status="Pending" label={t('master.parties.incompleteBadge')} tone="warning" /></span>,
      },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => (
          <RowActions label={row.original.name} actions={[{ label: t('master.parties.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing(row.original) }]} />
        ),
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('master.parties.searchPlaceholder')}
        status={{ key: 'type', label: t('master.parties.typeLabel'), allLabel: t('master.parties.allTypes'),
          options: [{ value: 'Customer', label: t('master.parties.types.Customer') }, { value: 'Supplier', label: t('master.parties.types.Supplier') }] }}>
        <label className="flex items-center gap-2 text-sm">
          <Switch checked={list.filters.incomplete === 'true'} onCheckedChange={(v: boolean) => list.setFilter('incomplete', v ? 'true' : '')} />
          {t('master.parties.onlyIncomplete')}
        </label>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('master.parties.tableLabel')}
        itemLabel={t('master.parties.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.partyId}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('master.parties.empty') }}
      />
      {editing && <PartyDialog row={editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function PartyDialog({ row, onClose }: { row: PartyTaxRow; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data: codes } = useWhtCodes(true);
  const [f, setF] = useState({
    npwp: row.npwp ?? '',
    idType: row.idType,
    idNumber: row.idNumber ?? '',
    nitku: row.nitku ?? '',
    taxName: row.taxName ?? '',
    taxAddress: row.taxAddress ?? row.address ?? '',
    country: row.country,
    email: row.email ?? '',
    trxCode: row.trxCode ?? '',
    pphCodeId: row.pphCodeId ?? '',
  });
  const [error, setError] = useState('');
  const set = <K extends keyof typeof f>(key: K, value: (typeof f)[K]) => setF((prev) => ({ ...prev, [key]: value }));
  const save = useMutation({
    mutationFn: () => api.put(`${TAX_BASE}/parties/${row.partyId}`, f),
    onSuccess: () => {
      toast.success(t('master.parties.saved'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      queryClient.invalidateQueries({ queryKey: ['parties'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('master.parties.dialogTitle', { name: row.name })}</DialogTitle>
          <DialogDescription>{t('master.parties.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('output.detail.docType')}>
              {(control) => (
                <Select value={f.idType} onValueChange={(v) => set('idType', v ?? f.idType)}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{ID_TYPES.map((c) => <SelectItem key={c} value={c}>{t(`idTypes.${c}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label="NPWP" hint={t('master.parties.npwpHint')}><Input inputMode="numeric" value={f.npwp} onChange={(e) => set('npwp', e.target.value)} /></Field>
            {f.idType !== 'TIN' && (
              <Field label={t('output.detail.docNumber')} hint={f.idType === 'National ID' ? t('master.parties.nikHint') : undefined}>
                <Input value={f.idNumber} onChange={(e) => set('idNumber', e.target.value)} />
              </Field>
            )}
            <Field label="NITKU" hint={t('master.parties.nitkuHint')}><Input inputMode="numeric" value={f.nitku} onChange={(e) => set('nitku', e.target.value)} /></Field>
            <Field label={t('master.parties.taxName')} hint={t('master.parties.taxNameHint')}><Input value={f.taxName} onChange={(e) => set('taxName', e.target.value)} /></Field>
            <Field label={t('output.detail.country')}><Input maxLength={3} value={f.country} onChange={(e) => set('country', e.target.value.toUpperCase())} /></Field>
            <Field label={t('output.detail.address')} className="sm:col-span-2"><Input value={f.taxAddress} onChange={(e) => set('taxAddress', e.target.value)} /></Field>
            <Field label={t('output.detail.email')}><Input type="email" value={f.email} onChange={(e) => set('email', e.target.value)} /></Field>
            <Field label={t('master.parties.trxCode')} hint={t('master.parties.trxCodeHint')}>
              {(control) => (
                <Select value={f.trxCode || NONE_VALUE} onValueChange={(v) => set('trxCode', !v || v === NONE_VALUE ? '' : v)}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('master.parties.trxAuto')}</SelectItem>
                    {TRX_CODES.map((c) => <SelectItem key={c} value={c}>{c} · {t(`trxCodes.${c}`)}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('master.parties.pphCode')} hint={t('master.parties.pphCodeHint')} className="sm:col-span-2">
              {(control) => (
                <Select value={f.pphCodeId || NONE_VALUE} onValueChange={(v) => set('pphCodeId', !v || v === NONE_VALUE ? '' : v)}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('withholding.form.noCode')}</SelectItem>
                    {(codes ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name} ({pct(c.rate)})</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── jenis PPh ─────────────────────────────

interface AccountOption {
  id: string;
  accountNumber: string;
  name: string;
  rootType: string;
  isGroup: boolean;
  isActive: boolean;
}

function CodesSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data, isLoading, error, refetch } = useWhtCodes(false);
  const [editing, setEditing] = useState<{ open: boolean; row: WhtCode | null }>({ open: false, row: null });
  const [deleting, setDeleting] = useState<WhtCode | null>(null);
  const remove = useMutation({
    mutationFn: async (id: string) => (await api.delete<{ message: string }>(`${TAX_BASE}/withholding-codes/${id}`)).data,
    onSuccess: (res) => {
      toast.success(res.message);
      queryClient.invalidateQueries({ queryKey: ['tax'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const columns = useMemo<ColumnDef<WhtCode>[]>(
    () => [
      { id: 'code', header: t('withholding.columns.code'), cell: ({ row }) => <span className="num font-medium">{row.original.code}</span> },
      { id: 'name', header: t('master.codes.name'), cell: ({ row }) => <span className="block max-w-80 truncate">{row.original.name}</span> },
      { id: 'article', header: t('withholding.form.article'), meta: { hideBelow: 'sm' }, cell: ({ row }) => row.original.article },
      { id: 'rate', header: t('withholding.columns.rate'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{pct(row.original.rate)}</span> },
      { id: 'account', header: t('master.codes.account'), meta: { hideBelow: 'md' },
        cell: ({ row }) => row.original.payableAccountNumber ? `${row.original.payableAccountNumber} · ${row.original.payableAccountName}` : t('master.codes.defaultAccount') },
      { id: 'active', header: t('common.status'), meta: { hideBelow: 'sm' },
        cell: ({ row }) => row.original.isActive ? <StatusBadge status="Approved" label={t('master.codes.active')} tone="success" /> : <StatusBadge status="Cancelled" label={t('master.codes.inactive')} tone="neutral" /> },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => (
          <RowActions label={row.original.code} actions={[
            { label: t('master.codes.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing({ open: true, row: row.original }) },
            { label: t('master.codes.delete'), icon: Trash2, tone: 'danger', hidden: !canEdit, onSelect: () => setDeleting(row.original) },
          ]} />
        ),
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-sm text-muted-foreground">{t('master.codes.description')}</p>
        {canEdit && <Button onClick={() => setEditing({ open: true, row: null })}><Plus aria-hidden />{t('master.codes.create')}</Button>}
      </div>
      <DataTable label={t('master.codes.tableLabel')} columns={columns} data={data} getRowId={(r) => r.id} loading={isLoading} error={error}
        onRetry={() => refetch()} empty={{ title: t('master.codes.empty') }} />
      {editing.open && <CodeDialog row={editing.row} onClose={() => setEditing({ open: false, row: null })} />}
      <ConfirmDialog
        open={deleting !== null}
        onOpenChange={(o) => !o && setDeleting(null)}
        title={t('master.codes.deleteTitle')}
        description={t('master.codes.deleteDescription', { code: deleting?.code ?? '' })}
        confirmLabel={t('master.codes.delete')}
        tone="danger"
        loading={remove.isPending}
        onConfirm={async () => {
          if (!deleting) return;
          await remove.mutateAsync(deleting.id);
          setDeleting(null);
        }}
      />
    </div>
  );
}

function CodeDialog({ row, onClose }: { row: WhtCode | null; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data: accounts } = useQuery<AccountOption[]>({
    queryKey: ['coa-options'],
    queryFn: async () => ((await api.get('/coa/flat')).data as AccountOption[]).filter((a) => a.isActive),
  });
  const liabilities = (accounts ?? []).filter((a) => !a.isGroup && a.rootType === 'LIABILITY');
  const [f, setF] = useState({
    code: row?.code ?? '',
    name: row?.name ?? '',
    article: row?.article ?? 'PPh23',
    rate: row ? String(num(row.rate)) : '2',
    payableAccountId: row?.payableAccountId ?? '',
    isActive: row?.isActive ?? true,
  });
  const [error, setError] = useState('');
  const set = <K extends keyof typeof f>(key: K, value: (typeof f)[K]) => setF((prev) => ({ ...prev, [key]: value }));
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, rate: Number(f.rate), payableAccountId: f.payableAccountId || null };
      return row ? api.put(`${TAX_BASE}/withholding-codes/${row.id}`, body) : api.post(`${TAX_BASE}/withholding-codes`, body);
    },
    onSuccess: () => {
      toast.success(t('master.codes.saved'));
      queryClient.invalidateQueries({ queryKey: ['tax'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row ? t('master.codes.editTitle', { code: row.code }) : t('master.codes.create')}</DialogTitle>
          <DialogDescription>{t('master.codes.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('withholding.columns.code')} required><Input value={f.code} onChange={(e) => set('code', e.target.value)} placeholder="24-104-01" /></Field>
            <Field label={t('withholding.form.article')} required>
              {(control) => (
                <Select value={f.article} onValueChange={(v) => set('article', v ?? f.article)}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{ARTICLES.map((a) => <SelectItem key={a} value={a}>{a}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('master.codes.name')} required className="sm:col-span-2"><Input value={f.name} onChange={(e) => set('name', e.target.value)} /></Field>
            <Field label={t('withholding.columns.rate')} required><NumberInput min={0} max={100} step="any" value={f.rate} onChange={(e) => set('rate', e.target.value)} /></Field>
            <Field label={t('master.codes.account')} hint={t('master.codes.accountHint')}>
              {(control) => (
                <Select value={f.payableAccountId || NONE_VALUE} onValueChange={(v) => set('payableAccountId', !v || v === NONE_VALUE ? '' : v)}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('master.codes.defaultAccount')}</SelectItem>
                    {liabilities.map((a) => <SelectItem key={a.id} value={a.id}>{a.accountNumber} · {a.name}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <label className="flex items-center gap-3 sm:col-span-2">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => set('isActive', v)} />
              <span className="text-sm">{t('master.codes.active')}</span>
            </label>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.code.trim() || !f.name.trim() || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── satuan ─────────────────────────────

const UNIT_CODES: Array<[string, string]> = [
  ['UM.0001', 'Metrik Ton'], ['UM.0002', 'Wet Ton'], ['UM.0003', 'Kilogram'], ['UM.0004', 'Gram'], ['UM.0005', 'Karat'],
  ['UM.0006', 'Kiloliter'], ['UM.0007', 'Liter'], ['UM.0008', 'Barrel'], ['UM.0009', 'MMBTU'], ['UM.0010', 'Ampere'],
  ['UM.0011', 'Sentimeter Kubik'], ['UM.0012', 'Meter Persegi'], ['UM.0013', 'Meter'], ['UM.0014', 'Inci'], ['UM.0015', 'Sentimeter'],
  ['UM.0016', 'Yard'], ['UM.0017', 'Lusin'], ['UM.0018', 'Unit'], ['UM.0019', 'Set'], ['UM.0020', 'Lembar'], ['UM.0021', 'Piece'],
  ['UM.0022', 'Boks'], ['UM.0023', 'Tahun'], ['UM.0024', 'Bulan'], ['UM.0025', 'Minggu'], ['UM.0026', 'Hari'], ['UM.0027', 'Jam'],
  ['UM.0028', 'Menit'], ['UM.0030', 'Kegiatan'], ['UM.0033', 'Lainnya'], ['UM.0036', 'Drum'], ['UM.0037', 'Karton'],
];
const unitName = (code: string | null | undefined) => UNIT_CODES.find(([c]) => c === code)?.[1] ?? '';

function UnitCodeSelect({ value, onChange, allowNone, disabled }: { value: string; onChange: (v: string) => void; allowNone?: boolean; disabled?: boolean }) {
  const { t } = useTranslation('tax');
  return (
    <Select value={value || NONE_VALUE} onValueChange={(v) => onChange(!v || v === NONE_VALUE ? '' : v)} disabled={disabled}>
      <SelectTrigger aria-label={t('master.units.code')}><SelectValue /></SelectTrigger>
      <SelectContent>
        {allowNone && <SelectItem value={NONE_VALUE}>{t('master.items.fromUnit')}</SelectItem>}
        {UNIT_CODES.map(([c, n]) => <SelectItem key={c} value={c}>{c} · {n}</SelectItem>)}
      </SelectContent>
    </Select>
  );
}

function UnitsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data } = useQuery({
    queryKey: ['tax', 'units'],
    queryFn: async () => (await api.get<{ data: Array<{ unit: string; unitCode: string }>; unmapped: string[] }>(`${TAX_BASE}/unit-codes`)).data,
  });
  const [unit, setUnit] = useState('');
  const [code, setCode] = useState('UM.0003');
  const saveUnit = useMutation({
    mutationFn: (body: { unit: string; unitCode: string }) => api.put(`${TAX_BASE}/unit-codes`, body),
    onSuccess: () => {
      toast.success(t('master.units.saved'));
      setUnit('');
      queryClient.invalidateQueries({ queryKey: ['tax', 'units'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const removeUnit = useMutation({
    mutationFn: (u: string) => api.delete(`${TAX_BASE}/unit-codes`, { params: { unit: u } }),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['tax', 'units'] }),
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('master.units.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-4">
        <p className="text-sm text-muted-foreground">{t('master.units.description')}</p>
        {(data?.unmapped ?? []).length > 0 && (
          <div className="rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
            <p className="font-medium">{t('master.units.unmapped')}</p>
            <div className="mt-1 flex flex-wrap gap-1.5">
              {(data?.unmapped ?? []).map((u) => (
                <button key={u} type="button" disabled={!canEdit} className="rounded-sm bg-background px-2 py-0.5 text-xs text-foreground hover:bg-muted" onClick={() => setUnit(u)}>{u}</button>
              ))}
            </div>
          </div>
        )}
        {canEdit && (
          <div className="flex flex-wrap items-end gap-2">
            <Field label={t('master.units.unit')} className="w-40"><Input value={unit} onChange={(e) => setUnit(e.target.value)} placeholder="kg" /></Field>
            <Field label={t('master.units.code')} className="w-64">{() => <UnitCodeSelect value={code} onChange={setCode} />}</Field>
            <Button onClick={() => saveUnit.mutate({ unit, unitCode: code })} disabled={!unit.trim() || saveUnit.isPending}><Plus aria-hidden />{t('master.units.add')}</Button>
          </div>
        )}
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full text-sm">
            <thead className="bg-muted/50 text-xs text-muted-foreground">
              <tr><th className="px-2 py-1.5 text-left">{t('master.units.unit')}</th><th className="px-2 py-1.5 text-left">{t('master.units.code')}</th><th className="w-12" /></tr>
            </thead>
            <tbody>
              {(data?.data ?? []).map((u) => (
                <tr key={u.unit} className="border-t border-border">
                  <td className="px-2 py-1.5">{u.unit}</td>
                  <td className="px-2 py-1.5"><span className="num">{u.unitCode}</span> <span className="text-xs text-muted-foreground">{unitName(u.unitCode)}</span></td>
                  <td className="px-2 py-1 text-right">
                    {canEdit && (
                      <Button variant="ghost" size="icon" aria-label={t('master.units.remove', { unit: u.unit })} onClick={() => removeUnit.mutate(u.unit)}>
                        <Trash2 aria-hidden />
                      </Button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </CardContent>
    </Card>
  );
}

// ───────────────────────────── item ─────────────────────────────

interface ItemRow {
  refType: 'inventory' | 'service';
  refId: string;
  code: string;
  name: string;
  unit: string;
  goodsCode: string | null;
  unitCode: string | null;
  mappedUnitCode: string | null;
  pphCodeId: string | null;
  pphCode: string | null;
  pphName: string | null;
}

const ITEM_FILTERS = ['type'] as const;

function ItemsSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('tax');
  const list = useListState({ filters: ITEM_FILTERS });
  const [editing, setEditing] = useState<ItemRow | null>(null);
  const query = useQuery({
    queryKey: ['tax', 'items', list.params],
    queryFn: async () => (await api.get<Paginated<ItemRow>>(`${TAX_BASE}/items`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<ItemRow>[]>(
    () => [
      {
        id: 'name',
        header: t('master.items.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.name}</p>
            <p className="text-xs text-muted-foreground">{row.original.code} · {t(`master.items.types.${row.original.refType}`)}</p>
          </div>
        ),
      },
      { id: 'goods', header: t('master.items.goodsCode'), cell: ({ row }) => <span className="num">{row.original.goodsCode ?? '000000'}</span> },
      {
        id: 'unit',
        header: t('master.units.code'),
        meta: { hideBelow: 'sm' },
        cell: ({ row }) => {
          const code = row.original.unitCode ?? row.original.mappedUnitCode;
          return (
            <span className="text-sm">
              {row.original.unit} → <span className="num">{code ?? (row.original.refType === 'service' ? 'UM.0030' : 'UM.0033')}</span>
              {!row.original.unitCode && !row.original.mappedUnitCode && <span className="text-xs text-warning-text"> ({t('master.items.fallback')})</span>}
            </span>
          );
        },
      },
      { id: 'pph', header: t('master.parties.columns.pph'), meta: { hideBelow: 'md' }, cell: ({ row }) => row.original.pphCode ?? '—' },
      {
        id: 'actions',
        header: () => <span className="sr-only">{t('common.actions')}</span>,
        meta: { align: 'right', headerClassName: 'w-12', cellClassName: 'w-12 py-0' },
        cell: ({ row }) => <RowActions label={row.original.name} actions={[{ label: t('master.items.edit'), icon: Pencil, hidden: !canEdit, onSelect: () => setEditing(row.original) }]} />,
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('master.items.description')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('master.items.searchPlaceholder')}
        status={{ key: 'type', label: t('master.items.typeLabel'), allLabel: t('master.items.allTypes'),
          options: [{ value: 'inventory', label: t('master.items.types.inventory') }, { value: 'service', label: t('master.items.types.service') }] }} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('master.items.tableLabel')}
        itemLabel={t('master.items.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => `${r.refType}:${r.refId}`}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('master.items.empty') }}
      />
      {editing && <ItemDialog row={editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function ItemDialog({ row, onClose }: { row: ItemRow; onClose: () => void }) {
  const { t } = useTranslation('tax');
  const queryClient = useQueryClient();
  const { data: codes } = useWhtCodes(true);
  const [goodsCode, setGoodsCode] = useState(row.goodsCode ?? '');
  const [unitCode, setUnitCode] = useState(row.unitCode ?? '');
  const [pphCodeId, setPphCodeId] = useState(row.pphCodeId ?? '');
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.put(`${TAX_BASE}/items/${row.refType}/${row.refId}`, { goodsCode, unitCode, pphCodeId }),
    onSuccess: () => {
      toast.success(t('master.items.saved'));
      queryClient.invalidateQueries({ queryKey: ['tax', 'items'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row.name}</DialogTitle>
          <DialogDescription>{row.code} · {row.unit}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('master.items.goodsCode')} hint={t('master.items.goodsCodeHint')}>
            <Input inputMode="numeric" maxLength={6} value={goodsCode} onChange={(e) => setGoodsCode(e.target.value.replace(/\D/g, ''))} placeholder="000000" />
          </Field>
          <Field label={t('master.units.code')} hint={t('master.items.unitHint', { unit: row.unit })}>
            {() => <UnitCodeSelect value={unitCode} onChange={setUnitCode} allowNone />}
          </Field>
          <Field label={t('master.parties.pphCode')} hint={t('master.items.pphHint')}>
            {(control) => (
              <Select value={pphCodeId || NONE_VALUE} onValueChange={(v) => setPphCodeId(!v || v === NONE_VALUE ? '' : v)}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value={NONE_VALUE}>{t('withholding.form.noCode')}</SelectItem>
                  {(codes ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name} ({pct(c.rate)})</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={(goodsCode !== '' && goodsCode.length !== 6) || save.isPending}>
            {save.isPending ? t('common.saving') : t('common.save')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
