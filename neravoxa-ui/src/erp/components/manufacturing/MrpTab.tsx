/**
 * Perencanaan kebutuhan bahan (MRP) bertingkat berbasis waktu: permintaan bertanggal (SO, kebutuhan SPK, turunan dari
 * rencana produksi, stok minimum) dikurangi pasokan bertanggal (stok, SPK, PO, SPP). Kekurangan menjadi rencana pesanan
 * dengan jatuh tempo & tanggal rilis (jatuh tempo − lead time), pesanan minimum & kelipatan; item ber-BOM → SPK, lainnya
 * → SPP. Saran terpilih langsung dijadikan SPK Draft (jadwal per rencana) atau satu SPP Draft.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, ClipboardPen, Factory, RefreshCw, Settings2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime } from '@/lib/format';
import { useNavigate } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field, StatCard, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass, NONE_VALUE } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import { errorMessage, money, num, qty, type Num } from './common';

type Action = 'Produce' | 'Buy' | 'None';

interface PlannedOrder {
  releaseDate: string;
  dueDate: string;
  quantity: Num;
  late: boolean;
}

interface MrpMessage {
  type: 'RescheduleIn' | 'Excess';
  source: 'PRODUCTION' | 'PURCHASE' | 'REQUISITION';
  refId: string | null;
  refNumber: string | null;
  fromDate: string;
  toDate: string | null;
  quantity: Num;
}

interface MrpRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  level: number;
  action: Action;
  bomId: string | null;
  bomLabel: string | null;
  salesDemand: Num;
  orderDemand: Num;
  dependentDemand: Num;
  dependentFrom: string[];
  safetyStock: Num;
  grossDemand: Num;
  onHand: Num;
  orderSupply: Num;
  purchaseSupply: Num;
  requisitionSupply: Num;
  net: Num;
  suggestedQty: Num;
  plannedOrders: PlannedOrder[];
  messages: MrpMessage[];
  releaseDate: string | null;
  dueDate: string | null;
  late: boolean;
  leadDays: number;
  minOrderQty: Num;
  orderMultiple: Num;
  averageCost: Num;
  suggestedValue: Num;
}

interface MrpResult {
  rows: MrpRow[];
  warnings: string[];
  generatedAt: string;
  summary: { produce: number; buy: number; late: number; messages: number; buyValue: Num };
}

/** Pilihan per item: kuantitas (string) dan apakah diubah manual (bila tidak, tiap rencana pesanan jadi baris sendiri). */
type Pick = { qty: string; edited: boolean };

const ACTION_TONE = { Produce: 'primary', Buy: 'info', None: 'neutral' } as const;

