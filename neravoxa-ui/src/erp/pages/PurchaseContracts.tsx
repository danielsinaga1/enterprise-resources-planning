/**
 * Kontrak & Subkontrak (/purchase-contracts); tab di ?tab= (list | settings).
 * Kontrak pasokan (payung): harga & komitmen per barang, PO dibuat dari kontrak (call-off) dan dijaga sisa komitmen, plafon,
 * masa berlaku, serta pemasoknya. Subkontrak pekerjaan: BOQ → sertifikat progres → invoice pembelian dengan retensi.
 * Parameter: ?contract=<id> membuka detail, ?new=Supply|Work membuka form kontrak baru.
 * Hak akses: modul Purchase Order (lihat/ubah); aktifkan, adendum, tutup/akhiri, sahkan sertifikat, dan lepas retensi
 * butuh kapabilitas purchase.contract_manage.
 */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { HardHat, Plus, ScrollText } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { can, cap } from '@/lib/permissions';
import { useSearchParams } from '@/lib/router';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from '@/components/ui/dropdown-menu';
import { DataTable, DocumentLink, FilterBar, PageHeader, StatusBadge, listTableProps } from '@/components/shared';
import { ComboboxFilter } from '@/components/shared/combobox-filter';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { FormError } from '@/components/sales/dialog-parts-b';
import ContractFormDialog from '@/components/contract/ContractFormDialog';
import ContractDetailDialog from '@/components/contract/ContractDetailDialog';
import {
  CONTRACT_FILTERS,
  CONTRACT_MANAGE_CAP,
  KTR_BASE,
  KTR_KEY,
  STATUS_TONE,
  accountOptions,
  errorMessage,
  useContractSettings,
  useLeafAccounts,
  type ContractDetail,
  type ContractKind,
  type ContractListResponse,
  type ContractRow,
} from '@/components/contract/common';

const TABS = ['list', 'settings'] as const;
type Tab = (typeof TABS)[number];
const FILTERS = ['status', 'kind'] as const;

const CARDS = [
  { key: 'active', status: 'Active', tone: 'text-success-text' },
  { key: 'expiring', status: 'Expiring', tone: 'text-warning-text' },
  { key: 'expired', status: 'Expired', tone: 'text-danger-text' },
  { key: 'draft', status: 'Draft', tone: '' },
] as const;

export default function PurchaseContracts() {
  const { t } = useTranslation('contract');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'list';
  const canEdit = can('purchase_order', 'edit');
  const canManage = cap(CONTRACT_MANAGE_CAP);
  const changeTab = (v: string) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (v === 'list') next.delete('tab');
    else next.set('tab', v);
    return next;
  });
  return (
    <Tabs value={tab} onValueChange={changeTab} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="list" className="mt-0">{tab === 'list' && <ListTab canEdit={canEdit} canManage={canManage} />}</TabsContent>
      <TabsContent value="settings" className="mt-0">{tab === 'settings' && <SettingsCard canManage={canManage} />}</TabsContent>
    </Tabs>
  );
}

