/**
 * Dokumen Terkendali (/documents): daftar dokumen dengan revisi berlaku, revisi yang sedang dikerjakan, dan tinjauan
 * berkala; ?document=<id> membuka detail, ?new=1 membuka form dokumen baru.
 * Hak akses: modul Dokumen Terkendali (lihat/ubah); pemeriksa yang ditugaskan cukup hak lihat untuk memutuskan; rilis &
 * usang butuh kapabilitas document.release.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus } from 'lucide-react';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { can } from '@/lib/permissions';
import { useSearchParams } from '@/lib/router';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { DataTable, DocumentLink, FilterBar, PageHeader, StatusBadge, listTableProps } from '@/components/shared';
import { ComboboxFilter } from '@/components/shared/combobox-filter';
import DocumentFormDialog from '@/components/document/DocumentFormDialog';
import DocumentDetailDialog from '@/components/document/DocumentDetailDialog';
import { DOC_BASE, DOC_CLASSES, DOC_FILTERS, DOC_KEY, REVISION_TONE, type DocumentDetail, type DocumentListResponse, type DocumentRow } from '@/components/document/common';

const FILTERS = ['status', 'docClass'] as const;
const CARDS = [
  { key: 'awaitingMe', status: 'AwaitingMe', tone: 'text-warning-text' },
  { key: 'inReview', status: 'InReview', tone: '' },
  { key: 'approved', status: 'Approved', tone: 'text-info-text' },
  { key: 'draft', status: 'Draft', tone: '' },
  { key: 'reviewDue', status: 'ReviewDue', tone: 'text-warning-text' },
  { key: 'released', status: 'Released', tone: 'text-success-text' },
] as const;

export default function Documents() {
  const { t } = useTranslation('document');
  const canEdit = can('document_control', 'edit');
  const list = useListState({ filters: FILTERS });
  const [searchParams, setSearchParams] = useSearchParams();
  const [editing, setEditing] = useState<DocumentDetail | null>(null);
  const openId = searchParams.get('document');
  const creating = searchParams.get('new') === '1';
  const query = useQuery({
    queryKey: [DOC_KEY, 'list', list.params],
    queryFn: async () => (await api.get<DocumentListResponse>(DOC_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const setParam = (key: string, value: string | null) => setSearchParams((prev) => {
    const next = new URLSearchParams(prev);
    if (value) next.set(key, value); else next.delete(key);
    return next;
  });
  const summary = query.data?.summary;

  const columns = useMemo<ColumnDef<DocumentRow>[]>(() => [
    {
      id: 'document', header: t('cols.document'),
      cell: ({ row }) => {
        const r = row.original;
        return (
          <div className="flex min-w-0 flex-col items-start">
            <DocumentLink onClick={() => setParam('document', r.id)}>{r.docNumber}</DocumentLink>
            <span className="text-sm">{r.title}</span>
            <span className="text-xs text-muted-foreground">{[t(`class.${r.docClass}`), r.department, r.ownerName].filter(Boolean).join(' · ')}</span>
          </div>
        );
      },
    },
    {
      id: 'released', header: t('cols.released'),
      cell: ({ row }) => {
        const r = row.original;
        return r.releasedRevision ? (
          <div className="text-sm">
            <span className="block font-mono font-medium">{t('revision.label', { rev: r.releasedRevision })}</span>
            <span className="block text-xs text-muted-foreground">{r.releasedEffectiveDate ? t('list.since', { date: formatDate(r.releasedEffectiveDate) }) : ''}</span>
          </div>
        ) : <span className="text-sm text-muted-foreground">{t('detail.unreleased')}</span>;
      },
    },
    {
      id: 'open', header: t('cols.inProgress'), meta: { hideBelow: 'sm' },
      cell: ({ row }) => {
        const r = row.original;
        if (!r.openStatus) return <span className="text-muted-foreground">—</span>;
        return (
          <div className="flex flex-col items-start gap-1 text-sm">
            <span className="flex items-center gap-1.5">
              <span className="font-mono">{t('revision.label', { rev: r.openRevision })}</span>
              <StatusBadge status={r.openStatus} label={t(`revStatus.${r.openStatus}`)} tone={REVISION_TONE[r.openStatus]} />
            </span>
            {r.awaitingMe && <span className="text-xs font-medium text-warning-text">{t('list.awaitingMe')}</span>}
          </div>
        );
      },
    },
    {
      id: 'review', header: t('cols.nextReview'), meta: { hideBelow: 'md' },
      cell: ({ row }) => (row.original.nextReviewDate ? (
        <span className={cn('text-sm', row.original.reviewDue && 'font-medium text-warning-text')}>
          {formatDate(row.original.nextReviewDate)}{row.original.reviewDue && <span className="block text-xs">{t('status.ReviewDue')}</span>}
        </span>
      ) : <span className="text-muted-foreground">—</span>),
    },
    {
      id: 'status', header: t('cols.status'), meta: { hideBelow: 'lg' },
      cell: ({ row }) => (row.original.status === 'Obsolete'
        ? <StatusBadge status="Obsolete" label={t('status.Obsolete')} tone="neutral" />
        : <StatusBadge status="Active" label={t('status.Active')} tone="success" />),
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
  ], [t]);

  return (
    <div className="space-y-4 pb-8">
      <PageHeader title={t('page.title')} description={t('page.description')} />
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
      </div>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('list.searchPlaceholder')}
        status={{ key: 'status', label: t('cols.status'), allLabel: t('list.allStatus'), options: DOC_FILTERS.map((v) => ({ value: v, label: t(`filter.${v}`) })) }}
        actions={canEdit ? <Button onClick={() => setParam('new', '1')}><Plus aria-hidden />{t('list.create')}</Button> : undefined}>
        <ComboboxFilter label={t('form.docClass')} allLabel={t('list.allClasses')} value={list.filters.docClass ?? ''}
          onChange={(v) => list.setFilter('docClass', v)} options={DOC_CLASSES.map((c) => ({ value: c, label: t(`class.${c}`) }))} />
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
        onRowClick={(r) => setParam('document', r.id)}
        empty={{ title: t('list.empty.title'), description: t('list.empty.description') }}
      />
      {openId && !editing && <DocumentDetailDialog id={openId} onEdit={(d) => setEditing(d)} onClose={() => setParam('document', null)} />}
      {(editing || creating) && (
        <DocumentFormDialog document={editing} onClose={() => { setEditing(null); setParam('new', null); }}
          onSaved={(id) => {
            setEditing(null);
            setSearchParams((prev) => {
              const next = new URLSearchParams(prev);
              next.delete('new');
              next.set('document', id);
              return next;
            });
          }} />
      )}
    </div>
  );
}
