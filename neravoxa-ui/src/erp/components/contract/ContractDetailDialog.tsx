/**
 * Detail kontrak: fakta kontrak, baris (pemakaian PO / progres BOQ), PO call-off, sertifikat progres, retensi, riwayat
 * adendum, dan aksi sesuai status (ubah/hapus/aktifkan Draft; adendum/tutup/akhiri kontrak aktif).
 */
import { useState, type ReactNode } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { FilePlus2, HandCoins, ShoppingCart } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime, formatNumber, formatRupiah } from '@/lib/format';
import { Link } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, LoadingState, StatusBadge } from '@/components/shared';
import { OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import CallOffDialog from './CallOffDialog';
import CertificateDialog from './CertificateDialog';
import RetentionReleaseDialog from './RetentionReleaseDialog';
import {
  CERT_TONE,
  KTR_BASE,
  KTR_KEY,
  STATUS_TONE,
  errorMessage,
  n,
  useContract,
  type Amendment,
  type AmendmentChange,
  type ContractDetail,
  type RetentionRelease,
} from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
type Confirm = 'activate' | 'close' | 'terminate' | 'delete' | null;

const qtyFmt = (v: unknown) => formatNumber(Number(v ?? 0), { maxDecimals: 3 });

export default function ContractDetailDialog({ id, canEdit, canManage, onEdit, onAmend, onClose }: {
  id: string;
  canEdit: boolean;
  canManage: boolean;
  onEdit: (c: ContractDetail) => void;
  onAmend: (c: ContractDetail) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation('contract');
  const queryClient = useQueryClient();
  const { data: c, isLoading, error } = useContract(id);
  const [confirm, setConfirm] = useState<Confirm>(null);
  const [callOff, setCallOff] = useState(false);
  const [certId, setCertId] = useState<string | null>(null);
  const [release, setRelease] = useState(false);
  const [cancelRelease, setCancelRelease] = useState<RetentionRelease | null>(null);

  const refresh = () => queryClient.invalidateQueries({ queryKey: [KTR_KEY] });
  const act = useMutation({
    mutationFn: async ({ path, body }: { path: string; body?: unknown }) => (await api.post(`${KTR_BASE}/${id}${path}`, body ?? {})).data,
    onSuccess: refresh,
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
  const remove = useMutation({
    mutationFn: async () => api.delete(`${KTR_BASE}/${id}`),
    onSuccess: () => { toast.success(t('toast.deleted')); refresh(); onClose(); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 }),
  });

  if (isLoading || !c) {
    return (
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent size="doc" className={dialogShellClass}>
          <OverlayHeader><DialogTitle>{t('detail.title')}</DialogTitle><DialogDescription className="sr-only">{t('common.loading')}</DialogDescription></OverlayHeader>
          <OverlayBody>
            {error ? <p className="text-sm text-danger-text">{errorMessage(error, t('detail.notFound'))}</p> : <LoadingState label={t('common.loading')} />}
          </OverlayBody>
        </DialogContent>
      </Dialog>
    );
  }

  const work = c.kind === 'Work';
  const draft = c.status === 'Draft';
  const active = c.status === 'Active';
  const hasDraftCert = c.certificates.some((x) => x.status === 'Draft');
  const retentionBalance = n(c.totals.retentionBalance);
  const lastCertifiedSeq = Math.max(0, ...c.certificates.filter((x) => x.status === 'Certified').map((x) => x.seq));

  return (
    <Dialog open onOpenChange={(o) => !o && !act.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-mono text-sm text-muted-foreground">{c.contractNumber}</span>
            <StatusBadge status={c.status} label={t(`status.${c.status}`)} tone={STATUS_TONE[c.status]} />
            <span className="rounded-md bg-muted px-2 py-0.5 text-xs">{t(`kind.${c.kind}`)}</span>
            {c.expired && <StatusBadge status="Expired" label={t('status.Expired')} tone="danger" />}
            {!c.expired && c.expiringSoon && <StatusBadge status="Expiring" label={t('list.daysLeft', { count: c.daysLeft })} tone="warning" />}
          </div>
          <DialogTitle>{c.title}</DialogTitle>
          <DialogDescription>{[c.partyName, c.referenceNo ? t('detail.reference', { ref: c.referenceNo }) : null].filter(Boolean).join(' · ')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-5 [&>*]:min-w-0">
          <dl className="grid grid-cols-1 gap-x-4 gap-y-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-3">
            <Fact label={t('detail.validity')}>
              <span className={cn(c.expired && 'font-medium text-danger-text')}>{formatDate(c.startDate)} – {formatDate(c.endDate)}</span>
            </Fact>
            <Fact label={t(work ? 'detail.boqValue' : c.valueCap != null ? 'detail.valueCap' : 'detail.value')}>
              <span className="num">{c.contractValue == null ? t('list.noCap') : formatRupiah(c.contractValue)}</span>
            </Fact>
            <Fact label={t(work ? 'detail.certifiedGross' : 'detail.orderedValue')}>
              <span className="num">{formatRupiah(work ? c.totals.certifiedGross : c.totals.orderedValue)}</span>
              {c.usagePct != null && <span className="text-muted-foreground"> · {formatNumber(c.usagePct, { maxDecimals: 1 })}%</span>}
            </Fact>
            {!work && c.totals.capRemaining != null && (
              <Fact label={t('detail.capRemaining')}><span className="num">{formatRupiah(c.totals.capRemaining)}</span></Fact>
            )}
            <Fact label={t('detail.terms')}>
              {[c.paymentTermDays != null ? t('detail.termDays', { count: c.paymentTermDays }) : null,
                t('detail.taxPct', { pct: formatNumber(c.taxPct, { maxDecimals: 2 }) }),
                work && n(c.pphPct) > 0 ? t('detail.pphPct', { pct: formatNumber(c.pphPct, { maxDecimals: 2 }) }) : null,
                work ? t('detail.retentionPct', { pct: formatNumber(c.retentionPct, { maxDecimals: 2 }) }) : null].filter(Boolean).join(' · ')}
            </Fact>
            {work && (
              <Fact label={t('detail.accounts')}>
                <span className="block">{c.expenseAccountNumber ? `${c.expenseAccountNumber} · ${c.expenseAccountName}` : <span className="text-warning-text">{t('detail.noExpenseAccount')}</span>}</span>
                <span className="block text-xs text-muted-foreground">
                  {t('detail.retentionAccount', { account: c.retentionAccountNumber ? `${c.retentionAccountNumber} · ${c.retentionAccountName}` : t('detail.defaultAccount') })}
                </span>
              </Fact>
            )}
            {c.projectId && (
              <Fact label={t('detail.project')}>
                <Link to={`/projects/${c.projectId}`} className="font-mono text-primary underline-offset-2 hover:underline">{c.projectNumber}</Link>
                <span className="block text-xs text-muted-foreground">
                  {c.projectName}{c.projectActivityCode ? ` · ${c.projectActivityCode}. ${c.projectActivityName}` : ''}
                </span>
              </Fact>
            )}
            <Fact label={t('detail.history')}>
              <span className="block text-xs">{t('detail.createdBy', { name: c.createdByName ?? '—', at: formatDateTime(c.createdAt) })}</span>
              {c.activatedAt && <span className="block text-xs">{t('detail.activatedBy', { name: c.activatedByName ?? '—', at: formatDateTime(c.activatedAt) })}</span>}
              {c.closedAt && <span className="block text-xs">{t('detail.closedBy', { name: c.closedByName ?? '—', at: formatDateTime(c.closedAt) })}</span>}
              {c.terminatedAt && <span className="block text-xs">{t('detail.terminatedBy', { name: c.terminatedByName ?? '—', at: formatDateTime(c.terminatedAt) })}</span>}
            </Fact>
            {c.notes && <div className="sm:col-span-3"><dt className="text-xs text-muted-foreground">{t('form.notes')}</dt><dd className="whitespace-pre-wrap">{c.notes}</dd></div>}
          </dl>
          {c.status === 'Terminated' && c.terminationReason && (
            <p className="rounded-md bg-danger-subtle px-3 py-2 text-sm text-danger-text">{t('detail.terminatedBecause', { reason: c.terminationReason })}</p>
          )}
          {draft && (
            <p className="rounded-md bg-info-subtle px-3 py-2 text-sm text-info-text" role="status">
              {t(work ? 'detail.draftHintWork' : 'detail.draftHintSupply')}{!canManage && ` ${t('detail.needsManager')}`}
            </p>
          )}

          <LinesSection contract={c} />

          {!work && (
            <section aria-labelledby="ktr-pos" className="space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 id="ktr-pos" className="text-sm font-semibold">{t('po.title', { count: c.purchaseOrders.length })}</h3>
                  <p className="text-xs text-muted-foreground">{t('po.hint')}</p>
                </div>
                {canEdit && active && <Button size="sm" onClick={() => setCallOff(true)}><ShoppingCart aria-hidden />{t('po.create')}</Button>}
              </div>
              {c.purchaseOrders.length === 0 ? <p className="text-sm text-muted-foreground">{t('po.none')}</p> : (
                <ScrollRegion label={t('po.title', { count: c.purchaseOrders.length })} className="relative border border-border">
                  <table className="w-full min-w-[32rem] text-sm">
                    <thead className="bg-muted/50">
                      <tr>
                        <th scope="col" className={`${th} text-left`}>{t('po.number')}</th>
                        <th scope="col" className={`${th} text-left`}>{t('po.date')}</th>
                        <th scope="col" className={`${th} text-left`}>{t('po.status')}</th>
                        <th scope="col" className={`${th} text-right`}>{t('po.amount')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {c.purchaseOrders.map((po) => (
                        <tr key={po.id} className="border-t border-border">
                          <th scope="row" className="px-2 py-1.5 text-left font-normal">
                            <Link to={`/purchase-orders?po=${po.id}`} className="font-mono text-primary underline-offset-2 hover:underline">{po.poNumber}</Link>
                          </th>
                          <td className="px-2 py-1.5">{formatDate(po.date)}</td>
                          <td className="px-2 py-1.5">
                            <StatusBadge status={po.approvalStatus === 'Pending' ? 'PendingApproval' : po.closedAt && po.status !== 'Cancelled' ? 'Closed' : po.status} docType="purchase_order" />
                          </td>
                          <td className="num px-2 py-1.5 text-right">{formatRupiah(po.amount)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </ScrollRegion>
              )}
            </section>
          )}

          {work && (
            <section aria-labelledby="ktr-certs" className="space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 id="ktr-certs" className="text-sm font-semibold">{t('cert.title', { count: c.certificates.length })}</h3>
                  <p className="text-xs text-muted-foreground">{t('cert.hint')}</p>
                </div>
                {canEdit && active && (
                  <Button size="sm" onClick={() => setCertId('new')} disabled={hasDraftCert} title={hasDraftCert ? t('cert.draftExists') : undefined}>
                    <FilePlus2 aria-hidden />{t('cert.create')}
                  </Button>
                )}
              </div>
              {c.certificates.length === 0 ? <p className="text-sm text-muted-foreground">{t('cert.none')}</p> : (
                <ScrollRegion label={t('cert.title', { count: c.certificates.length })} className="relative border border-border">
                  <table className="w-full min-w-[40rem] text-sm">
                    <thead className="bg-muted/50">
                      <tr>
                        <th scope="col" className={`${th} text-left`}>{t('cert.number')}</th>
                        <th scope="col" className={`${th} text-left`}>{t('cert.status')}</th>
                        <th scope="col" className={`${th} text-right`}>{t('cert.toDate')}</th>
                        <th scope="col" className={`${th} text-right`}>{t('cert.period')}</th>
                        <th scope="col" className={`${th} text-right`}>{t('cert.retention')}</th>
                        <th scope="col" className={`${th} text-left`}>{t('cert.invoice')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {c.certificates.map((x) => (
                        <tr key={x.id} className="border-t border-border">
                          <th scope="row" className="px-2 py-1.5 text-left font-normal">
                            <button type="button" className="font-mono text-primary underline-offset-2 hover:underline" onClick={() => setCertId(x.id)}>{x.certNumber}</button>
                            <span className="block text-xs text-muted-foreground">{formatDate(x.certDate)}</span>
                          </th>
                          <td className="px-2 py-1.5"><StatusBadge status={x.status} label={t(`certStatus.${x.status}`)} tone={CERT_TONE[x.status]} /></td>
                          <td className="num px-2 py-1.5 text-right">{formatRupiah(x.grossToDate)}</td>
                          <td className="num px-2 py-1.5 text-right">{formatRupiah(x.grossAmount)}</td>
                          <td className="num px-2 py-1.5 text-right">{formatRupiah(x.retentionAmount)}</td>
                          <td className="px-2 py-1.5">
                            {x.invoiceNumber ? (
                              <>
                                <Link to={`/purchase?q=${encodeURIComponent(x.invoiceNumber)}`} className="font-mono text-primary underline-offset-2 hover:underline">{x.invoiceNumber}</Link>
                                {x.invoiceStatus && <span className="mt-0.5 block"><StatusBadge status={x.invoiceStatus} docType="purchase_invoice" /></span>}
                              </>
                            ) : '—'}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </ScrollRegion>
              )}
            </section>
          )}

          {work && (c.status !== 'Draft' || c.retentionReleases.length > 0) && (
            <section aria-labelledby="ktr-ret" className="space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 id="ktr-ret" className="text-sm font-semibold">{t('retention.title')}</h3>
                  <p className="text-xs text-muted-foreground">{t('retention.hint')}</p>
                </div>
                {canManage && !draft && retentionBalance > 0.004 && (
                  <Button size="sm" variant="outline" onClick={() => setRelease(true)}><HandCoins aria-hidden />{t('retention.release')}</Button>
                )}
              </div>
              <dl className="grid grid-cols-3 gap-2 text-sm">
                <Fact label={t('retention.held')}><span className="num">{formatRupiah(c.totals.retentionHeld)}</span></Fact>
                <Fact label={t('retention.released')}><span className="num">{formatRupiah(c.totals.retentionReleased)}</span></Fact>
                <Fact label={t('retention.balance')}><span className="num font-semibold">{formatRupiah(c.totals.retentionBalance)}</span></Fact>
              </dl>
              {c.retentionReleases.length > 0 && (
                <ul className="divide-y divide-border rounded-md border border-border">
                  {c.retentionReleases.map((r) => (
                    <li key={r.id} className="flex flex-wrap items-center gap-x-3 gap-y-1 px-3 py-2 text-sm">
                      <span className="num font-medium">{formatRupiah(r.amount)}</span>
                      <span className="text-muted-foreground">{formatDate(r.releaseDate)} · {r.createdByName ?? '—'}</span>
                      {r.invoiceNumber && (
                        <Link to={`/purchase?q=${encodeURIComponent(r.invoiceNumber)}`} className="font-mono text-xs text-primary underline-offset-2 hover:underline">{r.invoiceNumber}</Link>
                      )}
                      {r.status === 'Cancelled' && <StatusBadge status="Cancelled" label={t('retention.cancelled')} tone="neutral" />}
                      {r.notes && <span className="w-full text-xs text-muted-foreground">{r.notes}</span>}
                      {r.status === 'Released' && canManage && (
                        <Button variant="ghost" size="sm" className="ml-auto text-danger-text max-sm:min-h-11" onClick={() => setCancelRelease(r)}>{t('retention.cancel')}</Button>
                      )}
                    </li>
                  ))}
                </ul>
              )}
            </section>
          )}

          {c.amendments.length > 0 && <AmendmentsSection amendments={c.amendments} />}
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {draft && canEdit && <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setConfirm('delete')}>{t('actions.delete')}</Button>}
          {active && canManage && <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setConfirm('terminate')}>{t('actions.terminate')}</Button>}
          {draft && canEdit && <Button variant="outline" onClick={() => onEdit(c)}>{t('actions.edit')}</Button>}
          {active && canManage && <Button variant="outline" onClick={() => onAmend(c)}>{t('actions.amend')}</Button>}
          {active && canManage && <Button variant="outline" onClick={() => setConfirm('close')}>{t('actions.close')}</Button>}
          {draft && canManage && <Button onClick={() => setConfirm('activate')}>{t('actions.activate')}</Button>}
          {!canManage && (draft || active) && <p className="w-full text-xs text-muted-foreground sm:w-auto">{t('detail.needsManager')}</p>}
          <Button variant={draft || active ? 'ghost' : 'default'} onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>

        <ConfirmDialog open={confirm === 'activate'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.activateTitle', { number: c.contractNumber })}
          description={t(work ? 'confirm.activateWork' : 'confirm.activateSupply')} confirmLabel={t('actions.activate')} loading={act.isPending}
          onConfirm={() => run('/activate', {}, t('toast.activated'))} />
        <ConfirmDialog open={confirm === 'close'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.closeTitle', { number: c.contractNumber })}
          description={t(work ? 'confirm.closeWork' : 'confirm.closeSupply')} confirmLabel={t('actions.close')} loading={act.isPending}
          onConfirm={() => run('/close', {}, t('toast.closed'))} />
        <ConfirmDialog open={confirm === 'terminate'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.terminateTitle', { number: c.contractNumber })}
          description={t('confirm.terminateDescription')} confirmLabel={t('actions.terminate')} requireReason={{ label: t('confirm.terminateReason') }}
          loading={act.isPending} onConfirm={(reason) => run('/terminate', { reason }, t('toast.terminated'))} />
        <ConfirmDialog open={confirm === 'delete'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.deleteTitle', { number: c.contractNumber })}
          description={t('confirm.deleteDescription')} confirmLabel={t('actions.delete')} loading={remove.isPending}
          onConfirm={() => remove.mutateAsync()} />
        <ConfirmDialog open={!!cancelRelease} onOpenChange={(o) => !o && setCancelRelease(null)} tone="danger"
          title={t('confirm.cancelReleaseTitle', { amount: formatRupiah(cancelRelease?.amount ?? 0) })}
          description={t('confirm.cancelReleaseDescription', { invoice: cancelRelease?.invoiceNumber ?? '—' })} confirmLabel={t('retention.cancel')}
          loading={act.isPending} onConfirm={() => run(`/retention-releases/${cancelRelease!.id}/cancel`, {}, t('toast.releaseCancelled'))} />

        {callOff && <CallOffDialog contract={c} onClose={() => setCallOff(false)} />}
        {certId && (
          <CertificateDialog key={certId} contract={c} certId={certId === 'new' ? null : certId} canEdit={canEdit} canManage={canManage}
            latestCertifiedSeq={lastCertifiedSeq} onClose={() => setCertId(null)} onSaved={(cid) => setCertId(cid)} />
        )}
        {release && <RetentionReleaseDialog contract={c} onClose={() => setRelease(false)} />}
      </DialogContent>
    </Dialog>
  );
}

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="min-w-0">
      <dt className="text-xs text-muted-foreground">{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}

function LinesSection({ contract: c }: { contract: ContractDetail }) {
  const { t } = useTranslation('contract');
  const work = c.kind === 'Work';
  return (
    <section aria-labelledby="ktr-lines" className="space-y-2">
      <h3 id="ktr-lines" className="text-sm font-semibold">{t(work ? 'lines.boqTitle' : 'lines.supplyTitle', { count: c.lines.length })}</h3>
      <ScrollRegion label={t(work ? 'lines.boqTitle' : 'lines.supplyTitle', { count: c.lines.length })} className="relative border border-border">
        <table className="w-full min-w-[40rem] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th scope="col" className={`${th} w-8 text-left`}>#</th>
              <th scope="col" className={`${th} text-left`}>{t('lines.description')}</th>
              {work ? (
                <>
                  <th scope="col" className={`${th} text-right`}>{t('lines.boqQty')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('lines.rate')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('lines.value')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('lines.certified')}</th>
                </>
              ) : (
                <>
                  <th scope="col" className={`${th} text-right`}>{t('lines.committed')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('lines.ordered')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('lines.remaining')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('lines.price')}</th>
                </>
              )}
            </tr>
          </thead>
          <tbody>
            {c.lines.map((l) => (
              <tr key={l.id} className="border-t border-border align-top">
                <td className="px-2 py-1.5 text-xs text-muted-foreground">{l.lineNo}</td>
                <th scope="row" className="px-2 py-1.5 text-left font-normal">
                  <span className="block">{l.description}</span>
                  {l.itemCode && <span className="block font-mono text-xs text-muted-foreground">{l.itemCode}</span>}
                </th>
                {work ? (
                  <>
                    <td className="num px-2 py-1.5 text-right whitespace-nowrap">{qtyFmt(l.quantity)} <span className="font-sans text-xs text-muted-foreground">{l.unit}</span></td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(l.rate)}</td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(l.amount)}</td>
                    <td className="num px-2 py-1.5 text-right whitespace-nowrap">
                      {qtyFmt(l.certifiedQty)} <span className="font-sans text-xs text-muted-foreground">{l.unit}</span>
                      <span className={cn('block text-xs', n(l.progressPct) >= 100 ? 'text-success-text' : 'text-muted-foreground')}>
                        {formatNumber(l.progressPct ?? 0, { maxDecimals: 1 })}%
                      </span>
                    </td>
                  </>
                ) : (
                  <>
                    <td className="num px-2 py-1.5 text-right whitespace-nowrap">
                      {l.quantity == null ? <span className="font-sans text-xs text-muted-foreground">{t('lines.open')}</span> : <>{qtyFmt(l.quantity)} <span className="font-sans text-xs text-muted-foreground">{l.unit}</span></>}
                    </td>
                    <td className="num px-2 py-1.5 text-right whitespace-nowrap">{qtyFmt(l.orderedQty)} <span className="font-sans text-xs text-muted-foreground">{l.unit}</span></td>
                    <td className={cn('num px-2 py-1.5 text-right whitespace-nowrap', l.remainingQty != null && n(l.remainingQty) <= 0 && 'text-warning-text')}>
                      {l.remainingQty == null ? '—' : qtyFmt(l.remainingQty)}
                    </td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(l.rate)}</td>
                  </>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </ScrollRegion>
    </section>
  );
}

function changeText(ch: AmendmentChange, t: (k: string, o?: Record<string, unknown>) => string): string {
  type Snap = { description?: string; unit?: string; quantity?: number | null; rate?: number | null };
  const snap = (v: unknown) => (v ?? {}) as Snap;
  const qty = (s: Snap) => (s.quantity == null ? t('lines.open') : `${qtyFmt(s.quantity)} ${s.unit ?? ''}`.trim());
  switch (ch.type) {
    case 'Added': {
      const a = snap(ch.after);
      return t('amend.added', { description: a.description, qty: qty(a), rate: formatRupiah(a.rate ?? 0) });
    }
    case 'Removed':
      return t('amend.removed', { description: snap(ch.before).description });
    case 'Changed': {
      const b = snap(ch.before);
      const a = snap(ch.after);
      const parts: string[] = [];
      if (qty(b) !== qty(a)) parts.push(`${qty(b)} → ${qty(a)}`);
      if (Number(b.rate) !== Number(a.rate)) parts.push(`${formatRupiah(b.rate ?? 0)} → ${formatRupiah(a.rate ?? 0)}`);
      if (b.description !== a.description) parts.push(`"${b.description}" → "${a.description}"`);
      return t('amend.changed', { description: a.description, changes: parts.join(', ') || '—' });
    }
    case 'EndDate':
      return t('amend.endDate', { before: formatDate(String(ch.before)), after: formatDate(String(ch.after)) });
    case 'ValueCap':
      return t('amend.valueCap', {
        before: ch.before == null ? t('list.noCap') : formatRupiah(Number(ch.before)),
        after: ch.after == null ? t('list.noCap') : formatRupiah(Number(ch.after)),
      });
    default:
      return '';
  }
}

function AmendmentsSection({ amendments }: { amendments: Amendment[] }) {
  const { t } = useTranslation('contract');
  return (
    <section aria-labelledby="ktr-amend" className="space-y-2">
      <h3 id="ktr-amend" className="text-sm font-semibold">{t('amend.title', { count: amendments.length })}</h3>
      <ol className="space-y-3">
        {amendments.map((a) => (
          <li key={a.id} className="border-l-2 border-border pl-3 text-sm">
            <p className="font-medium">{t('amend.heading', { seq: a.seq })} <span className="font-normal text-muted-foreground">· {formatDateTime(a.createdAt)} · {a.createdByName ?? '—'}</span></p>
            <p className="text-muted-foreground">{a.reason}</p>
            {(a.valueBefore != null || a.valueAfter != null) && n(a.valueBefore) !== n(a.valueAfter) && (
              <p className="num text-xs">{t('amend.value', {
                before: a.valueBefore == null ? t('list.noCap') : formatRupiah(a.valueBefore),
                after: a.valueAfter == null ? t('list.noCap') : formatRupiah(a.valueAfter),
              })}</p>
            )}
            <ul className="mt-1 list-disc space-y-0.5 pl-5 text-xs">
              {a.changes.map((ch, i) => <li key={i}>{changeText(ch, t)}</li>)}
            </ul>
          </li>
        ))}
      </ol>
    </section>
  );
}