export default function MrpTab({ canEdit, canRequisition }: { canEdit: boolean; canRequisition: boolean }) {
  const { t } = useTranslation('manufacturing');
  const [includeSales, setIncludeSales] = useState(true);
  const [includeSafety, setIncludeSafety] = useState(true);
  const [actionOnly, setActionOnly] = useState(true);
  const [selected, setSelected] = useState<Record<string, Pick>>({});
  const [dialog, setDialog] = useState<'orders' | 'requisition' | null>(null);
  const [planningFor, setPlanningFor] = useState<MrpRow | null>(null);
  const query = useQuery({
    queryKey: ['manufacturing', 'mrp', includeSales, includeSafety],
    queryFn: async () => (await api.get<MrpResult>('/mrp', { params: { includeSales, includeSafety } })).data,
  });
  const rows = useMemo(() => (query.data?.rows ?? []).filter((r) => !actionOnly || r.action !== 'None' || r.messages.length > 0),
    [query.data, actionOnly]);
  const pick = (r: MrpRow, on: boolean) => setSelected((prev) => {
    const next = { ...prev };
    if (on) next[r.itemId] = { qty: String(num(r.suggestedQty)), edited: false };
    else delete next[r.itemId];
    return next;
  });
  const chosen = (action: Action) => (query.data?.rows ?? []).filter((r) => r.action === action && selected[r.itemId] !== undefined)
    .map((r) => ({ row: r, pick: selected[r.itemId]! }));
  const produce = chosen('Produce');
  const buy = chosen('Buy');
  const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
  const td = 'num px-2 py-1.5 text-right';

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
        <label className="flex items-center gap-2 text-sm"><Switch checked={includeSales} onCheckedChange={(v: boolean) => setIncludeSales(v)} />{t('mrp.includeSales')}</label>
        <label className="flex items-center gap-2 text-sm"><Switch checked={includeSafety} onCheckedChange={(v: boolean) => setIncludeSafety(v)} />{t('mrp.includeSafety')}</label>
        <label className="flex items-center gap-2 text-sm"><Switch checked={actionOnly} onCheckedChange={(v: boolean) => setActionOnly(v)} />{t('mrp.actionOnly')}</label>
        <Button variant="outline" size="sm" className="ml-auto" disabled={query.isFetching} onClick={() => query.refetch()}>
          <RefreshCw className={cn(query.isFetching && 'animate-spin')} aria-hidden />{t('mrp.recalculate')}
        </Button>
      </div>
      <p className="text-sm text-muted-foreground">{t('mrp.hint')}</p>
      {query.data?.warnings.map((w) => (
        <p key={w} className="flex items-center gap-1.5 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <AlertTriangle className="size-4 shrink-0" aria-hidden />{w}
        </p>
      ))}
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <StatCard label={t('mrp.cards.produce')} loading={query.isLoading} value={query.data ? String(query.data.summary.produce) : '—'} />
        <StatCard label={t('mrp.cards.buy')} loading={query.isLoading} value={query.data ? String(query.data.summary.buy) : '—'}
          hint={query.data ? t('mrp.buyValueHint', { value: money(query.data.summary.buyValue) }) : undefined} />
        <StatCard label={t('mrp.cards.late')} loading={query.isLoading} value={query.data ? String(query.data.summary.late) : '—'} />
        <StatCard label={t('mrp.cards.messages')} loading={query.isLoading} value={query.data ? String(query.data.summary.messages) : '—'}
          hint={query.data ? t('mrp.calculatedAt', { at: formatDateTime(query.data.generatedAt) }) : undefined} />
      </section>

      {canEdit && (
        <div className="flex flex-wrap gap-2">
          <Button disabled={produce.length === 0} onClick={() => setDialog('orders')}><Factory aria-hidden />{t('mrp.createOrders', { count: produce.length })}</Button>
          {canRequisition && (
            <Button variant="outline" disabled={buy.length === 0} onClick={() => setDialog('requisition')}>
              <ClipboardPen aria-hidden />{t('mrp.createRequisition', { count: buy.length })}
            </Button>
          )}
        </div>
      )}

      {query.error && <FormError message={errorMessage(query.error, t('common.failed'))} />}
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full text-sm">
          <thead className="bg-muted/50">
            <tr>
              {canEdit && <th className={`${th} w-9`}><span className="sr-only">{t('mrp.cols.select')}</span></th>}
              <th className={`${th} text-left`}>{t('mrp.cols.item')}</th>
              <th className={`${th} text-left`}>{t('mrp.cols.action')}</th>
              <th className={`${th} text-right`}>{t('mrp.cols.demand')}</th>
              <th className={`${th} text-right`}>{t('mrp.cols.supply')}</th>
              <th className={`${th} text-left`}>{t('mrp.cols.schedule')}</th>
              <th className={`${th} text-right`}>{t('mrp.cols.suggested')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => {
              const actionable = r.action !== 'None' && canEdit && (r.action === 'Produce' || canRequisition);
              const on = selected[r.itemId] !== undefined;
              return (
                <tr key={r.itemId} className="border-t border-border align-top">
                  {canEdit && (
                    <td className="px-2 py-1.5">
                      {actionable && <Checkbox aria-label={r.itemName} checked={on} onCheckedChange={(v: boolean) => pick(r, v)} />}
                    </td>
                  )}
                  <td className="px-2 py-1.5">
                    <span style={{ paddingLeft: `${r.level * 12}px` }} className="block">
                      <span className="font-medium">{r.itemName}</span>
                      <span className="block text-xs text-muted-foreground">
                        {r.itemCode} · {t('mrp.level', { level: r.level })}{r.bomLabel ? ` · ${r.bomLabel}` : ''}
                      </span>
                      {r.dependentFrom.length > 0 && (
                        <span className="block text-xs text-muted-foreground">{t('mrp.neededFor', { items: r.dependentFrom.join(', ') })}</span>
                      )}
                      <span className="block text-xs text-muted-foreground">
                        {t('mrp.params', { lead: r.leadDays })}{r.minOrderQty != null ? ` · ${t('mrp.moq', { qty: qty(r.minOrderQty) })}` : ''}
                        {r.orderMultiple != null ? ` · ${t('mrp.multiple', { qty: qty(r.orderMultiple) })}` : ''}
                        {canEdit && (
                          <button type="button" className="ml-1 inline-flex items-center text-primary" aria-label={t('mrp.editParams', { item: r.itemName })}
                            onClick={() => setPlanningFor(r)}><Settings2 className="size-3.5" aria-hidden /></button>
                        )}
                      </span>
                    </span>
                  </td>
                  <td className="px-2 py-1.5">
                    <span className="inline-flex flex-wrap items-center gap-1">
                      <StatusBadge status={r.action} label={t(`mrp.actions.${r.action}`)} tone={ACTION_TONE[r.action]} />
                      {r.late && <StatusBadge status="late" label={t('mrp.late')} tone="danger" />}
                    </span>
                  </td>
                  <td className={td}>
                    {qty(num(r.grossDemand) + num(r.safetyStock))}
                    <Breakdown parts={[[t('mrp.parts.sales'), r.salesDemand], [t('mrp.parts.orders'), r.orderDemand],
                      [t('mrp.parts.dependent'), r.dependentDemand], [t('mrp.parts.safety'), r.safetyStock]]} />
                  </td>
                  <td className={td}>
                    {qty(num(r.onHand) + num(r.orderSupply) + num(r.purchaseSupply) + num(r.requisitionSupply))}
                    <Breakdown parts={[[t('mrp.parts.onHand'), r.onHand], [t('mrp.parts.production'), r.orderSupply],
                      [t('mrp.parts.po'), r.purchaseSupply], [t('mrp.parts.pr'), r.requisitionSupply]]} />
                  </td>
                  <td className="px-2 py-1.5">
                    {r.plannedOrders.length === 0 && r.messages.length === 0 ? <span className="text-muted-foreground">—</span> : (
                      <ul className="space-y-0.5 text-xs">
                        {r.plannedOrders.map((p) => (
                          <li key={`${p.releaseDate}-${p.dueDate}`} className={cn('num whitespace-nowrap', p.late && 'text-danger-text')}>
                            {t(r.action === 'Produce' ? 'mrp.startBy' : 'mrp.orderBy', { date: formatDate(p.releaseDate) })}
                            {' → '}{t('mrp.dueOn', { date: formatDate(p.dueDate) })} · {qty(p.quantity)}
                          </li>
                        ))}
                        {r.messages.map((m) => (
                          <li key={`${m.type}-${m.refId}-${m.fromDate}`} className={cn('whitespace-nowrap', m.type === 'RescheduleIn' ? 'text-warning-text' : 'text-muted-foreground')}>
                            {t(m.type === 'RescheduleIn' ? 'mrp.msg.rescheduleIn' : 'mrp.msg.excess', {
                              from: formatDate(m.fromDate), to: m.toDate ? formatDate(m.toDate) : '', qty: qty(m.quantity),
                            })}{' '}
                            <RefLink message={m} />
                          </li>
                        ))}
                      </ul>
                    )}
                  </td>
                  <td className={td}>
                    {on ? (
                      <NumberInput className="ml-auto w-28" min={0} step="any" value={selected[r.itemId]!.qty}
                        aria-label={t('mrp.qtyFor', { item: r.itemName })}
                        onChange={(e) => setSelected((prev) => ({ ...prev, [r.itemId]: { qty: e.target.value, edited: true } }))} />
                    ) : num(r.suggestedQty) > 0 ? `${qty(r.suggestedQty)} ${r.unit}` : '—'}
                    {r.action === 'Buy' && num(r.suggestedValue) > 0 && <span className="block text-xs text-muted-foreground">≈ {money(r.suggestedValue)}</span>}
                  </td>
                </tr>
              );
            })}
            {!query.isLoading && rows.length === 0 && (
              <tr><td colSpan={canEdit ? 7 : 6} className="px-2 py-8 text-center text-muted-foreground">{t('mrp.empty')}</td></tr>
            )}
          </tbody>
        </table>
      </div>

      {dialog && (
        <FollowUpDialog kind={dialog} lines={dialog === 'orders' ? produce : buy} onClose={() => setDialog(null)}
          onDone={() => { setSelected({}); setDialog(null); }} />
      )}
      {planningFor && <PlanningDialog row={planningFor} onClose={() => setPlanningFor(null)} />}
    </div>
  );
}

