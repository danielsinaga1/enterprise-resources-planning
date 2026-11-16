/** Hasil pemeriksaan: daftar dengan filter, detail nilai per parameter, tindak lanjut ketidaksesuaian, pembatalan. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Ban, CheckCircle2, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatDateTime } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { DISPOSITIONS, QC_BASE, RESULTS, RESULT_TONE, errorMessage, qty, specLabel, val, type Disposition, type InspectionDetail, type InspectionRow } from './common';

const FILTERS = ['stage', 'result', 'open', 'startDate', 'endDate'] as const;

export default function InspectionsTab({ canEdit, canCancel, openId, onOpen }: {
  canEdit: boolean;
  canCancel: boolean;
  openId: string | null;
  onOpen: (id: string | null) => void;
}) {
  const { t } = useTranslation('quality');
  const list = useListState({ filters: FILTERS });
  const query = useQuery({
    queryKey: ['quality', 'inspections', list.params],
    queryFn: async () => (await api.get<Paginated<InspectionRow>>(`${QC_BASE}/inspections`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });

  const columns = useMemo<ColumnDef<InspectionRow>[]>(
    () => [
      {
        id: 'number',
        header: t('inspections.cols.number'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.inspectionNumber}</DocumentLink>
            <span className="text-xs text-muted-foreground">{t(`stages.${row.original.stage}`)} · {row.original.referenceNumber ?? row.original.movementNumber}</span>
          </div>
        ),
      },
      { id: 'date', header: t('inspections.cols.date'), meta: { hideBelow: 'md', cellClassName: 'num whitespace-nowrap text-muted-foreground' },
        cell: ({ row }) => formatDate(row.original.inspectedAt) },
      {
        id: 'item',
        header: t('inspections.cols.item'),
        cell: ({ row }) => (
          <div className="min-w-0">
            <p className="truncate font-medium">{row.original.itemName}</p>
            <p className="truncate text-xs text-muted-foreground">{row.original.partyName ?? row.original.itemCode}{row.original.lotNumber ? ` · ${row.original.lotNumber}` : ''}</p>
          </div>
        ),
      },
      { id: 'qty', header: t('inspections.cols.quantity'), meta: { align: 'right', hideBelow: 'sm' },
        cell: ({ row }) => (
          <span className="num">{qty(row.original.quantity)} {row.original.unit}
            {Number(row.original.rejectedQty) > 0 && <span className="block text-xs text-danger-text">{t('inspections.rejected', { qty: qty(row.original.rejectedQty) })}</span>}
          </span>
        ) },
      {
        id: 'result',
        header: t('inspections.cols.result'),
        cell: ({ row }) => {
          const r = row.original;
          if (r.isCancelled) return <StatusBadge status="Cancelled" label={t('inspections.cancelled')} tone="neutral" />;
          return (
            <span className="inline-flex flex-wrap items-center gap-1.5">
              <StatusBadge status={r.result} label={t(`results.${r.result}`)} tone={RESULT_TONE[r.result]} />
              {r.disposition && <span className="text-xs text-muted-foreground">{t(`dispositions.${r.disposition}`)}</span>}
              {!r.disposition && r.result !== 'Passed' && <span className="text-xs text-warning-text">{t('inspections.needsAction')}</span>}
            </span>
          );
        },
      },
    ],
    [t, onOpen],
  );

  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('inspections.searchPlaceholder')}
        status={{ key: 'result', label: t('inspections.cols.result'), allLabel: t('inspections.allResults'), options: RESULTS.map((r) => ({ value: r, label: t(`results.${r}`) })) }}
        dateRange={{ label: t('inspections.dateRange') }}>
        <div className="w-44">
          <Select value={list.filters.stage || 'all'} onValueChange={(v) => list.setFilter('stage', v === 'all' ? '' : v)}>
            <SelectTrigger aria-label={t('inspections.stage')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value="all">{t('inspections.allStages')}</SelectItem>
              <SelectItem value="Receipt">{t('stages.Receipt')}</SelectItem>
              <SelectItem value="Production">{t('stages.Production')}</SelectItem>
            </SelectContent>
          </Select>
        </div>
        <label className="flex items-center gap-2 text-sm">
          <Switch checked={list.filters.open === 'true'} onCheckedChange={(v: boolean) => list.setFilter('open', v ? 'true' : '')} />
          {t('inspections.openOnly')}
        </label>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('inspections.tableLabel')}
        itemLabel={t('inspections.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)}
        rowClassName={(r) => (r.isCancelled ? 'text-muted-foreground line-through decoration-muted-foreground/40' : undefined)}
        empty={{ title: t('inspections.empty') }}
      />
      {openId && <InspectionDetailDialog id={openId} canEdit={canEdit} canCancel={canCancel} onClose={() => onOpen(null)} />}
    </div>
  );
}

export function InspectionDetailDialog({ id, canEdit, canCancel, onClose }: { id: string; canEdit: boolean; canCancel: boolean; onClose: () => void }) {
  const { t } = useTranslation('quality');
  const queryClient = useQueryClient();
  const key = ['quality', 'inspection', id];
  const { data: q, isLoading, error } = useQuery({ queryKey: key, queryFn: async () => (await api.get<InspectionDetail>(`${QC_BASE}/inspections/${id}`)).data });
  const [disposition, setDisposition] = useState<Disposition | ''>('');
  const [note, setNote] = useState('');
  const [confirmCancel, setConfirmCancel] = useState(false);
  const [formError, setFormError] = useState('');
  const applied = (d: InspectionDetail, message: string) => {
    toast.success(message);
    queryClient.setQueryData(key, d);
    queryClient.invalidateQueries({ queryKey: ['quality'] });
  };
  const saveDisposition = useMutation({
    mutationFn: async () => (await api.put<InspectionDetail>(`${QC_BASE}/inspections/${id}/disposition`, { disposition, note: note || null })).data,
    onSuccess: (d) => { applied(d, t('detail.dispositionSaved')); setFormError(''); },
    onError: (err) => setFormError(errorMessage(err, t('common.failed'))),
  });
  const cancel = useMutation({
    mutationFn: async (reason?: string) => (await api.post<InspectionDetail>(`${QC_BASE}/inspections/${id}/cancel`, { reason })).data,
    onSuccess: (d) => { applied(d, t('detail.cancelledToast', { number: d.inspectionNumber })); setConfirmCancel(false); },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmCancel(false); },
  });
  const needsAction = !!q && !q.isCancelled && q.result !== 'Passed';
  const dispositions = DISPOSITIONS.filter((d) => d !== 'ReturnToSupplier' || q?.stage === 'Receipt');

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">
            {q ? `${q.inspectionNumber} · ${q.itemName}` : t('common.loading')}
            {q && (q.isCancelled ? <StatusBadge status="Cancelled" label={t('inspections.cancelled')} tone="neutral" />
              : <StatusBadge status={q.result} label={t(`results.${q.result}`)} tone={RESULT_TONE[q.result]} />)}
          </DialogTitle>
          <DialogDescription>
            {q ? `${t(`stages.${q.stage}`)} · ${q.referenceNumber ?? q.movementNumber}${q.partyName ? ` · ${q.partyName}` : ''}` : ''}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
          {error && <FormError message={errorMessage(error, t('common.failed'))} />}
          {q && (
            <>
              {q.sourceCancelled && <FormError message={t('detail.sourceCancelled')} />}
              <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-4">
                <Info label={t('detail.inspectedAt')} value={`${formatDateTime(q.inspectedAt)}${q.inspectedByName ? ` · ${q.inspectedByName}` : ''}`} />
                <Info label={t('detail.quantity')} value={`${qty(q.quantity)} ${q.unit}${q.sampleQty != null ? ` · ${t('detail.sample', { qty: qty(q.sampleQty) })}` : ''}`} />
                <Info label={t('detail.accepted')} value={`${qty(q.acceptedQty)} ${q.unit}`} />
                <Info label={t('detail.rejectedLabel')} value={`${qty(q.rejectedQty)} ${q.unit}`} />
                {q.lotNumber && <Info label={t('detail.lot')} value={q.lotNumber} />}
                {q.warehouseName && <Info label={t('detail.warehouse')} value={q.warehouseName} />}
              </dl>
              <div className="overflow-x-auto rounded-md border border-border">
                <table className="w-full text-sm">
                  <thead className="bg-muted/50">
                    <tr>
                      <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('detail.param')}</th>
                      <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('detail.spec')}</th>
                      <th className="px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('detail.value')}</th>
                      <th className="w-10 px-2 py-1.5"><span className="sr-only">{t('detail.status')}</span></th>
                    </tr>
                  </thead>
                  <tbody>
                    {q.results.map((r) => (
                      <tr key={r.name} className="border-t border-border">
                        <td className="px-2 py-1.5">{r.name}</td>
                        <td className="px-2 py-1.5 text-muted-foreground">{r.kind === 'Numeric' ? specLabel(r) || '—' : t(`kinds.${r.kind}`)}</td>
                        <td className="num px-2 py-1.5 text-right">
                          {r.kind === 'Numeric' ? (r.valueNumeric != null ? `${val(r.valueNumeric)}${r.unit ? ` ${r.unit}` : ''}` : '—')
                            : r.kind === 'PassFail' ? (r.valuePass == null ? '—' : t(r.valuePass ? 'inspect.pass' : 'inspect.fail'))
                              : (r.valueText ?? '—')}
                        </td>
                        <td className="px-2 py-1.5">
                          {r.passed === true && <CheckCircle2 className="size-4 text-success-text" aria-label={t('inspect.inSpec')} />}
                          {r.passed === false && <XCircle className="size-4 text-danger-text" aria-label={t('inspect.outOfSpec')} />}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              {q.notes && <p className="text-sm"><span className="text-muted-foreground">{t('common.notes')}:</span> {q.notes}</p>}
              {q.isCancelled && q.cancelReason && <p className="text-sm"><span className="text-muted-foreground">{t('detail.cancelReason')}:</span> {q.cancelReason}</p>}
              {q.disposition && (
                <p className="text-sm"><span className="text-muted-foreground">{t('detail.disposition')}:</span> {t(`dispositions.${q.disposition}`)}
                  {q.dispositionNote ? ` — ${q.dispositionNote}` : ''}</p>
              )}
              {needsAction && canEdit && (
                <section className="space-y-2 rounded-md border border-border p-3">
                  <h3 className="text-sm font-medium">{t(q.disposition ? 'detail.changeDisposition' : 'detail.setDisposition')}</h3>
                  <div className="grid gap-3 sm:grid-cols-3">
                    <Field label={t('detail.disposition')}>
                      {(control) => (
                        <Select value={disposition} onValueChange={(v) => setDisposition(v as Disposition)}>
                          <SelectTrigger {...control}><SelectValue placeholder={t('detail.dispositionPlaceholder')} /></SelectTrigger>
                          <SelectContent>{dispositions.map((d) => <SelectItem key={d} value={d}>{t(`dispositions.${d}`)}</SelectItem>)}</SelectContent>
                        </Select>
                      )}
                    </Field>
                    <Field label={t('detail.dispositionNote')} className="sm:col-span-2"><Input value={note} onChange={(e) => setNote(e.target.value)} /></Field>
                  </div>
                  <p className="text-xs text-muted-foreground">{t('detail.dispositionHint')}</p>
                  <FormError message={formError} />
                  <div className="flex justify-end">
                    <Button size="sm" disabled={!disposition || saveDisposition.isPending} onClick={() => saveDisposition.mutate()}>{t('detail.saveDisposition')}</Button>
                  </div>
                </section>
              )}
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          {q && !q.isCancelled && canCancel && (
            <Button variant="outline" className="mr-auto" onClick={() => setConfirmCancel(true)}><Ban aria-hidden />{t('detail.cancel')}</Button>
          )}
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmCancel} onOpenChange={setConfirmCancel} tone="danger"
          title={t('detail.cancelConfirm.title', { number: q?.inspectionNumber ?? '' })} description={t('detail.cancelConfirm.description')}
          confirmLabel={t('detail.cancel')} requireReason={{ label: t('detail.cancelReason'), minLength: 3 }} loading={cancel.isPending}
          onConfirm={(reason) => { cancel.mutate(reason); }} />
      </DialogContent>
    </Dialog>
  );
}

function Info({ label, value }: { label: string; value: string }) {
  return (
    <div className="min-w-0">
      <dt className="text-xs text-muted-foreground">{label}</dt>
      <dd className="truncate">{value}</dd>
    </div>
  );
}
