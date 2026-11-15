/**
 * Daftar dokumen pabean (pemasukan & pengeluaran), detail baris barang dari dokumen barang tertaut, catat/ubah/batal.
 */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { ArrowDownToLine, ArrowUpFromLine, Eye, Pencil, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { useTableDensity } from '@/hooks/useTableDensity';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import {
  ConfirmDialog,
  DataTable,
  DocumentLink,
  FilterBar,
  RowActions,
  StatusBadge,
  listTableProps,
  type Paginated,
} from '@/components/shared';
import { OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import DocumentDialog from './DocumentDialog';
import { KB_BASE, amount, errorMessage, money, num, qty, type Direction, type KbDocumentDetail, type KbDocumentRow } from './common';

const FILTER_KEYS = ['direction', 'status', 'startDate', 'endDate'] as const;

export default function DocumentsTab({ canEdit, canCancel }: { canEdit: boolean; canCancel: boolean }) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const list = useListState({ filters: FILTER_KEYS });
  const [density, setDensity] = useTableDensity();
  const [editor, setEditor] = useState<{ direction: Direction; doc: KbDocumentDetail | null } | null>(null);
  const [detailId, setDetailId] = useState<string | null>(null);
  const [cancelTarget, setCancelTarget] = useState<KbDocumentRow | null>(null);

  const query = useQuery({
    queryKey: ['bonded', 'documents', list.params],
    queryFn: async () => (await api.get<Paginated<KbDocumentRow>>(`${KB_BASE}/documents`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const cancel = useMutation({
    mutationFn: ({ id, reason }: { id: string; reason?: string }) => api.post(`${KB_BASE}/documents/${id}/cancel`, { reason }),
    onSuccess: () => {
      toast.success(t('documents.cancelDialog.done'));
      queryClient.invalidateQueries({ queryKey: ['bonded'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const openEdit = async (id: string) => {
    try {
      const d = (await api.get<KbDocumentDetail>(`${KB_BASE}/documents/${id}`)).data;
      setEditor({ direction: d.direction, doc: d });
    } catch (err) {
      toast.error(errorMessage(err, t('common.failed')));
    }
  };

  const columns = useMemo<ColumnDef<KbDocumentRow>[]>(
    () => [
      {
        id: 'registration',
        header: t('documents.columns.registration'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => setDetailId(row.original.id)}>
              {row.original.docTypeCode} · <span className="num">{row.original.registrationNumber}</span>
            </DocumentLink>
            <span className="max-w-56 truncate text-xs text-muted-foreground">{row.original.partyName ?? '—'}</span>
          </div>
        ),
      },
      { id: 'date', header: t('documents.columns.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.registrationDate) },
      {
        id: 'direction',
        header: t('documents.columns.direction'),
        meta: { hideBelow: 'sm' },
        cell: ({ row }) => (
          <StatusBadge status={row.original.direction} label={t(`direction.${row.original.direction}`)}
            tone={row.original.direction === 'In' ? 'info' : 'primary'} />
        ),
      },
      { id: 'sources', header: t('documents.columns.sources'), meta: { hideBelow: 'lg' },
        cell: ({ row }) => <span className="block max-w-56 truncate text-sm" title={row.original.sourceNumbers ?? ''}>{row.original.sourceNumbers ?? '—'}</span> },
      { id: 'value', header: t('documents.columns.value'), meta: { align: 'right', hideBelow: 'md' },
        cell: ({ row }) => (
          <span className="num">
            {row.original.customsValue != null ? amount(row.original.customsValue, row.original.currency) : money(row.original.valueIdr)}
          </span>
        ) },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => (
          <StatusBadge status={row.original.status} label={t(`status.${row.original.status}`)} tone={row.original.status === 'Active' ? 'success' : 'danger'} />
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
              label={r.registrationNumber}
              actions={[
                { label: t('documents.actions.view'), icon: Eye, onSelect: () => setDetailId(r.id) },
                { label: t('documents.actions.edit'), icon: Pencil, hidden: !canEdit || r.status !== 'Active', onSelect: () => openEdit(r.id) },
                { label: t('documents.actions.cancel'), icon: XCircle, tone: 'danger', hidden: !canCancel || r.status !== 'Active',
                  onSelect: () => setCancelTarget(r) },
              ]}
            />
          );
        },
      },
    ],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [t, canEdit, canCancel],
  );

  return (
    <div className="space-y-3">
      <FilterBar
        list={list}
        searchLabel={t('common.search')}
        searchPlaceholder={t('documents.searchPlaceholder')}
        status={{ key: 'direction', label: t('documents.columns.direction'), allLabel: t('documents.allDirections'),
          options: [{ value: 'In', label: t('direction.In') }, { value: 'Out', label: t('direction.Out') }] }}
        dateRange={{ label: t('documents.dateRange') }}
        actions={canEdit ? (
          <div className="flex flex-wrap gap-2">
            <Button variant="outline" onClick={() => setEditor({ direction: 'In', doc: null })}><ArrowDownToLine aria-hidden />{t('documents.createIn')}</Button>
            <Button variant="outline" onClick={() => setEditor({ direction: 'Out', doc: null })}><ArrowUpFromLine aria-hidden />{t('documents.createOut')}</Button>
          </div>
        ) : undefined}
      />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('documents.tableLabel')}
        itemLabel={t('documents.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setDetailId(r.id)}
        rowClassName={(r) => (r.status === 'Cancelled' ? 'text-muted-foreground' : undefined)}
        density={density}
        onDensityChange={setDensity}
        empty={{ title: t('documents.empty.title'), description: t('documents.empty.description') }}
      />

      {editor && <DocumentDialog direction={editor.direction} doc={editor.doc} onClose={() => setEditor(null)} />}
      {detailId && (
        <DetailDialog id={detailId} canEdit={canEdit} onClose={() => setDetailId(null)}
          onEdit={(d) => { setDetailId(null); setEditor({ direction: d.direction, doc: d }); }} />
      )}
      <ConfirmDialog
        open={cancelTarget !== null}
        onOpenChange={(o) => !o && setCancelTarget(null)}
        title={t('documents.cancelDialog.title')}
        description={t('documents.cancelDialog.description', { code: cancelTarget?.docTypeCode ?? '', number: cancelTarget?.registrationNumber ?? '' })}
        confirmLabel={t('documents.cancelDialog.confirm')}
        tone="danger"
        requireReason
        loading={cancel.isPending}
        onConfirm={async (reason) => {
          if (!cancelTarget) return;
          await cancel.mutateAsync({ id: cancelTarget.id, reason });
          setCancelTarget(null);
        }}
      />
    </div>
  );
}

function DetailDialog({ id, canEdit, onClose, onEdit }: {
  id: string; canEdit: boolean; onClose: () => void; onEdit: (d: KbDocumentDetail) => void;
}) {
  const { t } = useTranslation('bonded');
  const { data } = useQuery({
    queryKey: ['bonded', 'document', id],
    queryFn: async () => (await api.get<KbDocumentDetail>(`${KB_BASE}/documents/${id}`)).data,
  });
  const meta: Array<[string, string]> = data ? [
    [t('documents.form.registrationNumber'), data.registrationNumber],
    [t('documents.form.registrationDate'), formatDate(data.registrationDate)],
    [t('documents.form.ajuNumber'), data.ajuNumber ?? '—'],
    [t(`documents.form.party.${data.direction}`), data.partyName ?? '—'],
    [t(`documents.form.country.${data.direction}`), data.countryCode ?? '—'],
    [t(`documents.form.value.${data.direction}`), data.customsValue != null ? amount(data.customsValue, data.currency) : '—'],
  ] : [];
  const totalIdr = (data?.lines ?? []).reduce((s, l) => s + num(l.valueIdr), 0);

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{data ? `${data.docTypeCode} · ${data.registrationNumber}` : '…'}</DialogTitle>
          <DialogDescription>{data ? `${data.docTypeName} · ${t(`status.${data.status}`)}` : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {data?.status === 'Cancelled' && data.cancelReason && (
            <p className="text-sm text-danger-text">{t('documents.cancelledReason', { reason: data.cancelReason })}</p>
          )}
          <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-2">
            {meta.map(([k, v]) => (
              <div key={k} className="flex justify-between gap-3 border-b border-border py-1">
                <dt className="text-muted-foreground">{k}</dt>
                <dd className="text-right font-medium">{v}</dd>
              </div>
            ))}
          </dl>
          <div>
            <p className="mb-1.5 text-sm font-medium">{t('documents.detail.sources')}</p>
            <div className="flex flex-wrap gap-1.5">
              {(data?.sources ?? []).map((s) => (
                <span key={`${s.sourceType}:${s.sourceId}`} className="rounded-sm bg-muted px-2 py-0.5 text-xs">
                  {t(`sourceTypes.${s.sourceType}`)} {s.sourceNumber}{s.sourceStatus === 'Cancelled' ? ` (${t('status.Cancelled')})` : ''}
                </span>
              ))}
            </div>
          </div>
          <div>
            <p className="mb-1.5 text-sm font-medium">{t('documents.detail.lines')}</p>
            <div className="overflow-x-auto rounded-md border border-border">
              <table className="w-full text-sm">
                <thead className="bg-muted/50 text-xs text-muted-foreground">
                  <tr>
                    <th className="px-2 py-1.5 text-left">{t('reports.cols.item')}</th>
                    <th className="px-2 py-1.5 text-left">{t('reports.cols.source')}</th>
                    <th className="px-2 py-1.5 text-right">{t('reports.cols.qty')}</th>
                    <th className="px-2 py-1.5 text-right">{t('reports.cols.value')}</th>
                  </tr>
                </thead>
                <tbody>
                  {(data?.lines ?? []).map((l) => (
                    <tr key={l.movementId} className="border-t border-border">
                      <td className="px-2 py-1.5">
                        {l.itemName}
                        <span className="block text-xs text-muted-foreground">
                          {l.itemCode}{l.hsCode ? ` · HS ${l.hsCode}` : ''}{l.kbCategory ? ` · ${t(`categories.${l.kbCategory}`)}` : ` · ${t('documents.detail.noCategory')}`}
                        </span>
                      </td>
                      <td className="px-2 py-1.5 text-xs">{l.sourceNumber}<span className="block text-muted-foreground">{formatDate(l.date)} · {l.warehouseName ?? '—'}</span></td>
                      <td className="num px-2 py-1.5 text-right">{qty(l.quantity)} {l.unit}</td>
                      <td className="num px-2 py-1.5 text-right">{amount(l.value, l.currency)}</td>
                    </tr>
                  ))}
                  {data && data.lines.length === 0 && (
                    <tr><td colSpan={4} className="px-2 py-4 text-center text-muted-foreground">{t('documents.detail.noLines')}</td></tr>
                  )}
                  {data && data.lines.length > 0 && (
                    <tr className="border-t border-border bg-muted/40 font-semibold">
                      <td className="px-2 py-1.5" colSpan={3}>{t('documents.detail.totalIdr')}</td>
                      <td className="num px-2 py-1.5 text-right">{money(totalIdr)}</td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          </div>
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
          {canEdit && data?.status === 'Active' && <Button onClick={() => onEdit(data)}><Pencil aria-hidden />{t('documents.actions.edit')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
