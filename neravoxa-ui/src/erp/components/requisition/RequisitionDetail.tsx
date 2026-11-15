/**
 * Detail SPP: baris (dipesan/sisa), jejak persetujuan per putaran, PO & RFQ terkait, dan aksi sesuai status & hak:
 * ubah/ajukan/batal (Draft), setujui/tolak/minta revisi (penyetuju), buat PO / RFQ / tutup (Approved).
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Ban, CheckCircle2, FileSearch, Lock, Pencil, RotateCcw, Send, ShoppingCart, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatDateTime } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, StatusBadge } from '@/components/shared';
import { OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import RequisitionModal from './RequisitionModal';
import ToPoDialog from './ToPoDialog';
import RfqCreateDialog from './RfqCreateDialog';
import { APPROVAL_BASE, PR_BASE, STATUS_TONE, errorMessage, money, num, qty, type RequisitionDetail as Detail } from './common';

type Decision = 'approve' | 'reject' | 'revise';
type Action = Decision | 'submit' | 'cancel' | 'close';

export default function RequisitionDetail({ id, viaApprovals, canEdit, canOrder, onClose, onOpenRfq }: {
  id: string;
  /** Diakses dari kotak persetujuan (endpoint penyetuju). */
  viaApprovals?: boolean;
  canEdit: boolean;
  canOrder: boolean;
  onClose: () => void;
  onOpenRfq?: (rfqId: string) => void;
}) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const [confirm, setConfirm] = useState<Action | null>(null);
  const [editing, setEditing] = useState(false);
  const [toPo, setToPo] = useState(false);
  const [toRfq, setToRfq] = useState(false);
  const key = ['requisition', 'detail', id];
  const { data } = useQuery({
    queryKey: key,
    queryFn: async () => (await api.get<Detail>(viaApprovals ? `${APPROVAL_BASE}/requisitions/${id}` : `${PR_BASE}/${id}`)).data,
  });
  const action = useMutation({
    mutationFn: async ({ kind, note }: { kind: Action; note?: string }) => {
      const url = ['approve', 'reject', 'revise'].includes(kind) ? `${APPROVAL_BASE}/${id}/${kind}` : `${PR_BASE}/${id}/${kind}`;
      return (await api.post<Detail>(url, { note })).data;
    },
    onSuccess: (d, { kind }) => {
      toast.success(t(`detail.done.${kind}`, { number: d.prNumber }));
      queryClient.setQueryData(key, d);
      queryClient.invalidateQueries({ queryKey: ['requisition'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });

  const status = data?.status;
  const rounds = [...new Set((data?.steps ?? []).map((s) => s.round))];
  const ordered = num(data?.orderedQty) > 0;

  return (
    <>
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent size="doc" className={dialogShellClass}>
          <OverlayHeader>
            <DialogTitle>{data ? data.prNumber : '…'}</DialogTitle>
            <DialogDescription>
              {data ? `${data.requesterName}${data.department ? ` · ${data.department}` : ''} · ${formatDate(data.date)}` : ''}
            </DialogDescription>
          </OverlayHeader>
          <OverlayBody className="gap-4">
            {data && (
              <>
                <div className="flex flex-wrap items-center gap-2">
                  <StatusBadge status={data.status} label={t(`status.${data.status}`)} tone={STATUS_TONE[data.status]} />
                  {data.status === 'PendingApproval' && data.pendingPosition && (
                    <span className="text-sm text-muted-foreground">{t('detail.waitingFor', { level: data.currentLevel, position: data.pendingPosition })}</span>
                  )}
                  {(data.status === 'Approved' || data.status === 'Closed') && (
                    <StatusBadge status={data.fulfillment} label={t(`fulfillment.${data.fulfillment}`)} tone={data.fulfillment === 'Full' ? 'success' : data.fulfillment === 'Partial' ? 'info' : 'neutral'} />
                  )}
                  <span className="ml-auto text-sm">{t('detail.total')}: <span className="num font-semibold">{money(data.totalEstimated)}</span></span>
                </div>
                <dl className="grid gap-x-6 gap-y-1 text-sm sm:grid-cols-3">
                  <div><dt className="text-muted-foreground">{t('form.neededBy')}</dt><dd>{data.neededBy ? formatDate(data.neededBy) : '—'}</dd></div>
                  <div><dt className="text-muted-foreground">{t('form.warehouse')}</dt><dd>{data.warehouseName ?? '—'}</dd></div>
                  <div><dt className="text-muted-foreground">{t('form.purpose')}</dt><dd>{data.purpose ?? '—'}</dd></div>
                  {data.closeReason && <div className="sm:col-span-3"><dt className="text-muted-foreground">{t('detail.closeReason')}</dt><dd>{data.closeReason}</dd></div>}
                </dl>

                <div className="overflow-x-auto rounded-md border border-border">
                  <table className="w-full text-sm">
                    <thead className="bg-muted/50 text-xs text-muted-foreground">
                      <tr>
                        <th className="px-2 py-1.5 text-left">{t('form.item')}</th>
                        <th className="px-2 py-1.5 text-right">{t('form.quantity')}</th>
                        <th className="px-2 py-1.5 text-right">{t('form.estimatedRate')}</th>
                        <th className="px-2 py-1.5 text-right">{t('detail.amount')}</th>
                        <th className="px-2 py-1.5 text-right">{t('detail.ordered')}</th>
                        <th className="px-2 py-1.5 text-right">{t('detail.remaining')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {data.items.map((i) => (
                        <tr key={i.id} className="border-t border-border">
                          <td className="px-2 py-1.5">
                            {i.itemName}
                            <span className="block text-xs text-muted-foreground">
                              {i.itemCode ?? t('detail.freeText')}{i.suggestedPartyName ? ` · ${t('detail.suggested', { name: i.suggestedPartyName })}` : ''}{i.notes ? ` · ${i.notes}` : ''}
                            </span>
                          </td>
                          <td className="num px-2 py-1.5 text-right">{qty(i.quantity)} {i.unit}</td>
                          <td className="num px-2 py-1.5 text-right">{money(i.estimatedRate)}</td>
                          <td className="num px-2 py-1.5 text-right">{money(i.estimatedAmount)}</td>
                          <td className="num px-2 py-1.5 text-right">{qty(i.orderedQty)}</td>
                          <td className="num px-2 py-1.5 text-right font-medium">{qty(i.remainingQty)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>

                <div>
                  <p className="mb-1.5 text-sm font-medium">{t('detail.approval')}</p>
                  {rounds.length === 0 ? (
                    <p className="text-sm text-muted-foreground">{t(data.status === 'Approved' ? 'detail.noLevel' : 'detail.notSubmitted')}</p>
                  ) : rounds.map((round) => (
                    <div key={round} className="mb-2">
                      {rounds.length > 1 && <p className="text-xs text-muted-foreground">{t('detail.round', { n: round })}</p>}
                      <ol className="space-y-1">
                        {data.steps.filter((s) => s.round === round).map((s) => (
                          <li key={s.id} className="flex flex-wrap items-center gap-2 text-sm">
                            <span className="w-16 text-muted-foreground">L{s.levelNo}</span>
                            <span className="font-medium">{s.positionName}</span>
                            <StatusBadge status={s.status} label={t(`stepStatus.${s.status}`)} tone={STATUS_TONE[s.status]} />
                            {s.decidedByName && (
                              <span className="text-xs text-muted-foreground">
                                {s.decidedByName}{s.onBehalfOfName ? ` ${t('detail.onBehalfOf', { name: s.onBehalfOfName })}` : ''}
                                {s.decidedAt ? ` · ${formatDateTime(s.decidedAt)}` : ''}
                              </span>
                            )}
                            {s.note && <span className="w-full pl-[4.5rem] text-xs italic text-muted-foreground">“{s.note}”</span>}
                          </li>
                        ))}
                      </ol>
                    </div>
                  ))}
                </div>

                {(data.purchaseOrders.length > 0 || data.rfqs.length > 0) && (
                  <div className="grid gap-3 sm:grid-cols-2">
                    <div>
                      <p className="mb-1.5 text-sm font-medium">{t('detail.purchaseOrders')}</p>
                      <ul className="space-y-1 text-sm">
                        {data.purchaseOrders.map((po) => (
                          <li key={po.id}>
                            <span className="font-medium">{po.poNumber}</span> · {po.partyName ?? '—'} · {qty(po.quantity)}
                            <span className="text-xs text-muted-foreground"> · {t(`poStatus.${po.status}`, { defaultValue: po.status })}{po.rfqNumber ? ` · ${po.rfqNumber}` : ''}</span>
                          </li>
                        ))}
                        {data.purchaseOrders.length === 0 && <li className="text-muted-foreground">—</li>}
                      </ul>
                    </div>
                    <div>
                      <p className="mb-1.5 text-sm font-medium">{t('detail.rfqs')}</p>
                      <ul className="space-y-1 text-sm">
                        {data.rfqs.map((r) => (
                          <li key={r.id}>
                            {onOpenRfq ? <button type="button" className="font-medium text-primary hover:underline" onClick={() => onOpenRfq(r.id)}>{r.rfqNumber}</button>
                              : <span className="font-medium">{r.rfqNumber}</span>}
                            <span className="text-xs text-muted-foreground"> · {t(`rfqStatus.${r.status}`)} · {t('detail.supplierCount', { count: r.supplierCount })}</span>
                          </li>
                        ))}
                        {data.rfqs.length === 0 && <li className="text-muted-foreground">—</li>}
                      </ul>
                    </div>
                  </div>
                )}
              </>
            )}
          </OverlayBody>
          <OverlayFooter className="flex-wrap">
            <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
            {data && status === 'Draft' && canEdit && (
              <>
                <Button variant="outline" onClick={() => setConfirm('cancel')}><Ban aria-hidden />{t('detail.actions.cancel')}</Button>
                <Button variant="outline" onClick={() => setEditing(true)}><Pencil aria-hidden />{t('detail.actions.edit')}</Button>
                <Button onClick={() => setConfirm('submit')}><Send aria-hidden />{t('detail.actions.submit')}</Button>
              </>
            )}
            {data && status === 'PendingApproval' && data.canDecide && (
              <>
                <Button variant="outline" onClick={() => setConfirm('reject')}><XCircle aria-hidden />{t('detail.actions.reject')}</Button>
                <Button variant="outline" onClick={() => setConfirm('revise')}><RotateCcw aria-hidden />{t('detail.actions.revise')}</Button>
                <Button onClick={() => setConfirm('approve')}><CheckCircle2 aria-hidden />{t('detail.actions.approve')}</Button>
              </>
            )}
            {data && status === 'PendingApproval' && canEdit && !viaApprovals && (
              <Button variant="outline" onClick={() => setConfirm('cancel')}><Ban aria-hidden />{t('detail.actions.cancel')}</Button>
            )}
            {data && status === 'Approved' && canEdit && !viaApprovals && (
              <>
                {!ordered && <Button variant="outline" onClick={() => setConfirm('cancel')}><Ban aria-hidden />{t('detail.actions.cancel')}</Button>}
                <Button variant="outline" onClick={() => setConfirm('close')}><Lock aria-hidden />{t('detail.actions.close')}</Button>
                {data.fulfillment !== 'Full' && (
                  <>
                    <Button variant="outline" onClick={() => setToRfq(true)}><FileSearch aria-hidden />{t('detail.actions.rfq')}</Button>
                    {canOrder && <Button onClick={() => setToPo(true)}><ShoppingCart aria-hidden />{t('detail.actions.po')}</Button>}
                  </>
                )}
              </>
            )}
          </OverlayFooter>
        </DialogContent>
      </Dialog>

      <ConfirmDialog
        open={confirm !== null}
        onOpenChange={(o) => !o && setConfirm(null)}
        title={confirm ? t(`detail.confirm.${confirm}.title`) : ''}
        description={confirm && data ? t(`detail.confirm.${confirm}.description`, { number: data.prNumber, total: money(data.totalEstimated) }) : ''}
        confirmLabel={confirm ? t(`detail.actions.${confirm}`) : ''}
        tone={confirm === 'reject' || confirm === 'cancel' ? 'danger' : undefined}
        requireReason={confirm === 'reject' || confirm === 'revise' || confirm === 'close'}
        loading={action.isPending}
        onConfirm={async (reason) => {
          if (!confirm) return;
          await action.mutateAsync({ kind: confirm, note: reason });
          setConfirm(null);
        }}
      />
      {editing && data && (
        <RequisitionModal pr={data} onClose={() => setEditing(false)}
          onSaved={(d) => { setEditing(false); queryClient.setQueryData(key, d); }} />
      )}
      {toPo && data && <ToPoDialog pr={data} onClose={() => setToPo(false)} />}
      {toRfq && data && <RfqCreateDialog pr={data} onClose={() => setToRfq(false)} onCreated={(rfqId) => { setToRfq(false); onOpenRfq?.(rfqId); }} />}
    </>
  );
}
