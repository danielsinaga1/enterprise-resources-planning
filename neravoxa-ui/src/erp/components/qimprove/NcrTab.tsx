/** NCR & MRB: daftar ketidaksesuaian, buat dari pemeriksaan QC atau manual, rekomendasi MRB, keputusan, tindakan perbaikan, tutup. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatDateTime, formatNumber } from '@/lib/format';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions } from '../toll/common';
import {
  DISPOSITIONS, NCR_STATUSES, NCR_TONE, QI_BASE, SEVERITIES, SEVERITY_TONE, errorMessage,
  type Disposition, type Ncr, type NcrCandidate, type NcrDetail,
} from './common';

const FILTERS = ['status'] as const;
type Stats = { open: number; review: number; dispositioned: number; critical: number; overdue: number };

export default function NcrTab({ canEdit, openId, onOpen }: { canEdit: boolean; openId: string | null; onOpen: (id: string | null) => void }) {
  const { t } = useTranslation('qimprove');
  const list = useListState({ filters: FILTERS });
  const [creating, setCreating] = useState(false);
  const query = useQuery({
    queryKey: ['qimprove', 'ncr', list.params],
    queryFn: async () => (await api.get<Paginated<Ncr> & { stats: Stats }>(`${QI_BASE}/ncr`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const stats = query.data?.stats;
  const columns = useMemo<ColumnDef<Ncr>[]>(() => [
    {
      id: 'number', header: t('ncr.cols.number'),
      cell: ({ row }) => <div className="flex flex-col items-start"><DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.ncrNumber}</DocumentLink>
        <span className="text-xs text-muted-foreground">{formatDate(row.original.date)} · {t(`source.${row.original.source}`)}</span></div>,
    },
    { id: 'item', header: t('ncr.cols.item'), cell: ({ row }) => <div className="min-w-0"><p className="truncate">{row.original.itemName}</p>
      <p className="truncate text-xs text-muted-foreground">{row.original.defect}</p></div> },
    { id: 'party', header: t('ncr.cols.party'), meta: { hideBelow: 'md' }, cell: ({ row }) => row.original.partyName ?? '—' },
    { id: 'qty', header: t('ncr.cols.qty'), meta: { align: 'right', hideBelow: 'sm' },
      cell: ({ row }) => <span className="num">{formatNumber(row.original.quantity, { maxDecimals: 3 })} {row.original.unit}</span> },
    { id: 'severity', header: t('ncr.cols.severity'), meta: { hideBelow: 'sm' },
      cell: ({ row }) => <StatusBadge status={row.original.severity} label={t(`severity.${row.original.severity}`)} tone={SEVERITY_TONE[row.original.severity]} /> },
    {
      id: 'status', header: t('ncr.cols.status'),
      cell: ({ row }) => <div className="flex flex-col items-start gap-0.5"><StatusBadge status={row.original.status} label={t(`ncrStatus.${row.original.status}`)}
        tone={NCR_TONE[row.original.status]} />{row.original.isOverdue && <span className="text-xs text-danger-text">{t('ncr.overdue')}</span>}</div>,
    },
  ], [t, onOpen]);
  return (
    <div className="space-y-3">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('ncr.hint')}</p>
      {stats && (
        <p className="text-sm">{t('ncr.stats', stats)}
          {stats.critical > 0 && <span className="ml-1 font-medium text-danger-text">{t('ncr.critical', { count: stats.critical })}</span>}
          {stats.overdue > 0 && <span className="ml-1 font-medium text-danger-text">{t('ncr.overdueCount', { count: stats.overdue })}</span>}
        </p>
      )}
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('ncr.searchPlaceholder')}
        status={{ key: 'status', label: t('ncr.cols.status'), allLabel: t('ncr.allStatuses'),
          options: [{ value: 'open', label: t('ncr.openOnly') }, ...NCR_STATUSES.map((s) => ({ value: s, label: t(`ncrStatus.${s}`) }))] }}
        actions={canEdit ? <Button onClick={() => setCreating(true)}><Plus aria-hidden />{t('ncr.create')}</Button> : undefined} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('ncr.tableLabel')} itemLabel={t('ncr.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)} empty={{ title: t('ncr.empty.title'), description: t('ncr.empty.description') }} />
      {creating && <CreateNcrDialog onClose={() => setCreating(false)} onCreated={(id) => { setCreating(false); onOpen(id); }} />}
      {openId && <NcrDialog key={openId} id={openId} canEdit={canEdit} onClose={() => onOpen(null)} />}
    </div>
  );
}

function CreateNcrDialog({ onClose, onCreated }: { onClose: () => void; onCreated: (id: string) => void }) {
  const { t } = useTranslation('qimprove');
  const queryClient = useQueryClient();
  const { data: candidates } = useQuery({
    queryKey: ['qimprove', 'ncr-candidates'],
    queryFn: async () => (await api.get<NcrCandidate[]>(`${QI_BASE}/ncr/candidates`)).data,
  });
  const { data: items } = useInventoryItemOptions();
  const [f, setF] = useState({ mode: 'inspection' as 'inspection' | 'manual', inspectionId: '', source: 'Customer', itemId: '', partyId: '', quantity: '',
    defect: '', description: '', severity: 'Major', date: '' });
  const party = usePartyPicker({ selectedId: f.partyId || null, activeOnly: true, enabled: f.mode === 'manual' });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async () => (await api.post<NcrDetail>(`${QI_BASE}/ncr`, f.mode === 'inspection'
      ? { inspectionId: f.inspectionId, defect: f.defect, description: f.description || null, severity: f.severity, quantity: f.quantity ? Number(f.quantity) : null }
      : { source: f.source, itemId: f.itemId, partyId: f.partyId || null, quantity: Number(f.quantity), defect: f.defect, description: f.description || null,
        severity: f.severity, date: f.date || null })).data,
    onSuccess: (d) => { toast.success(t('ncr.created', { number: d.ncrNumber })); queryClient.invalidateQueries({ queryKey: ['qimprove'] }); onCreated(d.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const picked = candidates?.find((c) => c.id === f.inspectionId);
  const ok = f.defect.trim() && (f.mode === 'inspection' ? !!f.inspectionId : !!f.itemId && Number(f.quantity) > 0);
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('ncr.create')}</DialogTitle>
          <DialogDescription>{t('ncr.createDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="flex gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('ncr.mode')}>
            {(['inspection', 'manual'] as const).map((m) => (
              <button key={m} type="button" aria-pressed={f.mode === m} onClick={() => setF({ ...f, mode: m })}
                className={cn('flex-1 rounded-sm px-3 py-1.5 text-sm', f.mode === m ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
                {t(`ncr.modes.${m}`)}
              </button>
            ))}
          </div>
          {f.mode === 'inspection' ? (
            <>
              <ComboboxField label={t('ncr.inspection')} required value={f.inspectionId} onChange={(v) => setF({ ...f, inspectionId: v })}
                options={(candidates ?? []).map((c) => ({ value: c.id, label: `${c.inspectionNumber} · ${c.itemName} · ${t('ncr.rejected', {
                  qty: formatNumber(c.rejectedQty, { maxDecimals: 3 }), unit: c.unit })}` }))} placeholder={t('ncr.inspectionPlaceholder')}
                hint={(candidates?.length ?? 1) === 0 ? t('ncr.noCandidates') : undefined} />
              {picked && <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('ncr.candidateInfo', { date: formatDateTime(picked.inspectedAt),
                warehouse: picked.warehouseName ?? '—', notes: picked.notes ?? '—' })}</p>}
            </>
          ) : (
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <Field label={t('ncr.source')} required>
                {(control) => (
                  <Select value={f.source} onValueChange={(v) => setF({ ...f, source: v })}>
                    <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                    <SelectContent>{(['Customer', 'Internal'] as const).map((s) => <SelectItem key={s} value={s}>{t(`source.${s}`)}</SelectItem>)}</SelectContent>
                  </Select>
                )}
              </Field>
              <Field label={t('ncr.date')}><DateInput value={f.date} onChange={(v) => setF({ ...f, date: v })} /></Field>
              <ComboboxField label={t('ncr.cols.item')} required value={f.itemId} onChange={(v) => setF({ ...f, itemId: v })}
                options={(items ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('ncr.itemPlaceholder')} />
              <ComboboxField label={t('ncr.cols.party')} {...party.pickerProps} value={f.partyId} onChange={(v) => setF({ ...f, partyId: v })}
                placeholder={t('ncr.partyPlaceholder')} />
            </div>
          )}
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('ncr.cols.qty')} required={f.mode === 'manual'} hint={f.mode === 'inspection' ? t('ncr.qtyHint') : undefined}>
              <NumberInput min={0} step="any" value={f.quantity} onChange={(e) => setF({ ...f, quantity: e.target.value })} />
            </Field>
            <Field label={t('ncr.cols.severity')} required>
              {(control) => (
                <Select value={f.severity} onValueChange={(v) => setF({ ...f, severity: v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{SEVERITIES.map((s) => <SelectItem key={s} value={s}>{t(`severity.${s}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <Field label={t('ncr.defect')} required><Input value={f.defect} onChange={(e) => setF({ ...f, defect: e.target.value })} /></Field>
          <Field label={t('ncr.description')}><Textarea rows={3} value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!ok || save.isPending}>{t('ncr.createConfirm')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function NcrDialog({ id, canEdit, onClose }: { id: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('qimprove');
  const queryClient = useQueryClient();
  const key = ['qimprove', 'ncr-detail', id];
  const { data: n } = useQuery({ queryKey: key, queryFn: async () => (await api.get<NcrDetail>(`${QI_BASE}/ncr/${id}`)).data });
  const [review, setReview] = useState({ recommendation: '' as Disposition | '', comment: '' });
  const [decision, setDecision] = useState({ disposition: '' as Disposition | '', note: '' });
  const [capa, setCapa] = useState<Record<string, string> | null>(null);
  const [cancelReason, setCancelReason] = useState('');
  const [error, setError] = useState('');
  const act = useMutation({
    mutationFn: async ({ method, path, body, done }: { method: 'post' | 'put'; path: string; body?: unknown; done: string }) =>
      ({ data: (await api[method]<NcrDetail>(`${QI_BASE}/ncr/${id}${path}`, body ?? {})).data, done }),
    onSuccess: ({ data, done }) => {
      queryClient.setQueryData(key, data);
      queryClient.invalidateQueries({ queryKey: ['qimprove'], predicate: (q) => q.queryKey[1] !== 'ncr-detail' });
      setError('');
      toast.success(done);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const open = n && (n.status === 'Open' || n.status === 'Review');
  const active = n && n.status !== 'Closed' && n.status !== 'Cancelled';
  const c = capa ?? (n ? { rootCause: n.rootCause ?? '', correctiveAction: n.correctiveAction ?? '', preventiveAction: n.preventiveAction ?? '',
    actionOwner: n.actionOwner ?? '', actionDue: n.actionDue ?? '' } : null);
  return (
    <Dialog open onOpenChange={(o) => !o && !act.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">
            {n ? <><span>{n.ncrNumber} · {n.itemName}</span><StatusBadge status={n.status} label={t(`ncrStatus.${n.status}`)} tone={NCR_TONE[n.status]} />
              <StatusBadge status={n.severity} label={t(`severity.${n.severity}`)} tone={SEVERITY_TONE[n.severity]} /></> : t('common.loading')}
          </DialogTitle>
          <DialogDescription>{n ? `${n.defect} · ${formatNumber(n.quantity, { maxDecimals: 3 })} ${n.unit}${n.partyName ? ` · ${n.partyName}` : ''}` : ' '}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {n && (
            <>
              <dl className="grid grid-cols-1 gap-x-6 gap-y-2 text-sm sm:grid-cols-3">
                <div><dt className="text-xs text-muted-foreground">{t('ncr.source')}</dt><dd>{t(`source.${n.source}`)}{n.inspectionNumber ? ` · ${n.inspectionNumber}` : ''}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('ncr.date')}</dt><dd>{formatDate(n.date)} · {n.createdByName ?? '—'}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('ncr.warehouse')}</dt><dd>{n.warehouseName ?? '—'}</dd></div>
              </dl>
              {n.description && <p className="whitespace-pre-line text-sm">{n.description}</p>}
              <section aria-label={t('ncr.mrb')} className="space-y-2">
                <p className="text-sm font-medium">{t('ncr.mrb')}</p>
                {n.reviews.length === 0 ? <p className="text-sm text-muted-foreground">{t('ncr.noReviews')}</p> : (
                  <ul className="space-y-1 text-sm">
                    {n.reviews.map((r) => (
                      <li key={r.id}><span className="font-medium">{r.reviewerName ?? '—'}</span>: {t(`disposition.${r.recommendation}`)}
                        {r.comment && <span className="text-muted-foreground"> — {r.comment}</span>}</li>
                    ))}
                  </ul>
                )}
                {canEdit && open && (
                  <div className="grid grid-cols-1 gap-2 sm:grid-cols-[14rem_1fr_auto] sm:items-end">
                    <Field label={t('ncr.recommendation')}>
                      {(control) => (
                        <Select value={review.recommendation} onValueChange={(v) => setReview({ ...review, recommendation: v as Disposition })}>
                          <SelectTrigger {...control}><SelectValue placeholder={t('ncr.pickDisposition')} /></SelectTrigger>
                          <SelectContent>{DISPOSITIONS.map((d) => <SelectItem key={d} value={d}>{t(`disposition.${d}`)}</SelectItem>)}</SelectContent>
                        </Select>
                      )}
                    </Field>
                    <Field label={t('ncr.comment')}><Input value={review.comment} onChange={(e) => setReview({ ...review, comment: e.target.value })} /></Field>
                    <Button variant="outline" disabled={!review.recommendation || act.isPending}
                      onClick={() => act.mutate({ method: 'post', path: '/reviews', body: review, done: t('ncr.reviewed') })}>{t('ncr.addReview')}</Button>
                  </div>
                )}
              </section>
              <section aria-label={t('ncr.decision')} className="space-y-2 rounded-md border border-border p-3">
                <p className="text-sm font-medium">{t('ncr.decision')}</p>
                {n.disposition ? (
                  <p className="text-sm">{t(`disposition.${n.disposition}`)} · {n.decidedByName ?? '—'} · {formatDateTime(n.decidedAt)}
                    {n.dispositionNote && <span className="block text-muted-foreground">{n.dispositionNote}</span>}</p>
                ) : canEdit && open ? (
                  <div className="grid grid-cols-1 gap-2 sm:grid-cols-[14rem_1fr_auto] sm:items-end">
                    <Field label={t('ncr.disposition')}>
                      {(control) => (
                        <Select value={decision.disposition} onValueChange={(v) => setDecision({ ...decision, disposition: v as Disposition })}>
                          <SelectTrigger {...control}><SelectValue placeholder={t('ncr.pickDisposition')} /></SelectTrigger>
                          <SelectContent>{DISPOSITIONS.map((d) => <SelectItem key={d} value={d}>{t(`disposition.${d}`)}
                            {n.tally[d] ? ` (${n.tally[d]})` : ''}</SelectItem>)}</SelectContent>
                        </Select>
                      )}
                    </Field>
                    <Field label={t('ncr.decisionNote')} hint={decision.disposition === 'UseAsIs' ? t('ncr.useAsIsHint') : undefined}>
                      <Input value={decision.note} onChange={(e) => setDecision({ ...decision, note: e.target.value })} />
                    </Field>
                    <Button disabled={!decision.disposition || act.isPending}
                      onClick={() => act.mutate({ method: 'post', path: '/decide', body: decision, done: t('ncr.decided') })}>{t('ncr.decide')}</Button>
                  </div>
                ) : <p className="text-sm text-muted-foreground">{t('ncr.notDecided')}</p>}
              </section>
              {c && (
                <section aria-label={t('ncr.capa')} className="space-y-2">
                  <p className="text-sm font-medium">{t('ncr.capa')}{n.isOverdue && <span className="ml-2 text-danger-text">{t('ncr.overdue')}</span>}</p>
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    {(['rootCause', 'correctiveAction', 'preventiveAction'] as const).map((k) => (
                      <Field key={k} label={t(`ncr.${k}`)} className={k === 'rootCause' ? 'sm:col-span-2' : undefined}>
                        <Textarea rows={2} value={c[k]} disabled={!canEdit || !active} onChange={(e) => setCapa({ ...c, [k]: e.target.value })} />
                      </Field>
                    ))}
                    <Field label={t('ncr.actionOwner')}><Input value={c.actionOwner} disabled={!canEdit || !active} onChange={(e) => setCapa({ ...c, actionOwner: e.target.value })} /></Field>
                    <Field label={t('ncr.actionDue')}><DateInput value={c.actionDue} disabled={!canEdit || !active} onChange={(v) => setCapa({ ...c, actionDue: v })} /></Field>
                  </div>
                  {canEdit && active && capa && (
                    <Button variant="outline" disabled={act.isPending}
                      onClick={() => act.mutate({ method: 'put', path: '/actions', body: capa, done: t('ncr.capaSaved') })}>{t('ncr.saveCapa')}</Button>
                  )}
                </section>
              )}
              {n.status === 'Closed' && <p className="text-sm text-success-text">{t('ncr.closedBy', { name: n.closedByName ?? '—', at: formatDateTime(n.closedAt) })}</p>}
              {n.status === 'Cancelled' && <p className="text-sm text-muted-foreground">{t('ncr.cancelledReason', { reason: n.cancelReason ?? '—' })}</p>}
              {canEdit && open && (
                <details className="text-sm">
                  <summary className="cursor-pointer text-muted-foreground">{t('ncr.cancel')}</summary>
                  <div className="mt-2 flex flex-wrap items-end gap-2">
                    <Field label={t('ncr.cancelReason')} className="min-w-0 flex-1"><Input value={cancelReason} onChange={(e) => setCancelReason(e.target.value)} /></Field>
                    <Button variant="outline" className="text-danger-text" disabled={!cancelReason.trim() || act.isPending}
                      onClick={() => act.mutate({ method: 'post', path: '/cancel', body: { reason: cancelReason }, done: t('ncr.cancelled') })}>{t('ncr.cancel')}</Button>
                  </div>
                </details>
              )}
            </>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={act.isPending}>{t('common.close')}</Button>
          {canEdit && n?.status === 'Dispositioned' && (
            <Button disabled={act.isPending} onClick={() => act.mutate({ method: 'post', path: '/close', done: t('ncr.closed') })}>{t('ncr.close')}</Button>
          )}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
