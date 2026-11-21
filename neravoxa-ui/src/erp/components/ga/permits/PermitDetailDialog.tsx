/**
 * Detail izin kerja: syarat terbit, langkah pengamanan, isolasi energi (pasang → verifikasi → lepas), uji gas, riwayat, dan
 * aksi sesuai status (terbit, tangguh, lanjut, perpanjang, serah kembali, tutup, batal).
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, CheckCircle2, Lock, LockOpen, ShieldCheck, Wind, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDateTime, formatNumber } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DateInput, Field, LoadingState, StatusBadge } from '@/components/shared';
import { OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../../sales/dialog-parts-b';
import { dialogShellClass } from '../../sales/dialog-classes-b';
import {
  ISOLATION_TONE,
  PTW_BASE,
  PTW_KEY,
  STATUS_TONE,
  errorMessage,
  fromLocalParts,
  permitKey,
  toLocalParts,
  usePermit,
  type PermitDetail,
  type PermitIsolation,
} from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
type Confirm = 'issue' | 'suspend' | 'resume' | 'extend' | 'handBack' | 'close' | 'cancel' | null;

export default function PermitDetailDialog({ id, canEdit, canIssue, onEdit, onOpenWorkOrder, onClose }: {
  id: string;
  canEdit: boolean;
  canIssue: boolean;
  onEdit: (p: PermitDetail) => void;
  onOpenWorkOrder: (woId: string) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation('permit');
  const queryClient = useQueryClient();
  const { data: p, isLoading } = usePermit(id);
  const [confirm, setConfirm] = useState<Confirm>(null);
  const [handbackNotes, setHandbackNotes] = useState('');
  const [extendTo, setExtendTo] = useState({ date: '', time: '' });

  const act = useMutation({
    mutationFn: async ({ path, body }: { path: string; body?: unknown }) => (await api.post<PermitDetail>(`${PTW_BASE}/${id}${path}`, body ?? {})).data,
    onSuccess: (d) => {
      queryClient.setQueryData(permitKey(id), d);
      queryClient.invalidateQueries({ queryKey: [PTW_KEY] });
      queryClient.invalidateQueries({ queryKey: ['ga-work-orders'] });
    },
  });
  const run = async (path: string, body: unknown, success: string) => {
    try {
      await act.mutateAsync({ path, body });
      toast.success(success);
    } catch (err) {
      toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
      throw err;
    }
  };
  const quiet = (path: string, body?: unknown) => act.mutate({ path, body }, { onError: (err) => toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 }) });

  if (isLoading || !p) {
    return (
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent size="doc" className={dialogShellClass}>
          <OverlayHeader><DialogTitle>{t('detail.title')}</DialogTitle><DialogDescription className="sr-only">{t('common.loading')}</DialogDescription></OverlayHeader>
          <OverlayBody><LoadingState label={t('common.loading')} /></OverlayBody>
        </DialogContent>
      </Dialog>
    );
  }

  const draft = p.status === 'Draft';
  const suspended = p.status === 'Suspended';
  const issued = p.status === 'Issued';
  const handedBack = p.status === 'HandedBack';
  const editableChecks = canEdit && (draft || suspended);
  const blockers = p.issueBlockers;
  const openExtend = () => {
    const cur = toLocalParts(p.validTo);
    setExtendTo(cur);
    setConfirm('extend');
  };

  return (
    <Dialog open onOpenChange={(o) => !o && !act.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-mono text-sm text-muted-foreground">{p.permitNumber}</span>
            <StatusBadge status={p.status} label={t(`status.${p.status}`)} tone={STATUS_TONE[p.status]} />
            {p.expired && <StatusBadge status="Expired" label={t('status.Expired')} tone="danger" />}
          </div>
          <DialogTitle>{p.title}</DialogTitle>
          <DialogDescription>
            {[p.assetCode ? `${p.assetCode} · ${p.assetName}` : null, p.location].filter(Boolean).join(' · ') || t('detail.noLocation')}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-5 [&>*]:min-w-0">
          <dl className="grid grid-cols-1 gap-x-4 gap-y-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-3">
            <div className="sm:col-span-2">
              <dt className="text-xs text-muted-foreground">{t('detail.validity')}</dt>
              <dd className={cn(p.expired && 'font-medium text-danger-text')}>{formatDateTime(p.validFrom)} – {formatDateTime(p.validTo)}</dd>
            </div>
            <div>
              <dt className="text-xs text-muted-foreground">{t('detail.workOrder')}</dt>
              <dd>{p.workOrderId ? (
                <button type="button" className="font-mono text-primary underline-offset-2 hover:underline" onClick={() => onOpenWorkOrder(p.workOrderId!)}>
                  {p.workOrderCode}
                </button>
              ) : '—'}</dd>
            </div>
            <div>
              <dt className="text-xs text-muted-foreground">{t('detail.receiver')}</dt>
              <dd>{p.receiverName}{p.receiverUserName ? ` (${p.receiverUserName})` : ''}</dd>
            </div>
            <div>
              <dt className="text-xs text-muted-foreground">{t('detail.contractor')}</dt>
              <dd>{p.contractor ?? '—'}{p.crewCount ? ` · ${t('detail.crew', { count: p.crewCount })}` : ''}</dd>
            </div>
            <div>
              <dt className="text-xs text-muted-foreground">{t('detail.issuedBy')}</dt>
              <dd>{p.issuedByName ? `${p.issuedByName} · ${formatDateTime(p.issuedAt)}` : '—'}</dd>
            </div>
            <div className="sm:col-span-3">
              <dt className="text-xs text-muted-foreground">{t('detail.workTypes')}</dt>
              <dd className="mt-1 flex flex-wrap gap-1.5">
                {p.workTypes.map((wt) => <span key={wt} className="rounded-md bg-card px-2 py-0.5 text-xs ring-1 ring-border">{t(`workType.${wt}`)}</span>)}
              </dd>
            </div>
            {p.hazards && <div className="sm:col-span-3"><dt className="text-xs text-muted-foreground">{t('detail.hazards')}</dt><dd className="whitespace-pre-wrap">{p.hazards}</dd></div>}
          </dl>

          {suspended && p.suspendReason && (
            <p className="flex items-start gap-2 rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text">
              <AlertTriangle className="mt-0.5 size-4 shrink-0" aria-hidden />{t('detail.suspendedBecause', { reason: p.suspendReason })}
            </p>
          )}
          {p.status === 'Cancelled' && p.cancelReason && (
            <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('detail.cancelledBecause', { name: p.cancelledByName ?? '—', reason: p.cancelReason })}</p>
          )}
          {(draft || suspended) && (
            blockers.length > 0 ? (
              <div className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text" role="status">
                <p className="font-medium">{t(draft ? 'detail.blockersIssue' : 'detail.blockersResume')}</p>
                <ul className="mt-1 list-disc space-y-0.5 pl-5">{blockers.map((b) => <li key={b}>{b}</li>)}</ul>
              </div>
            ) : (
              <p className="flex items-center gap-2 rounded-md bg-success-subtle px-3 py-2 text-sm text-success-text" role="status">
                <CheckCircle2 className="size-4 shrink-0" aria-hidden />{t(draft ? 'detail.readyIssue' : 'detail.readyResume')}
              </p>
            )
          )}

          <section aria-labelledby="ptw-checks" className="space-y-2">
            <h3 id="ptw-checks" className="text-sm font-semibold">
              {t('detail.checks', { done: p.checks.filter((c) => c.confirmed).length, total: p.checks.length })}
            </h3>
            <ul className="divide-y divide-border rounded-md border border-border">
              {p.checks.map((c) => (
                <li key={c.id} className="flex items-start gap-3 px-3 py-2 text-sm">
                  <Checkbox className="mt-0.5" checked={c.confirmed} disabled={!editableChecks || act.isPending} aria-label={c.label}
                    onCheckedChange={(v) => quiet(`/checks/${c.id}`, { confirmed: v === true })} />
                  <div className="min-w-0 flex-1">
                    <p>{c.label}{!c.required && <span className="ml-1 text-xs text-muted-foreground">{t('detail.optional')}</span>}</p>
                    <p className="text-xs text-muted-foreground">
                      {c.workType && c.workType !== 'COMMON' ? t(`workType.${c.workType}`) : c.workType === 'COMMON' ? t('detail.common') : t('detail.custom')}
                      {c.confirmedAt && ` · ${t('detail.confirmedBy', { name: c.confirmedByName ?? '—', at: formatDateTime(c.confirmedAt) })}`}
                    </p>
                  </div>
                </li>
              ))}
            </ul>
          </section>

          <IsolationSection permit={p} canEdit={canEdit} busy={act.isPending} onAction={quiet} />
          {(p.gasRequired || p.gasTests.length > 0) && <GasSection permit={p} canEdit={canEdit} busy={act.isPending} onSubmit={(body) => run('/gas-tests', body, t('gas.saved'))} />}

          <section aria-labelledby="ptw-events" className="space-y-2">
            <h3 id="ptw-events" className="text-sm font-semibold">{t('detail.history')}</h3>
            <ol className="space-y-1.5 text-sm">
              {p.events.map((e) => (
                <li key={e.id} className="flex flex-wrap gap-x-2 border-l-2 border-border pl-3">
                  <span className="font-medium">{t(`event.${e.event}`, { defaultValue: e.event })}</span>
                  <span className="text-muted-foreground">{formatDateTime(e.createdAt)} · {e.actorName ?? '—'}</span>
                  {e.notes && <span className="w-full text-muted-foreground">{e.notes}</span>}
                </li>
              ))}
            </ol>
          </section>
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {(draft && canEdit) || ((issued || suspended) && canIssue) ? (
            <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setConfirm('cancel')}>{t('actions.cancel')}</Button>
          ) : null}
          {draft && canEdit && <Button variant="outline" onClick={() => onEdit(p)}>{t('actions.edit')}</Button>}
          {issued && canEdit && <Button variant="outline" onClick={() => setConfirm('suspend')}>{t('actions.suspend')}</Button>}
          {(issued || suspended) && canIssue && <Button variant="outline" onClick={openExtend}>{t('actions.extend')}</Button>}
          {(issued || suspended) && canEdit && <Button variant="outline" onClick={() => setConfirm('handBack')}>{t('actions.handBack')}</Button>}
          {suspended && canIssue && <Button onClick={() => setConfirm('resume')} disabled={blockers.length > 0}>{t('actions.resume')}</Button>}
          {draft && canIssue && <Button onClick={() => setConfirm('issue')} disabled={blockers.length > 0}><ShieldCheck aria-hidden />{t('actions.issue')}</Button>}
          {handedBack && canIssue && <Button onClick={() => setConfirm('close')} disabled={p.closeBlockers.length > 0}>{t('actions.close')}</Button>}
          {!canIssue && (draft || suspended || handedBack) && <p className="w-full text-xs text-muted-foreground sm:w-auto">{t('detail.needsIssuer')}</p>}
          <Button variant={draft || issued || suspended || handedBack ? 'ghost' : 'default'} onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>

        <ConfirmDialog open={confirm === 'issue'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.issueTitle', { number: p.permitNumber })}
          description={t('confirm.issueDescription', { from: formatDateTime(p.validFrom), to: formatDateTime(p.validTo) })} confirmLabel={t('actions.issue')}
          loading={act.isPending} onConfirm={() => run('/issue', {}, t('toast.issued'))} />
        <ConfirmDialog open={confirm === 'resume'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.resumeTitle', { number: p.permitNumber })}
          description={t('confirm.resumeDescription')} confirmLabel={t('actions.resume')} loading={act.isPending}
          onConfirm={() => run('/resume', {}, t('toast.resumed'))} />
        <ConfirmDialog open={confirm === 'suspend'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.suspendTitle', { number: p.permitNumber })}
          description={t('confirm.suspendDescription')} confirmLabel={t('actions.suspend')} requireReason={{ label: t('confirm.suspendReason') }}
          loading={act.isPending} onConfirm={(reason) => run('/suspend', { reason }, t('toast.suspended'))} />
        <ConfirmDialog open={confirm === 'cancel'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.cancelTitle', { number: p.permitNumber })}
          description={t('confirm.cancelDescription')} confirmLabel={t('actions.cancel')} requireReason={{ label: t('confirm.cancelReason') }}
          loading={act.isPending} onConfirm={(reason) => run('/cancel', { reason }, t('toast.cancelled'))} />
        <ConfirmDialog open={confirm === 'handBack'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.handBackTitle', { number: p.permitNumber })}
          description={t('confirm.handBackDescription')} confirmLabel={t('actions.handBack')} loading={act.isPending}
          onConfirm={() => run('/hand-back', { notes: handbackNotes.trim() || null }, t('toast.handedBack'))}>
          <Field label={t('confirm.handBackNotes')}><Textarea rows={2} value={handbackNotes} onChange={(e) => setHandbackNotes(e.target.value)} /></Field>
        </ConfirmDialog>
        <ConfirmDialog open={confirm === 'close'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.closeTitle', { number: p.permitNumber })}
          description={t('confirm.closeDescription')} confirmLabel={t('actions.close')} loading={act.isPending}
          onConfirm={() => run('/close', {}, t('toast.closed'))} />
        <ConfirmDialog open={confirm === 'extend'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.extendTitle', { number: p.permitNumber })}
          description={t('confirm.extendDescription', { days: p.maxValidDays })} confirmLabel={t('actions.extend')} requireReason={{ label: t('confirm.extendReason') }}
          loading={act.isPending} onConfirm={(reason) => run('/extend', { validTo: fromLocalParts(extendTo.date, extendTo.time), reason }, t('toast.extended'))}>
          <div className="grid grid-cols-2 gap-3">
            <Field label={t('confirm.extendDate')}><DateInput value={extendTo.date} onChange={(v) => setExtendTo({ ...extendTo, date: v })} /></Field>
            <Field label={t('confirm.extendTime')}><Input type="time" value={extendTo.time} onChange={(e) => setExtendTo({ ...extendTo, time: e.target.value })} /></Field>
          </div>
        </ConfirmDialog>
      </DialogContent>
    </Dialog>
  );
}

function IsolationSection({ permit, canEdit, busy, onAction }: {
  permit: PermitDetail; canEdit: boolean; busy: boolean; onAction: (path: string, body?: unknown) => void;
}) {
  const { t } = useTranslation('permit');
  const [locks, setLocks] = useState<Record<string, string>>({});
  if (permit.isolations.length === 0) {
    return <p className="text-sm text-muted-foreground">{t('isolation.none')}</p>;
  }
  const canInstall = canEdit && (permit.status === 'Draft' || permit.status === 'Suspended');
  const canRemove = canEdit && (permit.status === 'Draft' || permit.status === 'HandedBack');
  const actions = (i: PermitIsolation) => {
    if ((i.state === 'Planned' || i.state === 'Removed') && canInstall) {
      return (
        <div className="flex flex-wrap items-end gap-2">
          <Field label={t('isolation.lockNumber', { point: i.point })} hideLabel>
            <Input className="w-32" value={locks[i.id] ?? ''} placeholder={t('isolation.lockPlaceholder')}
              onChange={(e) => setLocks({ ...locks, [i.id]: e.target.value })} />
          </Field>
          <Button size="sm" disabled={busy || !(locks[i.id] ?? '').trim()} onClick={() => onAction(`/isolations/${i.id}/isolate`, { lockNumber: locks[i.id] })}>
            <Lock aria-hidden />{t('isolation.isolate')}
          </Button>
        </div>
      );
    }
    if (i.state === 'Isolated' && canInstall) {
      return <Button size="sm" disabled={busy} onClick={() => onAction(`/isolations/${i.id}/verify`)}><CheckCircle2 aria-hidden />{t('isolation.verify')}</Button>;
    }
    if ((i.state === 'Isolated' || i.state === 'Verified') && canRemove) {
      return <Button size="sm" variant="outline" disabled={busy} onClick={() => onAction(`/isolations/${i.id}/remove`)}><LockOpen aria-hidden />{t('isolation.remove')}</Button>;
    }
    return null;
  };
  return (
    <section aria-labelledby="ptw-iso" className="space-y-2">
      <div>
        <h3 id="ptw-iso" className="text-sm font-semibold">{t('isolation.title', { count: permit.isolations.length })}</h3>
        <p className="text-xs text-muted-foreground">{t(permit.status === 'Issued' || permit.status === 'Suspended' ? 'isolation.hintActive' : 'isolation.hint')}</p>
      </div>
      <ScrollRegion label={t('isolation.title', { count: permit.isolations.length })} className="relative border border-border">
        <table className="w-full min-w-[40rem] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th scope="col" className={`${th} text-left`}>{t('isolation.point')}</th>
              <th scope="col" className={`${th} text-left`}>{t('isolation.lock')}</th>
              <th scope="col" className={`${th} text-left`}>{t('isolation.state')}</th>
              <th scope="col" className={`${th} text-right`}><span className="sr-only">{t('isolation.actions')}</span></th>
            </tr>
          </thead>
          <tbody>
            {permit.isolations.map((i) => (
              <tr key={i.id} className="border-t border-border align-top">
                <th scope="row" className="px-2 py-2 text-left font-normal">
                  <span className="block font-medium">{i.point}</span>
                  <span className="block text-xs text-muted-foreground">{t(`energy.${i.energyType}`)}{i.method ? ` · ${i.method}` : ''}</span>
                </th>
                <td className="px-2 py-2 font-mono text-xs">{i.lockNumber ?? '—'}</td>
                <td className="px-2 py-2">
                  <StatusBadge status={i.state} label={t(`isolation.states.${i.state}`)} tone={ISOLATION_TONE[i.state]} />
                  <span className="mt-0.5 block text-xs text-muted-foreground">
                    {i.state === 'Removed' && i.removedAt ? t('isolation.removedBy', { name: i.removedByName ?? '—', at: formatDateTime(i.removedAt) })
                      : i.verifiedAt ? t('isolation.verifiedBy', { name: i.verifiedByName ?? '—', at: formatDateTime(i.verifiedAt) })
                        : i.isolatedAt ? t('isolation.isolatedBy', { name: i.isolatedByName ?? '—', at: formatDateTime(i.isolatedAt) }) : ''}
                  </span>
                </td>
                <td className="px-2 py-2 text-right">{actions(i)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </ScrollRegion>
    </section>
  );
}

function GasSection({ permit, canEdit, busy, onSubmit }: {
  permit: PermitDetail; canEdit: boolean; busy: boolean; onSubmit: (body: unknown) => Promise<void>;
}) {
  const { t } = useTranslation('permit');
  // Kosong sampai diukur: angka bawaan bisa tercatat "lulus" tanpa pengukuran sungguhan.
  const [g, setG] = useState({ o2: '', lel: '', h2s: '', co: '', notes: '' });
  const canTest = canEdit && ['Draft', 'Issued', 'Suspended'].includes(permit.status);
  const num = (v: string) => Number(v.replace(',', '.'));
  const filled = [g.o2, g.lel, g.h2s, g.co].every((v) => v.trim() !== '' && !Number.isNaN(num(v)));
  return (
    <section aria-labelledby="ptw-gas" className="space-y-2">
      <div>
        <h3 id="ptw-gas" className="flex items-center gap-2 text-sm font-semibold"><Wind className="size-4" aria-hidden />{t('gas.title')}</h3>
        <p className="text-xs text-muted-foreground">{t('gas.limits', { hours: permit.gasValidHours })}</p>
      </div>
      {canTest && (
        <div className="grid min-w-0 grid-cols-2 items-end gap-3 rounded-md bg-muted/40 p-3 sm:grid-cols-[repeat(4,minmax(0,1fr))_minmax(0,1.5fr)_auto]">
          <Field label={t('gas.o2')}><NumberInput step="any" min={0} value={g.o2} onChange={(e) => setG({ ...g, o2: e.target.value })} /></Field>
          <Field label={t('gas.lel')}><NumberInput step="any" min={0} value={g.lel} onChange={(e) => setG({ ...g, lel: e.target.value })} /></Field>
          <Field label={t('gas.h2s')}><NumberInput step="any" min={0} value={g.h2s} onChange={(e) => setG({ ...g, h2s: e.target.value })} /></Field>
          <Field label={t('gas.co')}><NumberInput step="any" min={0} value={g.co} onChange={(e) => setG({ ...g, co: e.target.value })} /></Field>
          <Field label={t('gas.notes')} className="col-span-2 sm:col-span-1"><Input value={g.notes} onChange={(e) => setG({ ...g, notes: e.target.value })} /></Field>
          <Button className="col-span-2 sm:col-span-1" disabled={busy || !filled}
            onClick={() => {
              void onSubmit({ o2Pct: num(g.o2), lelPct: num(g.lel), h2sPpm: num(g.h2s), coPpm: num(g.co), notes: g.notes.trim() || null })
                .then(() => setG({ o2: '', lel: '', h2s: '', co: '', notes: '' }))
                .catch(() => undefined);
            }}>
            {t('gas.record')}
          </Button>
        </div>
      )}
      {permit.gasTests.length === 0 ? (
        <p className="text-sm text-muted-foreground">{t('gas.none')}</p>
      ) : (
        <ScrollRegion label={t('gas.title')} className="relative border border-border">
          <table className="w-full min-w-[36rem] text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th scope="col" className={`${th} text-left`}>{t('gas.time')}</th>
                <th scope="col" className={`${th} text-right`}>{t('gas.o2')}</th>
                <th scope="col" className={`${th} text-right`}>{t('gas.lel')}</th>
                <th scope="col" className={`${th} text-right`}>{t('gas.h2s')}</th>
                <th scope="col" className={`${th} text-right`}>{t('gas.co')}</th>
                <th scope="col" className={`${th} text-left`}>{t('gas.result')}</th>
              </tr>
            </thead>
            <tbody>
              {permit.gasTests.map((x) => (
                <tr key={x.id} className="border-t border-border">
                  <th scope="row" className="px-2 py-1.5 text-left font-normal">
                    <span className="block">{formatDateTime(x.testedAt)}</span>
                    <span className="block text-xs text-muted-foreground">{x.testedByName ?? '—'}{x.notes ? ` · ${x.notes}` : ''}</span>
                  </th>
                  <td className="num px-2 py-1.5 text-right">{formatNumber(x.o2Pct, { maxDecimals: 2 })}</td>
                  <td className="num px-2 py-1.5 text-right">{formatNumber(x.lelPct, { maxDecimals: 2 })}</td>
                  <td className="num px-2 py-1.5 text-right">{formatNumber(x.h2sPpm, { maxDecimals: 2 })}</td>
                  <td className="num px-2 py-1.5 text-right">{formatNumber(x.coPpm, { maxDecimals: 2 })}</td>
                  <td className="px-2 py-1.5">
                    {x.passed
                      ? <span className="inline-flex items-center gap-1 text-success-text"><CheckCircle2 className="size-4" aria-hidden />{t('gas.passed')}</span>
                      : <span className="inline-flex items-center gap-1 text-danger-text"><XCircle className="size-4" aria-hidden />{t('gas.failed')}</span>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </ScrollRegion>
      )}
    </section>
  );
}
