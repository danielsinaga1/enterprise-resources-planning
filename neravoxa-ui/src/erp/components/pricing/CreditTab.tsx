/**
 * Batas kredit per pelanggan: pemakaian (piutang + pesanan terbuka), sisa, penahanan kredit, daftar harga, grup pelanggan,
 * dan sales bawaan pelanggan.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatRupiah } from '@/lib/format';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { SP_BASE, errorMessage, num, useCustomerGroups, useSalespeople, type CreditStatus, type PriceListRow } from './common';

const FILTERS = ['filter'] as const;
const NO_LIST = '__none__';

function StatusCell({ row }: { row: CreditStatus }) {
  const { t } = useTranslation('pricing');
  if (row.isOnHold) return <StatusBadge status="Hold" label={t('credit.status.hold')} tone="danger" />;
  if (row.creditLimit == null) return <StatusBadge status="Unlimited" label={t('credit.status.unlimited')} tone="neutral" />;
  if (row.isOverLimit) return <StatusBadge status="Over" label={t('credit.status.over')} tone="warning" />;
  return <StatusBadge status="Ok" label={t('credit.status.ok')} tone="success" />;
}

export default function CreditTab({ canEdit, canManageCredit }: { canEdit: boolean; canManageCredit: boolean }) {
  const { t } = useTranslation('pricing');
  const list = useListState({ filters: FILTERS });
  const [editing, setEditing] = useState<CreditStatus | null>(null);
  const query = useQuery({
    queryKey: ['sales-pricing', 'customers', list.params],
    queryFn: async () => (await api.get<Paginated<CreditStatus>>(`${SP_BASE}/customers`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<CreditStatus>[]>(
    () => [
      {
        id: 'customer',
        header: t('credit.cols.customer'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            {canEdit ? <DocumentLink className="font-sans text-sm" onClick={() => setEditing(row.original)}>{row.original.partyName}</DocumentLink>
              : <span className="font-medium">{row.original.partyName}</span>}
            {(row.original.priceListCode || row.original.customerGroupCode || row.original.salespersonName) && (
              <span className="text-xs text-muted-foreground">
                {[row.original.priceListCode && t('credit.priceList', { code: row.original.priceListCode }),
                  row.original.customerGroupCode && t('credit.group', { code: row.original.customerGroupCode }),
                  row.original.salespersonName && t('credit.salesperson', { name: row.original.salespersonName })].filter(Boolean).join(' · ')}
              </span>
            )}
          </div>
        ),
      },
      { id: 'limit', header: t('credit.cols.limit'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.creditLimit == null ? '—' : formatRupiah(row.original.creditLimit)}</span> },
      { id: 'ar', header: t('credit.cols.ar'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{formatRupiah(row.original.arOutstanding)}</span> },
      { id: 'open', header: t('credit.cols.openOrders'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{formatRupiah(row.original.openOrders)}</span> },
      {
        id: 'available',
        header: t('credit.cols.available'),
        meta: { align: 'right' },
        cell: ({ row }) => row.original.available == null ? <span className="text-muted-foreground">—</span> : (
          <span className={cn('num font-medium', num(row.original.available) < 0 && 'text-danger-text')}>
            {formatRupiah(row.original.available)}
            {row.original.usagePct != null && <span className="block text-xs font-normal text-muted-foreground">{t('credit.usage', { pct: num(row.original.usagePct) })}</span>}
          </span>
        ),
      },
      { id: 'status', header: t('credit.cols.status'), cell: ({ row }) => <StatusCell row={row.original} /> },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('credit.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('credit.searchPlaceholder')}
        status={{ key: 'filter', label: t('credit.filter.label'), allLabel: t('credit.filter.all'),
          options: (['limited', 'over', 'hold'] as const).map((v) => ({ value: v, label: t(`credit.filter.${v}`) })) }} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('credit.tableLabel')}
        itemLabel={t('credit.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.partyId}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing(r) : undefined}
        empty={{ title: t('credit.empty.title'), description: t('credit.empty.description') }}
      />
      {editing && <TermsDialog row={editing} canManageCredit={canManageCredit} onClose={() => setEditing(null)} />}
    </div>
  );
}

function TermsDialog({ row, canManageCredit, onClose }: { row: CreditStatus; canManageCredit: boolean; onClose: () => void }) {
  const { t } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data: lists } = useQuery({
    queryKey: ['sales-pricing', 'price-lists', 'options'],
    queryFn: async () => (await api.get<Paginated<PriceListRow>>(`${SP_BASE}/price-lists`, { params: { limit: 500 } })).data.data,
  });
  const { data: groups } = useCustomerGroups();
  const { data: salespeople } = useSalespeople();
  const [f, setF] = useState({
    creditLimit: row.creditLimit == null ? '' : String(num(row.creditLimit)),
    isOnHold: row.isOnHold,
    holdReason: row.holdReason ?? '',
    priceListId: row.priceListId ?? NO_LIST,
    customerGroupId: row.customerGroupId ?? NO_LIST,
    salespersonId: row.salespersonId ?? NO_LIST,
  });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.put(`${SP_BASE}/customers/${row.partyId}`, {
      ...(canManageCredit ? {
        creditLimit: f.creditLimit === '' ? null : Number(f.creditLimit),
        isOnHold: f.isOnHold,
        holdReason: f.isOnHold ? f.holdReason.trim() || null : null,
      } : {}),
      priceListId: f.priceListId === NO_LIST ? null : f.priceListId,
      customerGroupId: f.customerGroupId === NO_LIST ? null : f.customerGroupId,
      salespersonId: f.salespersonId === NO_LIST ? null : f.salespersonId,
    }),
    onSuccess: () => {
      toast.success(t('credit.saved'));
      queryClient.invalidateQueries({ queryKey: ['sales-pricing'] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = !f.isOnHold || !canManageCredit || f.holdReason.trim().length > 0;
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row.partyName}</DialogTitle>
          <DialogDescription>{t('credit.dialog.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <dl className="grid grid-cols-3 gap-2 rounded-md bg-muted/40 p-3 text-sm">
            <div><dt className="text-xs text-muted-foreground">{t('credit.cols.ar')}</dt><dd className="num">{formatRupiah(row.arOutstanding)}</dd></div>
            <div><dt className="text-xs text-muted-foreground">{t('credit.cols.openOrders')}</dt><dd className="num">{formatRupiah(row.openOrders)}</dd></div>
            <div><dt className="text-xs text-muted-foreground">{t('credit.cols.exposure')}</dt><dd className="num font-medium">{formatRupiah(row.exposure)}</dd></div>
          </dl>
          <fieldset disabled={!canManageCredit} className="space-y-3">
            <Field label={t('credit.dialog.limit')} hint={t('credit.dialog.limitHint')}>
              <NumberInput min={0} step="any" value={f.creditLimit} onChange={(e) => setF({ ...f, creditLimit: e.target.value })} />
            </Field>
            <label className="flex items-center gap-3">
              <Switch checked={f.isOnHold} onCheckedChange={(v: boolean) => setF({ ...f, isOnHold: v })} disabled={!canManageCredit} />
              <span className="text-sm">{t('credit.dialog.hold')}</span>
            </label>
            {f.isOnHold && (
              <Field label={t('credit.dialog.holdReason')} required>
                <Input value={f.holdReason} onChange={(e) => setF({ ...f, holdReason: e.target.value })} placeholder={t('credit.dialog.holdReasonPlaceholder')} />
              </Field>
            )}
            {!canManageCredit && <p className="text-xs text-muted-foreground">{t('credit.dialog.noCap')}</p>}
          </fieldset>
          <Field label={t('credit.dialog.priceList')} hint={t('credit.dialog.priceListHint')}>
            {(control) => (
              <Select value={f.priceListId} onValueChange={(v) => setF({ ...f, priceListId: v })}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value={NO_LIST}>{t('credit.dialog.defaultList')}</SelectItem>
                  {(lists ?? []).map((l) => (
                    <SelectItem key={l.id} value={l.id}>{l.code} · {l.name}{l.isActive ? '' : ` (${t('lists.status.Inactive')})`}</SelectItem>
                  ))}
                </SelectContent>
              </Select>
            )}
          </Field>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('credit.dialog.group')} hint={t('credit.dialog.groupHint')}>
              {(control) => (
                <Select value={f.customerGroupId} onValueChange={(v) => setF({ ...f, customerGroupId: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NO_LIST}>{t('credit.dialog.noGroup')}</SelectItem>
                    {(groups ?? []).map((g) => (
                      <SelectItem key={g.id} value={g.id}>{g.code} · {g.name}{g.isActive ? '' : ` (${t('lists.status.Inactive')})`}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('credit.dialog.salesperson')} hint={t('credit.dialog.salespersonHint')}>
              {(control) => (
                <Select value={f.salespersonId} onValueChange={(v) => setF({ ...f, salespersonId: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NO_LIST}>{t('credit.dialog.noSalesperson')}</SelectItem>
                    {(salespeople ?? []).filter((sp) => sp.isActive || sp.id === row.salespersonId).map((sp) => (
                      <SelectItem key={sp.id} value={sp.id}>{sp.code} · {sp.name}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