function ListTab({ canEdit, canManage }: { canEdit: boolean; canManage: boolean }) {
  const { t } = useTranslation('contract');
  const list = useListState({ filters: FILTERS });
  const [searchParams, setSearchParams] = useSearchParams();
  const [form, setForm] = useState<{ mode: 'edit' | 'amend'; contract: ContractDetail } | null>(null);
  const openId = searchParams.get('contract');
  const rawNew = searchParams.get('new');
  const newKind: ContractKind | null = rawNew === 'Supply' || rawNew === 'Work' ? rawNew : null;
  const query = useQuery({
    queryKey: [KTR_KEY, 'list', list.params],
    queryFn: async () => (await api.get<ContractListResponse>(KTR_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const setParam = (key: string, value: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (value) next.set(key, value);
    else next.delete(key);
    return next;
  });
  const summary = query.data?.summary;

  const columns = useMemo<ColumnDef<ContractRow>[]>(() => [
    {
      id: 'contract', header: t('cols.contract'),
      cell: ({ row }) => {
        const r = row.original;
        return (
          <div className="flex min-w-0 flex-col items-start">
            <DocumentLink onClick={() => setParam('contract', r.id)}>{r.contractNumber}</DocumentLink>
            <span className="text-sm">{r.title}</span>
            <span className="text-xs text-muted-foreground">{[r.partyName, r.referenceNo].filter(Boolean).join(' · ')}</span>
            <span className="text-xs text-muted-foreground md:hidden">{t(`kind.${r.kind}`)} · {formatDate(r.startDate)} – {formatDate(r.endDate)}</span>
          </div>
        );
      },
    },
    {
      id: 'kind', header: t('cols.kind'), meta: { hideBelow: 'md' },
      cell: ({ row }) => (
        <span className="inline-flex items-center gap-1.5 text-sm">
          {row.original.kind === 'Work' ? <HardHat className="size-4 text-muted-foreground" aria-hidden /> : <ScrollText className="size-4 text-muted-foreground" aria-hidden />}
          {t(`kind.${row.original.kind}`)}
        </span>
      ),
    },
    {
      id: 'validity', header: t('cols.validity'), meta: { hideBelow: 'md' },
      cell: ({ row }) => {
        const r = row.original;
        return (
          <div className="text-sm">
            <span className="block whitespace-nowrap">{formatDate(r.startDate)} – {formatDate(r.endDate)}</span>
            {r.expired ? <span className="block text-xs font-medium text-danger-text">{t('list.expired')}</span>
              : r.expiringSoon ? <span className="block text-xs font-medium text-warning-text">{t('list.daysLeft', { count: r.daysLeft })}</span> : null}
          </div>
        );
      },
    },
    {
      id: 'value', header: t('cols.value'), meta: { align: 'right', hideBelow: 'sm' },
      cell: ({ row }) => {
        const r = row.original;
        return (
          <div className="text-right text-sm">
            <span className="num block">{r.contractValue == null ? t('list.noCap') : formatRupiah(r.contractValue)}</span>
            <span className="num block text-xs text-muted-foreground">
              {t(r.kind === 'Work' ? 'list.certified' : 'list.ordered', { amount: formatRupiah(r.usedValue) })}
              {r.usagePct != null && ` · ${formatNumber(r.usagePct, { maxDecimals: 1 })}%`}
            </span>
          </div>
        );
      },
    },
    {
      id: 'retention', header: t('cols.retention'), meta: { align: 'right', hideBelow: 'lg' },
      cell: ({ row }) => (row.original.kind === 'Work'
        ? <span className="num text-sm">{formatRupiah(row.original.retentionBalance)}</span>
        : <span className="text-muted-foreground">—</span>),
    },
    {
      id: 'status', header: t('cols.status'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start gap-1">
          <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />
          {row.original.expired && <StatusBadge status="Expired" label={t('status.Expired')} tone="danger" />}
        </div>
      ),
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
  ], [t]);

  const createButton = canEdit ? (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button><Plus aria-hidden />{t('list.create')}</Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-72">
        {(['Supply', 'Work'] as const).map((k) => (
          <DropdownMenuItem key={k} onSelect={() => setParam('new', k)} className="flex-col items-start gap-0.5">
            <span className="font-medium">{t(`kind.${k}`)}</span>
            <span className="text-xs text-muted-foreground">{t(`kindHint.${k}`)}</span>
          </DropdownMenuItem>
        ))}
      </DropdownMenuContent>
    </DropdownMenu>
  ) : undefined;

  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">{t('list.hint')}</p>
      <div role="group" aria-label={t('list.summaryLabel')} className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
        {CARDS.map((c) => (
          <button key={c.key} type="button" aria-pressed={list.filters.status === c.status}
            onClick={() => list.setFilter('status', list.filters.status === c.status ? '' : c.status)}
            className={cn('rounded-md border border-border p-3 text-left transition-colors hover:bg-muted/50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring',
              list.filters.status === c.status && 'border-primary bg-primary-subtle/40')}>
            <span className="block text-xs text-muted-foreground">{t(`list.cards.${c.key}`)}</span>
            <span className={cn('num block text-lg font-semibold', (summary?.[c.key] ?? 0) > 0 && c.tone)}>{summary?.[c.key] ?? 0}</span>
          </button>
        ))}
        <div className="rounded-md border border-border p-3">
          <span className="block text-xs text-muted-foreground">{t('list.cards.activeValue')}</span>
          <span className="num block truncate text-lg font-semibold" title={formatRupiah(summary?.activeValue ?? 0)}>{formatRupiah(summary?.activeValue ?? 0, { compact: true })}</span>
        </div>
        <div className="rounded-md border border-border p-3">
          <span className="block text-xs text-muted-foreground">{t('list.cards.retention')}</span>
          <span className="num block truncate text-lg font-semibold" title={formatRupiah(summary?.retentionBalance ?? 0)}>{formatRupiah(summary?.retentionBalance ?? 0, { compact: true })}</span>
        </div>
      </div>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('list.searchPlaceholder')}
        status={{ key: 'status', label: t('cols.status'), allLabel: t('list.allStatus'), options: CONTRACT_FILTERS.map((v) => ({ value: v, label: t(`filter.${v}`) })) }}
        actions={createButton}>
        <ComboboxFilter label={t('cols.kind')} allLabel={t('list.allKinds')} value={list.filters.kind ?? ''}
          onChange={(v) => list.setFilter('kind', v)} options={(['Supply', 'Work'] as const).map((k) => ({ value: k, label: t(`kind.${k}`) }))} />
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('list.tableLabel')}
        itemLabel={t('list.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setParam('contract', r.id)}
        empty={{ title: t('list.empty.title'), description: t('list.empty.description') }}
      />
      {openId && !form && (
        <ContractDetailDialog id={openId} canEdit={canEdit} canManage={canManage}
          onEdit={(c) => setForm({ mode: 'edit', contract: c })}
          onAmend={(c) => setForm({ mode: 'amend', contract: c })}
          onClose={() => setParam('contract', null)} />
      )}
      {(form || newKind) && (
        <ContractFormDialog mode={form?.mode ?? 'create'} contract={form?.contract ?? null} initialKind={newKind ?? 'Supply'}
          onClose={() => { setForm(null); setParam('new', null); }}
          onSaved={(id) => {
            setForm(null);
            setSearchParams((prev) => {
              const next = new URLSearchParams(prev);
              next.delete('new');
              next.set('contract', id);
              return next;
            });
          }} />
      )}
    </div>
  );
}

function SettingsCard({ canManage }: { canManage: boolean }) {
  const { t } = useTranslation('contract');
  const queryClient = useQueryClient();
  const { data } = useContractSettings();
  const { data: accounts } = useLeafAccounts();
  const [accountId, setAccountId] = useState('');
  const [error, setError] = useState('');
  useEffect(() => { if (data?.retentionAccountId) setAccountId(data.retentionAccountId); }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${KTR_BASE}/settings`, { retentionAccountId: accountId }),
    onSuccess: () => { toast.success(t('settings.saved')); setError(''); queryClient.invalidateQueries({ queryKey: [KTR_KEY] }); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const options = accountOptions(accounts, ['LIABILITY']);
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('settings.title')}</CardTitle></CardHeader>
      <CardContent className="max-w-2xl space-y-4">
        <p className="text-sm text-muted-foreground">{t('settings.hint')}</p>
        <ComboboxField label={t('settings.retentionAccount')} value={accountId} options={options} onChange={setAccountId} disabled={!canManage}
          placeholder={t('settings.retentionAccountPlaceholder')} hint={t('settings.retentionAccountHint')} />
        <ul className="list-disc space-y-1 pl-5 text-xs text-muted-foreground">
          <li>{t('settings.notes.certificate')}</li>
          <li>{t('settings.notes.release')}</li>
          <li>{t('settings.notes.locked')}</li>
        </ul>
        {!canManage && <p className="text-xs text-muted-foreground">{t('settings.needsCap')}</p>}
        <FormError message={error} />
        {canManage && (
          <div className="flex justify-end">
            <Button onClick={() => save.mutate()} disabled={save.isPending || !accountId || accountId === data?.retentionAccountId}>
              {save.isPending ? t('common.saving') : t('common.save')}
            </Button>
          </div>
        )}
      </CardContent>
    </Card>
  );
}