/** Dokumen sumber pesan: SPK & SPP bisa dibuka; PO ditampilkan sebagai teks. */
function RefLink({ message }: { message: MrpMessage }) {
  const { t } = useTranslation('manufacturing');
  const navigate = useNavigate();
  // Nomor dokumen sudah memuat awalannya (SPK-…, PO-…, SPP-…); jenis sumber hanya dipakai bila nomornya tidak ada.
  const label = message.refNumber || t(`mrp.sources.${message.source}`);
  const to = message.source === 'PRODUCTION' ? `/production-orders?spk=${message.refId}`
    : message.source === 'REQUISITION' ? `/purchase-requisitions?pr=${message.refId}` : null;
  if (!to || !message.refId) return <span className="font-medium">{label}</span>;
  return <button type="button" className="font-medium underline-offset-2 hover:underline" onClick={() => navigate(to)}>{label}</button>;
}

function Breakdown({ parts }: { parts: Array<[string, Num]> }) {
  const shown = parts.filter(([, v]) => num(v) > 0);
  if (shown.length === 0) return null;
  return (
    <span className="block text-xs text-muted-foreground">
      {shown.map(([label, v]) => `${label} ${qty(v)}`).join(' · ')}
    </span>
  );
}

/** Baris API untuk tindak lanjut: tanpa ubahan manual, tiap rencana pesanan jadi SPK sendiri dengan jadwalnya. */
function apiLines(lines: Array<{ row: MrpRow; pick: Pick }>, kind: 'orders' | 'requisition') {
  return lines.flatMap(({ row, pick }) => {
    if (kind === 'orders' && !pick.edited && row.plannedOrders.length > 0) {
      return row.plannedOrders.map((p) => ({ itemId: row.itemId, quantity: num(p.quantity), bomId: row.bomId,
        plannedStart: p.releaseDate < todayIso() ? todayIso() : p.releaseDate, plannedEnd: p.dueDate }));
    }
    const start = row.releaseDate && row.releaseDate >= todayIso() ? row.releaseDate : todayIso();
    return [{ itemId: row.itemId, quantity: Number(pick.qty), bomId: row.bomId, plannedStart: kind === 'orders' ? start : null,
      plannedEnd: kind === 'orders' ? row.dueDate : null }];
  });
}

