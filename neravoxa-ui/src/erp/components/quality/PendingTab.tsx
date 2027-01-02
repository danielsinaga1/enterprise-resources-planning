/** Antrian pemeriksaan: penerimaan STT & hasil produksi (sejak tanggal mulai) untuk item yang punya rencana aktif. */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { Input } from '@/components/ui/input';
import { DataTable, DocumentLink } from '@/components/shared';
import InspectionDialog from './InspectionDialog';
import { QC_BASE, STAGES, qty, type PendingMovement, type Stage } from './common';

interface PendingResult {
  data: PendingMovement[];
  counts: { Receipt: number; Production: number };
  enabled: boolean;
}

export default function PendingTab({ canEdit, onInspected }: { canEdit: boolean; onInspected: (id: string) => void }) {
  const { t } = useTranslation('quality');
  const [stage, setStage] = useState<Stage>('Receipt');
  const [searchInput, setSearchInput] = useState('');
  const [search, setSearch] = useState('');
  const [openId, setOpenId] = useState<string | null>(null);
  useEffect(() => {
    const timer = window.setTimeout(() => setSearch(searchInput.trim()), 300);
    return () => window.clearTimeout(timer);
  }, [searchInput]);
  const params = { stage, search: search || undefined };
  const query = useQuery({
    queryKey: ['quality', 'pending', params],
    queryFn: async () => (await api.get<PendingResult>(`${QC_BASE}/pending`, { params })).data,
    placeholderData: keepPreviousData,
  });
  const counts = query.data?.counts;

  const columns = useMemo<ColumnDef<PendingMovement>[]>(
    () => [
      {
        id: 'source',
        header: t('pending.cols.source'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            {canEdit ? <DocumentLink onClick={() => setOpenId(row.original.id)}>{row.original.referenceNumber ?? row.original.movementNumber}</DocumentLink>
              : <span className="font-medium">{row.original.referenceNumber ?? row.original.movementNumber}</span>}
            <span className="truncate text-xs text-muted-foreground">{row.original.partyName ?? row.original.movementNumber}</span>
          </div>
        ),
      },
      { id: 'date', header: t('pending.cols.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.date) },
      {
        id: 'item',
        header: t('pending.cols.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.itemName}</p>
            <p className="text-xs text-muted-foreground">{row.original.itemCode}{row.original.warehouseName ? ` · ${row.original.warehouseName}` : ''}</p>
          </div>
        ),
      },
      { id: 'qty', header: t('pending.cols.quantity'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{qty(row.original.quantity)} {row.original.unit}</span> },
    ],
    [t, canEdit],
  );

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-3">
        <div className="flex gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('pending.stageLabel')}>
          {STAGES.map((s) => (
            <button key={s} type="button" aria-pressed={stage === s} onClick={() => setStage(s)}
              className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors',
                stage === s ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
              {t(`stages.${s}`)}{counts && <span className="ml-1.5 text-xs opacity-80">({counts[s]})</span>}
            </button>
          ))}
        </div>
        <Input className="w-64" value={searchInput} onChange={(e) => setSearchInput(e.target.value)} placeholder={t('pending.searchPlaceholder')}
          aria-label={t('common.search')} />
      </div>
      <p className="text-sm text-muted-foreground">{t(`pending.hint.${stage}`)}</p>
      <DataTable
        label={t('pending.tableLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setOpenId(r.id) : undefined}
        pageSize={50}
        empty={{
          title: query.data && !query.data.enabled ? t('pending.disabled') : t('pending.empty.title'),
          description: query.data && !query.data.enabled ? undefined : t('pending.empty.description'),
        }}
      />
      {openId && <InspectionDialog movementId={openId} onClose={() => setOpenId(null)} onDone={(d) => { setOpenId(null); onInspected(d.id); }} />}
    </div>
  );
}
