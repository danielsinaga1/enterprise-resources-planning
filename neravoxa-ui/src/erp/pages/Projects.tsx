/**
 * Proyek (/projects); tab di ?tab= (list | settings). Daftar proyek dengan progres fisik, biaya vs anggaran, perkiraan
 * akhir, dan penagihan; ?new=1 membuka form proyek baru. Detail proyek di /projects/:id.
 * Pengaturan: kategori biaya bawaan per akun beban/aset saat baris jurnal ditandai ke proyek.
 * Hak akses: modul Proyek (lihat/ubah); status & penagihan termin butuh kapabilitas project.manage.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { can } from '@/lib/permissions';
import { useNavigate, useSearchParams } from '@/lib/router';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { DataTable, DocumentLink, Field, FilterBar, PageHeader, StatusBadge, listTableProps } from '@/components/shared';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { FormError } from '@/components/sales/dialog-parts-b';
import { accountOptions, useLeafAccounts } from '@/components/contract/common';
import ProjectFormDialog from '@/components/project/ProjectFormDialog';
import {
  CATEGORIES,
  PRJ_BASE,
  PRJ_KEY,
  PROJECT_FILTERS,
  STATUS_TONE,
  errorMessage,
  n,
  type Category,
  type CategoryRule,
  type ProjectListResponse,
  type ProjectRow,
} from '@/components/project/common';

const TABS = ['list', 'settings'] as const;
type Tab = (typeof TABS)[number];
const FILTERS = ['status'] as const;

const CARDS = [
  { key: 'active', status: 'Active', tone: 'text-success-text' },
  { key: 'planned', status: 'Planned', tone: '' },
  { key: 'late', status: 'Late', tone: 'text-danger-text' },
  { key: 'completed', status: 'Completed', tone: 'text-info-text' },
] as const;

export default function Projects() {
  const { t } = useTranslation('project');
  const [searchParams, setSearchParams] = useSearchParams();
  const rawTab = searchParams.get('tab') as Tab | null;
  const tab: Tab = rawTab && TABS.includes(rawTab) ? rawTab : 'list';
  const canEdit = can('project', 'edit');
  return (
    <Tabs value={tab} onValueChange={(v) => setSearchParams(v === 'list' ? {} : { tab: v })} activationMode="manual" className="pb-8">
      <PageHeader title={t('page.title')} description={t(`page.description.${tab}`)}>
        <TabsList variant="underline" aria-label={t('page.tabsLabel')}>
          {TABS.map((k) => <TabsTrigger key={k} value={k}>{t(`page.tabs.${k}`)}</TabsTrigger>)}
        </TabsList>
      </PageHeader>
      <TabsContent value="list" className="mt-0">{tab === 'list' && <ListTab canEdit={canEdit} />}</TabsContent>
      <TabsContent value="settings" className="mt-0">{tab === 'settings' && <CategoryRulesCard canEdit={canEdit} />}</TabsContent>
    </Tabs>
  );
}

function ListTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('project');
  const navigate = useNavigate();
  const list = useListState({ filters: FILTERS });
  const [searchParams, setSearchParams] = useSearchParams();
  const creating = searchParams.get('new') === '1';
  const query = useQuery({
    queryKey: [PRJ_KEY, 'list', list.params],
    queryFn: async () => (await api.get<ProjectListResponse>(PRJ_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const summary = query.data?.summary;
  const setNew = (on: boolean) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (on) next.set('new', '1'); else next.delete('new');
    return next;
  });
  const columns = useMemo<ColumnDef<ProjectRow>[]>(() => [
    {
      id: 'project', header: t('cols.project'),
      cell: ({ row }) => {
        const r = row.original;
        return (
          <div className="flex min-w-0 flex-col items-start">
            <DocumentLink onClick={() => navigate(`/projects/${r.id}`)}>{r.projectNumber}</DocumentLink>
            <span className="text-sm">{r.name}</span>
            <span className="text-xs text-muted-foreground">{[r.customerName, r.managerName].filter(Boolean).join(' · ') || '—'}</span>
          </div>
        );
      },
    },
    {
      id: 'period', header: t('cols.period'), meta: { hideBelow: 'lg' },
      cell: ({ row }) => (
        <div className="text-sm">
          <span className="block whitespace-nowrap">{formatDate(row.original.startDate)} – {formatDate(row.original.endDate)}</span>
          {row.original.late && <span className="block text-xs font-medium text-danger-text">{t('list.late')}</span>}
        </div>
      ),
    },
    {
      id: 'progress', header: t('cols.progress'), meta: { align: 'right', hideBelow: 'md' },
      cell: ({ row }) => (
        <div className="text-right text-sm">
          <span className="num block">{formatNumber(row.original.progressPct ?? 0, { maxDecimals: 1 })}%</span>
          <span className="num block text-xs text-muted-foreground">
            {t('list.costUsed', { pct: row.original.costPct != null ? formatNumber(row.original.costPct, { maxDecimals: 1 }) : '—' })}
          </span>
        </div>
      ),
    },
    {
      id: 'cost', header: t('cols.cost'), meta: { align: 'right', hideBelow: 'sm' },
      cell: ({ row }) => {
        const r = row.original;
        return (
          <div className="text-right text-sm">
            <span className={cn('num block', r.overBudget && 'font-medium text-danger-text')}>{formatRupiah(r.actualCost)}</span>
            <span className="num block text-xs text-muted-foreground">{t('list.ofBudget', { amount: formatRupiah(r.budgetCost, { compact: true }) })}</span>
            {r.forecastOverrun && (
              <span className="inline-flex items-center gap-1 text-xs font-medium text-danger-text">
                <AlertTriangle className="size-3" aria-hidden />{t('list.forecastOverrun', { amount: formatRupiah(n(r.eac) - n(r.budgetCost), { compact: true }) })}
              </span>
            )}
          </div>
        );
      },
    },
    {
      id: 'billing', header: t('cols.billing'), meta: { align: 'right', hideBelow: 'lg' },
      cell: ({ row }) => {
        const r = row.original;
        const oub = n(r.overUnderBilling);
        return (
          <div className="text-right text-sm">
            <span className="num block">{formatRupiah(r.billed)}</span>
            <span className="num block text-xs text-muted-foreground">{t('list.ofContract', { amount: formatRupiah(r.contractValue, { compact: true }) })}</span>
            {oub < -0.5 && <span className="block text-xs text-warning-text">{t('list.underBilled', { amount: formatRupiah(-oub, { compact: true }) })}</span>}
          </div>
        );
      },
    },
    {
      id: 'status', header: t('cols.status'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start gap-1">
          <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={STATUS_TONE[row.original.status]} />
          {row.original.late && <StatusBadge status="Late" label={t('status.Late')} tone="danger" />}
        </div>
      ),
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
  ], [t]);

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
          <span className="block text-xs text-muted-foreground">{t('list.cards.contractValue')}</span>
          <span className="num block truncate text-lg font-semibold" title={formatRupiah(summary?.contractValue ?? 0)}>{formatRupiah(summary?.contractValue ?? 0, { compact: true })}</span>
        </div>
        <div className="rounded-md border border-border p-3">
          <span className="block text-xs text-muted-foreground">{t('list.cards.underBilled')}</span>
          <span className={cn('num block truncate text-lg font-semibold', n(summary?.underBilled) > 0 && 'text-warning-text')} title={formatRupiah(summary?.underBilled ?? 0)}>
            {formatRupiah(summary?.underBilled ?? 0, { compact: true })}
          </span>
        </div>
      </div>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('list.searchPlaceholder')}
        status={{ key: 'status', label: t('cols.status'), allLabel: t('list.allStatus'), options: PROJECT_FILTERS.map((v) => ({ value: v, label: t(`filter.${v}`) })) }}
        actions={canEdit ? <Button onClick={() => setNew(true)}><Plus aria-hidden />{t('list.create')}</Button> : undefined} />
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
        onRowClick={(r) => navigate(`/projects/${r.id}`)}
        empty={{ title: t('list.empty.title'), description: t('list.empty.description') }}
      />
      {creating && <ProjectFormDialog project={null} onClose={() => setNew(false)} onSaved={(id) => navigate(`/projects/${id}?tab=plan`)} />}
    </div>
  );
}

function CategoryRulesCard({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('project');
  const queryClient = useQueryClient();
  const { data: rules } = useQuery({
    queryKey: [PRJ_KEY, 'category-rules'],
    queryFn: async () => (await api.get<CategoryRule[]>(`${PRJ_BASE}/category-rules`)).data,
  });
  const { data: accounts } = useLeafAccounts();
  const [accountId, setAccountId] = useState('');
  const [category, setCategory] = useState<Category>('Material');
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async ({ id, cat }: { id: string; cat: Category | null }) =>
      (await api.put<CategoryRule[]>(`${PRJ_BASE}/category-rules/${id}`, { category: cat })).data,
    onSuccess: (d) => {
      queryClient.setQueryData([PRJ_KEY, 'category-rules'], d);
      toast.success(t('settings.saved'));
      setAccountId('');
      setError('');
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const used = new Set((rules ?? []).map((r) => r.accountId));
  const options = accountOptions(accounts, ['EXPENSE', 'ASSET']).filter((o) => !used.has(o.value));
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('settings.title')}</CardTitle></CardHeader>
      <CardContent className="max-w-3xl space-y-4">
        <p className="text-sm text-muted-foreground">{t('settings.hint')}</p>
        {(rules ?? []).length === 0 ? <p className="text-sm text-muted-foreground">{t('settings.empty')}</p> : (
          <ul className="divide-y divide-border rounded-md border border-border">
            {(rules ?? []).map((r) => (
              <li key={r.accountId} className="flex flex-wrap items-center gap-2 px-3 py-2 text-sm">
                <span className="mr-auto min-w-0">{r.accountNumber} · {r.accountName}</span>
                <Field label={t('settings.categoryFor', { account: r.accountName })} hideLabel>
                  {(control) => (
                    <Select value={r.category} disabled={!canEdit || save.isPending} onValueChange={(v) => save.mutate({ id: r.accountId, cat: v as Category })}>
                      <SelectTrigger {...control} className="w-44"><SelectValue /></SelectTrigger>
                      <SelectContent>{CATEGORIES.map((c) => <SelectItem key={c} value={c}>{t(`category.${c}`)}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
                {canEdit && (
                  <Button variant="ghost" size="icon" className="max-sm:size-11" aria-label={t('settings.remove', { account: r.accountName })}
                    disabled={save.isPending} onClick={() => save.mutate({ id: r.accountId, cat: null })}><Trash2 aria-hidden /></Button>
                )}
              </li>
            ))}
          </ul>
        )}
        {canEdit && (
          <div className="grid min-w-0 grid-cols-1 items-end gap-3 sm:grid-cols-[minmax(0,1fr)_12rem_auto]">
            <ComboboxField label={t('settings.account')} value={accountId} options={options} onChange={setAccountId} placeholder={t('settings.accountPlaceholder')} />
            <Field label={t('tag.category')}>
              {(control) => (
                <Select value={category} onValueChange={(v) => setCategory(v as Category)}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{CATEGORIES.map((c) => <SelectItem key={c} value={c}>{t(`category.${c}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Button disabled={!accountId || save.isPending} onClick={() => save.mutate({ id: accountId, cat: category })}><Plus aria-hidden />{t('settings.add')}</Button>
          </div>
        )}
        <FormError message={error} />
      </CardContent>
    </Card>
  );
}
