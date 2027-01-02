/**
 * Detail SPK: kebutuhan bahan vs stok gudang produksi (kekurangan SPK ini & semua SPK terbuka), realisasi hasil /
 * pemakaian / produk samping dengan selisih terhadap standar, data produksi & draft terkait, SPP dari kekurangan, dan
 * aksi status (rilis, kerjakan, selesai, buka kembali, batal, hapus).
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { CheckCircle2, ClipboardPen, Factory, Layers, PackageOpen, Pencil, Play, RotateCcw, Send, Trash2, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate } from '@/lib/format';
import { useNavigate } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DateInput, Field, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import OrderModal from './OrderModal';
import ReserveDialog from '../reservation/ReserveDialog';
import { SPK_BASE, STATUS_TONE, errorMessage, money, num, qty, todayIso, type OrderDetail as Detail } from './common';
import OrderOperations from '../routing/OrderOperations';

type Confirm = 'release' | 'delete' | 'cancel' | 'complete' | 'reopen' | null;

export default function OrderDetail({ id, canEdit, canRequisition, onClose }: {
  id: string;
  canEdit: boolean;
  canRequisition: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const key = ['manufacturing', 'order', id];
  const { data: o, isLoading, error } = useQuery({ queryKey: key, queryFn: async () => (await api.get<Detail>(`${SPK_BASE}/${id}`)).data });
  const [editing, setEditing] = useState(false);
  const [confirm, setConfirm] = useState<Confirm>(null);
  const [runOpen, setRunOpen] = useState(false);
  const [prOpen, setPrOpen] = useState(false);
  const [subOpen, setSubOpen] = useState(false);
  const [reserveOpen, setReserveOpen] = useState(false);

  const applied = (d: Detail, message: string) => {
    toast.success(message);
    queryClient.setQueryData(key, d);
    queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
    setConfirm(null);
  };
  const act = useMutation({
    mutationFn: async ({ action, note }: { action: Exclude<Confirm, null>; note?: string }) => {
      if (action === 'delete') {
        await api.delete(`${SPK_BASE}/${id}`);
        return null;
      }
      return (await api.post<Detail>(`${SPK_BASE}/${id}/${action}`, note !== undefined ? { note } : {})).data;
    },
    onSuccess: (d, v) => {
      if (!d) {
        toast.success(t('order.deleted'));
        queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
        onClose();
        return;
      }
      applied(d, t(`order.done.${v.action}`, { number: d.orderNumber }));
    },
    onError: (err) => {
      toast.error(errorMessage(err, t('common.failed')));
      setConfirm(null);
    },
  });

  const status = o?.status;
  const short = !!o && num(o.producedQty) < num(o.plannedQty);
  const inputs = o?.lines.filter((l) => l.lineType === 'Input') ?? [];
  const byProducts = o?.lines.filter((l) => l.lineType === 'ByProduct') ?? [];
  const open = status === 'Draft' || status === 'Released' || status === 'InProgress';
  const workable = status === 'Released' || status === 'InProgress';
  const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
  const td = 'num px-2 py-1.5 text-right';

  return (
    <Dialog open onOpenChange={(v) => !v && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">
            {o ? `${o.orderNumber} · ${o.itemName}` : t('common.loading')}
            {o && <StatusBadge status={o.status} label={t(`status.${o.status}`)} tone={STATUS_TONE[o.status]} />}
            {o?.isLate && <StatusBadge status="late" label={t('order.late')} tone="warning" />}
          </DialogTitle>
          <DialogDescription>{o ? t('order.subtitle', { qty: qty(o.plannedQty), unit: o.unit, bom: `${o.bomNumber} v${o.bomVersion}` }) : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-5">
          {isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
          {error && <FormError message={errorMessage(error, t('common.failed'))} />}
          {o && (
            <>
              <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-4">
                <Info label={t('order.date')} value={formatDate(o.date)} />
                <Info label={t('order.warehouse')} value={o.warehouseName ?? '—'} />
                <Info label={t('order.schedule')} value={o.plannedStart || o.plannedEnd
                  ? `${o.plannedStart ? formatDate(o.plannedStart) : '…'} – ${o.plannedEnd ? formatDate(o.plannedEnd) : '…'}` : '—'} />
                <Info label={t('order.salesOrder')} value={o.salesOrderNumber ? `${o.salesOrderNumber}${o.customerName ? ` · ${o.customerName}` : ''}` : '—'} />
              </dl>

              {/* Progres & biaya */}
              <section className="space-y-2">
                <div className="flex flex-wrap items-baseline justify-between gap-2 text-sm">
                  <span className="font-medium">{t('order.progress')}</span>
                  <span className="num">{t('order.progressText', { produced: qty(o.producedQty), planned: qty(o.plannedQty), unit: o.unit, pct: qty(o.progressPct) })}</span>
                </div>
                <div className="h-2 overflow-hidden rounded-full bg-muted" role="progressbar" aria-valuemin={0} aria-valuemax={100}
                  aria-valuenow={Math.min(100, num(o.progressPct))} aria-label={t('order.progress')}>
                  <div className={cn('h-full rounded-full', num(o.progressPct) >= 100 ? 'bg-success' : 'bg-primary')}
                    style={{ width: `${Math.min(100, num(o.progressPct))}%` }} />
                </div>
                <dl className="grid grid-cols-2 gap-3 text-sm sm:grid-cols-5">
                  <Info label={t('order.inDrafts')} value={`${qty(o.summary.inDraftQty)} ${o.unit}`} />
                  <Info label={t('order.remaining')} value={`${qty(o.summary.remainingQty)} ${o.unit}`} />
                  <Info label={t('order.actualMaterialCost')} value={money(o.summary.actualMaterialCost)} />
                  <Info label={t('order.standardMaterialCost')} value={money(o.summary.standardMaterialCost)} hint={t('order.standardHint')} />
                  <Info label={t('order.avgHpp', { unit: o.unit })} value={o.summary.averageUnitHpp != null ? money(o.summary.averageUnitHpp) : '—'}
                    hint={t('order.bomUnitCost', { value: money(o.summary.bomUnitCost) })} />
                </dl>
              </section>

              {/* Kebutuhan bahan */}
              <section>
                <div className="mb-1.5 flex flex-wrap items-center justify-between gap-2">
                  <h3 className="text-sm font-medium">{t('order.materials')}</h3>
                  {o.summary.shortageLines > 0 && open && (
                    <span className="text-xs text-warning-text">{t('order.shortageLines', { count: o.summary.shortageLines })}</span>
                  )}
                </div>
                <div className="overflow-x-auto rounded-md border border-border">
                  <table className="w-full text-sm">
                    <thead className="bg-muted/50">
                      <tr>
                        <th className={`${th} text-left`}>{t('order.cols.item')}</th>
                        <th className={`${th} text-right`}>{t('order.cols.required')}</th>
                        <th className={`${th} text-right`}>{t('order.cols.used')}</th>
                        {open && <th className={`${th} text-right`}>{t('order.cols.remaining')}</th>}
                        {open && <th className={`${th} text-right`}>{t('order.cols.available')}</th>}
                        {open && <th className={`${th} text-right`}>{t('order.cols.shortage')}</th>}
                        <th className={`${th} text-right`}>{t('order.cols.variance')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {inputs.map((l) => (
                        <tr key={l.id} className="border-t border-border align-top">
                          <td className="px-2 py-1.5">
                            {l.itemName}
                            {l.manufactured && <span className="ml-1.5 rounded-sm bg-muted px-1 text-xs text-muted-foreground">{t('order.manufactured')}</span>}
                            <span className="block text-xs text-muted-foreground">{l.itemCode}{num(l.scrapPct) ? ` · ${t('order.scrapIncl', { pct: qty(l.scrapPct) })}` : ''}</span>
                          </td>
                          <td className={td}>{qty(l.requiredQty)} {l.unit}</td>
                          <td className={td}>{qty(l.actualQty)}</td>
                          {open && <td className={td}>{qty(l.remainingQty)}</td>}
                          {open && (
                            <td className={td}>
                              {qty(l.available)}
                              {num(l.otherDemand) > 0 && <span className="block text-xs text-muted-foreground">{t('order.otherDemand', { qty: qty(l.otherDemand) })}</span>}
                            </td>
                          )}
                          {open && (
                            <td className={cn(td, num(l.shortage) > 0 ? 'font-medium text-danger-text' : num(l.shortageAll) > 0 ? 'text-warning-text' : '')}>
                              {num(l.shortage) > 0 ? qty(l.shortage) : '—'}
                              {num(l.shortageAll) > num(l.shortage) && (
                                <span className="block text-xs">{t('order.shortageAll', { qty: qty(l.shortageAll) })}</span>
                              )}
                            </td>
                          )}
                          <td className={cn(td, num(l.variancePct) > 2 ? 'text-danger-text' : num(l.variancePct) < -2 ? 'text-success-text' : '')}>
                            {l.varianceQty == null ? '—' : `${num(l.varianceQty) > 0 ? '+' : ''}${qty(l.varianceQty)}`}
                            {l.variancePct != null && <span className="block text-xs">{num(l.variancePct) > 0 ? '+' : ''}{qty(l.variancePct)}%</span>}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                <p className="mt-1 text-xs text-muted-foreground">{t('order.varianceHint')}</p>
              </section>

              {byProducts.length > 0 && (
                <section>
                  <h3 className="mb-1.5 text-sm font-medium">{t('order.byProducts')}</h3>
                  <div className="overflow-x-auto rounded-md border border-border">
                    <table className="w-full text-sm">
                      <thead className="bg-muted/50">
                        <tr>
                          <th className={`${th} text-left`}>{t('order.cols.item')}</th>
                          <th className={`${th} text-right`}>{t('order.cols.expected')}</th>
                          <th className={`${th} text-right`}>{t('order.cols.produced')}</th>
                        </tr>
                      </thead>
                      <tbody>
                        {byProducts.map((l) => (
                          <tr key={l.id} className="border-t border-border">
                            <td className="px-2 py-1.5">{l.itemName} <span className="text-xs text-muted-foreground">{l.itemCode}</span></td>
                            <td className={td}>{qty(l.requiredQty)} {l.unit}</td>
                            <td className={td}>{qty(l.actualQty)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </section>
              )}

              <OrderOperations orderId={o.id} status={o.status} unit={o.unit} canEdit={canEdit} operations={o.operations ?? []} summary={o.routing} />

              {/* Data produksi, draft, SPP */}
              <section className="grid gap-4 md:grid-cols-3">
                <LinkList title={t('order.runs')} empty={t('order.noRuns')} rows={o.runs.map((r) => ({
                  key: r.id, label: r.runNumber, sub: `${formatDate(r.date)} · ${qty(r.quantity)} ${o.unit}`, muted: r.isCancelled,
                  badge: r.isCancelled ? t('order.runCancelled') : undefined,
                  onClick: () => navigate(`/inventory?tab=production&view=data&q=${encodeURIComponent(r.runNumber)}`),
                }))} />
                <LinkList title={t('order.drafts')} empty={t('order.noDrafts')} rows={o.drafts.map((d) => ({
                  key: d.id, label: d.draftNumber, sub: `${t(`draftStatus.${d.status}`, { defaultValue: d.status })} · ${qty(d.quantity)} ${o.unit}`,
                  onClick: () => navigate(`/inventory?tab=production&view=draft&draft=${d.id}`),
                }))} />
                <LinkList title={t('order.requisitions')} empty={t('order.noRequisitions')} rows={o.requisitions.map((r) => ({
                  key: r.id, label: r.prNumber, sub: `${formatDate(r.date)} · ${t(`prStatus.${r.status}`, { defaultValue: r.status })}`,
                  onClick: () => navigate(`/purchase-requisitions?pr=${r.id}`),
                }))} />
              </section>

              {(o.notes || o.completionNote || o.cancelReason) && (
                <div className="space-y-1 text-sm">
                  {o.notes && <p><span className="text-muted-foreground">{t('common.notes')}:</span> {o.notes}</p>}
                  {o.completionNote && <p><span className="text-muted-foreground">{t('order.completionNote')}:</span> {o.completionNote}</p>}
                  {o.cancelReason && <p><span className="text-muted-foreground">{t('order.cancelReason')}:</span> {o.cancelReason}</p>}
                </div>
              )}
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          {o && canEdit && (
            <div className="mr-auto flex flex-wrap gap-2">
              {open && <Button variant="outline" onClick={() => setEditing(true)}><Pencil aria-hidden />{t('order.edit')}</Button>}
              {status === 'Draft' && <Button onClick={() => setConfirm('release')}><Send aria-hidden />{t('order.release')}</Button>}
              {workable && <Button onClick={() => setRunOpen(true)}><Play aria-hidden />{t('order.createRun')}</Button>}
              {workable && <Button variant="outline" onClick={() => setReserveOpen(true)}><PackageOpen aria-hidden />{t('order.reserve')}</Button>}
              {open && canRequisition && inputs.some((l) => !l.manufactured && num(l.shortageAll) > 0) && (
                <Button variant="outline" onClick={() => setPrOpen(true)}><ClipboardPen aria-hidden />{t('order.createRequisition')}</Button>
              )}
              {open && inputs.some((l) => l.manufactured && num(l.shortageAll) > 0) && (
                <Button variant="outline" onClick={() => setSubOpen(true)}><Layers aria-hidden />{t('order.createSubOrders')}</Button>
              )}
              {status === 'InProgress' && <Button variant="outline" onClick={() => setConfirm('complete')}><CheckCircle2 aria-hidden />{t('order.complete')}</Button>}
              {status === 'Completed' && <Button variant="outline" onClick={() => setConfirm('reopen')}><RotateCcw aria-hidden />{t('order.reopen')}</Button>}
              {(status === 'Draft' || status === 'Released') && (
                <Button variant="outline" onClick={() => setConfirm('cancel')}><XCircle aria-hidden />{t('order.cancel')}</Button>
              )}
              {status === 'Draft' && <Button variant="ghost" onClick={() => setConfirm('delete')}><Trash2 aria-hidden />{t('order.delete')}</Button>}
            </div>
          )}
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>

        {o && confirm && (
          <ConfirmDialog
            open
            onOpenChange={(v) => !v && setConfirm(null)}
            tone={confirm === 'cancel' || confirm === 'delete' ? 'danger' : 'default'}
            title={t(`order.confirm.${confirm}.title`, { number: o.orderNumber })}
            description={t(`order.confirm.${confirm}.description`, { number: o.orderNumber, produced: qty(o.producedQty), planned: qty(o.plannedQty), unit: o.unit })}
            confirmLabel={t(`order.${confirm}`)}
            requireReason={confirm === 'cancel' || (confirm === 'complete' && short)
              ? { label: t(confirm === 'cancel' ? 'order.cancelReason' : 'order.completionNote'), minLength: 3 } : false}
            loading={act.isPending}
            onConfirm={(reason) => act.mutate({ action: confirm, note: reason })}
          />
        )}
        {o && reserveOpen && <ReserveDialog sourceType="ProductionOrder" sourceId={o.id} onClose={() => setReserveOpen(false)} />}
        {o && runOpen && <RunDialog order={o} onClose={() => setRunOpen(false)} onCreated={(draftId) => {
          setRunOpen(false);
          navigate(`/inventory?tab=production&view=draft&draft=${draftId}`);
        }} />}
        {o && prOpen && <ShortageDialog order={o} kind="requisition" onClose={() => setPrOpen(false)} onCreated={(prId) => {
          setPrOpen(false);
          queryClient.invalidateQueries({ queryKey: key });
          if (prId) navigate(`/purchase-requisitions?pr=${prId}`);
        }} />}
        {o && subOpen && <ShortageDialog order={o} kind="sub-orders" onClose={() => setSubOpen(false)} onCreated={() => {
          setSubOpen(false);
          queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
        }} />}
        {o && editing && <OrderModal order={o} onClose={() => setEditing(false)} onSaved={(d) => { setEditing(false); queryClient.setQueryData(key, d); }} />}
      </DialogContent>
    </Dialog>
  );
}

function Info({ label, value, hint }: { label: string; value: string; hint?: string }) {
  return (
    <div className="min-w-0">
      <dt className="text-xs text-muted-foreground">{label}</dt>
      <dd className="num truncate">{value}</dd>
      {hint && <p className="text-xs text-muted-foreground">{hint}</p>}
    </div>
  );
}

function LinkList({ title, empty, rows }: {
  title: string;
  empty: string;
  rows: Array<{ key: string; label: string; sub: string; muted?: boolean; badge?: string; onClick: () => void }>;
}) {
  return (
    <div className="min-w-0 rounded-md border border-border p-3">
      <h3 className="mb-1.5 text-sm font-medium">{title} <span className="text-muted-foreground">({rows.length})</span></h3>
      {rows.length === 0 ? <p className="text-xs text-muted-foreground">{empty}</p> : (
        <ul className="space-y-1">
          {rows.map((r) => (
            <li key={r.key} className={cn('text-sm', r.muted && 'text-muted-foreground line-through')}>
              <button type="button" className="font-medium text-primary underline-offset-2 hover:underline" onClick={r.onClick}>{r.label}</button>
              {r.badge && <span className="ml-1 text-xs no-underline">({r.badge})</span>}
              <span className="block text-xs text-muted-foreground">{r.sub}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** Draft data produksi dari SPK: kuantitas (default sisa rencana di luar draft) & tanggal. */
function RunDialog({ order, onClose, onCreated }: { order: Detail; onClose: () => void; onCreated: (draftId: string) => void }) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const suggested = num(order.summary.suggestedRunQty);
  const [quantity, setQuantity] = useState(suggested > 0 ? String(suggested) : '');
  const [date, setDate] = useState(todayIso());
  const [error, setError] = useState('');
  const create = useMutation({
    mutationFn: async () => (await api.post<{ draft: { id: string; draftNumber: string }; warnings: string[] }>(`${SPK_BASE}/${order.id}/runs`,
      { quantity: Number(quantity), date })).data,
    onSuccess: (d) => {
      toast.success(t('order.runCreated', { number: d.draft.draftNumber }));
      d.warnings.forEach((w) => toast.warning(w));
      queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
      queryClient.invalidateQueries({ queryKey: ['production-runs'] });
      onCreated(d.draft.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(v) => !v && !create.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex items-center gap-2"><Factory className="size-4" aria-hidden />{t('order.createRun')}</DialogTitle>
          <DialogDescription>{t('order.runDescription', { number: order.orderNumber })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('order.runQty', { unit: order.unit })} required
            hint={t('order.runQtyHint', { remaining: qty(order.summary.remainingQty), drafts: qty(order.summary.inDraftQty), unit: order.unit })}>
            <NumberInput min={0} step="any" value={quantity} onChange={(e) => setQuantity(e.target.value)} />
          </Field>
          <Field label={t('order.date')} required><DateInput value={date} onChange={setDate} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={!(Number(quantity) > 0) || !date || create.isPending}>{t('order.createRunConfirm')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

/**
 * Tindak lanjut kekurangan bahan: SPP (Draft) untuk bahan beli, atau SPK Draft komponen untuk bahan setengah jadi
 * (ber-BOM). Opsional ikut menghitung sisa kebutuhan SPK terbuka lain di gudang yang sama.
 */
function ShortageDialog({ order, kind, onClose, onCreated }: {
  order: Detail;
  kind: 'requisition' | 'sub-orders';
  onClose: () => void;
  onCreated: (id: string | null) => void;
}) {
  const { t } = useTranslation('manufacturing');
  const [all, setAll] = useState(false);
  const [error, setError] = useState('');
  const sub = kind === 'sub-orders';
  const lines = order.lines.filter((l) => l.lineType === 'Input' && l.manufactured === sub && num(all ? l.shortageAll : l.shortage) > 0);
  const create = useMutation({
    mutationFn: async () => (await api.post<{ id?: string; prNumber?: string; orders?: Array<{ orderNumber: string }> }>(
      `${SPK_BASE}/${order.id}/${kind}`, { includeOtherOrders: all })).data,
    onSuccess: (d) => {
      if (sub) {
        toast.success(t('order.subOrdersCreated', { count: d.orders?.length ?? 0, numbers: (d.orders ?? []).map((o) => o.orderNumber).join(', ') }));
        onCreated(null);
      } else {
        toast.success(t('order.requisitionCreated', { number: d.prNumber }));
        onCreated(d.id ?? null);
      }
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(v) => !v && !create.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t(sub ? 'order.createSubOrders' : 'order.createRequisition')}</DialogTitle>
          <DialogDescription>{t(sub ? 'order.subOrdersDescription' : 'order.requisitionDescription', { number: order.orderNumber })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <label className="flex items-center gap-3">
            <Switch checked={all} onCheckedChange={(v: boolean) => setAll(v)} />
            <span className="text-sm">{t('order.includeOtherOrders')}</span>
          </label>
          {lines.length === 0 ? <p className="text-sm text-muted-foreground">{t('order.noShortage')}</p> : (
            <ul className="space-y-1 text-sm">
              {lines.map((l) => (
                <li key={l.id} className="flex justify-between gap-2">
                  <span>{l.itemName}</span>
                  <span className="num font-medium">{qty(all ? l.shortageAll : l.shortage)} {l.unit}</span>
                </li>
              ))}
            </ul>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={lines.length === 0 || create.isPending}>
            {t(sub ? 'order.createSubOrdersConfirm' : 'order.createRequisitionConfirm')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