function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** SPK Draft per rencana produksi (dengan jadwalnya), atau satu SPP Draft dari saran beli. */
function FollowUpDialog({ kind, lines, onClose, onDone }: {
  kind: 'orders' | 'requisition';
  lines: Array<{ row: MrpRow; pick: Pick }>;
  onClose: () => void;
  onDone: () => void;
}) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const { data: warehouses } = useWarehouseOptions();
  const earliestDue = lines.map((l) => l.row.dueDate).filter((d): d is string => !!d).sort()[0] ?? '';
  const [warehouseId, setWarehouseId] = useState('');
  const [neededBy, setNeededBy] = useState(earliestDue && earliestDue >= todayIso() ? earliestDue : '');
  const [error, setError] = useState('');
  const wh = warehouseId || (kind === 'orders' ? (warehouses?.find((w) => w.isDefault) ?? warehouses?.[0])?.value ?? '' : '');
  const body = apiLines(lines, kind);
  const save = useMutation({
    mutationFn: async () => (await api.post(kind === 'orders' ? '/mrp/orders' : '/mrp/requisition', {
      lines: body, warehouseId: wh || null, neededBy: kind === 'requisition' ? neededBy || null : null,
    })).data as { orders?: Array<{ orderNumber: string }>; id?: string; prNumber?: string },
    onSuccess: (d) => {
      queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
      if (kind === 'orders') {
        toast.success(t('mrp.ordersCreated', { count: d.orders?.length ?? 0, numbers: (d.orders ?? []).map((o) => o.orderNumber).join(', ') }));
        onDone();
      } else {
        toast.success(t('mrp.requisitionCreated', { number: d.prNumber }));
        onDone();
        navigate(`/purchase-requisitions?pr=${d.id}`);
      }
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const invalid = body.some((l) => !(l.quantity > 0)) || (kind === 'orders' && !wh);
  return (
    <Dialog open onOpenChange={(v) => !v && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t(kind === 'orders' ? 'mrp.ordersTitle' : 'mrp.requisitionTitle')}</DialogTitle>
          <DialogDescription>{t(kind === 'orders' ? 'mrp.ordersDescription' : 'mrp.requisitionDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <ul className="space-y-1 text-sm">
            {body.map((l, i) => {
              const row = lines.find((x) => x.row.itemId === l.itemId)!.row;
              return (
                <li key={`${l.itemId}-${i}`} className="flex justify-between gap-2">
                  <span>
                    {row.itemName}
                    {kind === 'orders' && l.plannedStart && (
                      <span className="block text-xs text-muted-foreground">{formatDate(l.plannedStart)} → {formatDate(l.plannedEnd)}</span>
                    )}
                  </span>
                  <span className="num font-medium">{qty(l.quantity)} {row.unit}</span>
                </li>
              );
            })}
          </ul>
          <Field label={t(kind === 'orders' ? 'order.warehouse' : 'mrp.destination')} required={kind === 'orders'}>
            {(control) => (
              <Select value={wh || NONE_VALUE} onValueChange={(v) => setWarehouseId(v === NONE_VALUE ? '' : v)}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  {kind === 'requisition' && <SelectItem value={NONE_VALUE}>{t('mrp.noDestination')}</SelectItem>}
                  {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          {kind === 'requisition' && (
            <Field label={t('mrp.neededBy')} hint={t('mrp.neededByHint')}><DateInput value={neededBy} onChange={setNeededBy} /></Field>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={invalid || save.isPending}>{t(kind === 'orders' ? 'mrp.confirmOrders' : 'mrp.confirmRequisition')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

/** Parameter perencanaan item: lead time beli & produksi, pesanan minimum, kelipatan. */
function PlanningDialog({ row, onClose }: { row: MrpRow; onClose: () => void }) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const { data } = useQuery({
    queryKey: ['manufacturing', 'mrp-item', row.itemId],
    queryFn: async () => (await api.get<{ purchaseLeadDays: number; productionLeadDays: number; minOrderQty: Num; orderMultiple: Num }>(
      `/mrp/items/${row.itemId}`)).data,
  });
  const [f, setF] = useState<{ purchaseLeadDays: string; productionLeadDays: string; minOrderQty: string; orderMultiple: string } | null>(null);
  if (data && f === null) {
    setF({
      purchaseLeadDays: String(data.purchaseLeadDays), productionLeadDays: String(data.productionLeadDays),
      minOrderQty: data.minOrderQty != null ? String(num(data.minOrderQty)) : '', orderMultiple: data.orderMultiple != null ? String(num(data.orderMultiple)) : '',
    });
  }
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async () => api.put(`/mrp/items/${row.itemId}`, {
      purchaseLeadDays: Number(f?.purchaseLeadDays || 0), productionLeadDays: Number(f?.productionLeadDays || 0),
      minOrderQty: f?.minOrderQty ? Number(f.minOrderQty) : null, orderMultiple: f?.orderMultiple ? Number(f.orderMultiple) : null,
    }),
    onSuccess: () => { toast.success(t('mrp.paramsSaved')); queryClient.invalidateQueries({ queryKey: ['manufacturing'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(v) => !v && !save.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('mrp.paramsTitle', { item: row.itemName })}</DialogTitle>
          <DialogDescription>{t('mrp.paramsDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {f && (
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label={t('mrp.purchaseLead')}><NumberInput min={0} step={1} value={f.purchaseLeadDays} onChange={(e) => setF({ ...f, purchaseLeadDays: e.target.value })} /></Field>
              <Field label={t('mrp.productionLead')}><NumberInput min={0} step={1} value={f.productionLeadDays} onChange={(e) => setF({ ...f, productionLeadDays: e.target.value })} /></Field>
              <Field label={t('mrp.minOrderQty', { unit: row.unit })}><NumberInput min={0} step="any" value={f.minOrderQty} onChange={(e) => setF({ ...f, minOrderQty: e.target.value })} /></Field>
              <Field label={t('mrp.orderMultiple', { unit: row.unit })}><NumberInput min={0} step="any" value={f.orderMultiple} onChange={(e) => setF({ ...f, orderMultiple: e.target.value })} /></Field>
            </div>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
