/**
 * Perencanaan kebutuhan bahan (MRP) bertingkat: permintaan (sisa SO, kebutuhan SPK terbuka, turunan dari rencana
 * produksi, stok minimum) dikurangi pasokan (stok, SPK, PO, SPP terbuka). Item ber-BOM → saran SPK, lainnya → saran SPP.
 * Saran terpilih bisa langsung dijadikan SPK Draft atau satu SPP Draft.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, ClipboardPen, Factory, RefreshCw } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDateTime } from '@/lib/format';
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
  averageCost: Num;
  suggestedValue: Num;
}

interface MrpResult {
  rows: MrpRow[];
  warnings: string[];
  generatedAt: string;
  summary: { produce: number; buy: number; buyValue: Num };
}

const ACTION_TONE = { Produce: 'primary', Buy: 'info', None: 'neutral' } as const;

export default function MrpTab({ canEdit, canRequisition }: { canEdit: boolean; canRequisition: boolean }) {
  const { t } = useTranslation('manufacturing');
  const [includeSales, setIncludeSales] = useState(true);
  const [includeSafety, setIncludeSafety] = useState(true);
  const [actionOnly, setActionOnly] = useState(true);
  const [selected, setSelected] = useState<Record<string, string>>({});
  const [dialog, setDialog] = useState<'orders' | 'requisition' | null>(null);
  const query = useQuery({
    queryKey: ['manufacturing', 'mrp', includeSales, includeSafety],
    queryFn: async () => (await api.get<MrpResult>('/mrp', { params: { includeSales, includeSafety } })).data,
  });
  const rows = useMemo(() => (query.data?.rows ?? []).filter((r) => !actionOnly || r.action !== 'None'), [query.data, actionOnly]);
  const pick = (r: MrpRow, on: boolean) => setSelected((prev) => {
    const next = { ...prev };
    if (on) next[r.itemId] = String(num(r.suggestedQty));
    else delete next[r.itemId];
    return next;
  });
  const chosen = (action: Action) => (query.data?.rows ?? []).filter((r) => r.action === action && selected[r.itemId] !== undefined)
    .map((r) => ({ row: r, quantity: Number(selected[r.itemId]) }));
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
        <StatCard label={t('mrp.cards.buy')} loading={query.isLoading} value={query.data ? String(query.data.summary.buy) : '—'} />
        <StatCard label={t('mrp.cards.buyValue')} loading={query.isLoading} value={query.data ? money(query.data.summary.buyValue) : '—'} />
        <StatCard label={t('mrp.cards.generatedAt')} loading={query.isLoading} value={query.data ? formatDateTime(query.data.generatedAt) : '—'} />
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
              <th className={`${th} text-right`}>{t('mrp.cols.net')}</th>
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
                    </span>
                  </td>
                  <td className="px-2 py-1.5">
                    <StatusBadge status={r.action} label={t(`mrp.actions.${r.action}`)} tone={ACTION_TONE[r.action]} />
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
                  <td className={cn(td, num(r.net) > 0 ? 'font-medium text-danger-text' : 'text-muted-foreground')}>{qty(r.net)}</td>
                  <td className={td}>
                    {on ? (
                      <NumberInput className="ml-auto w-28" min={0} step="any" value={selected[r.itemId]}
                        aria-label={t('mrp.qtyFor', { item: r.itemName })}
                        onChange={(e) => setSelected((prev) => ({ ...prev, [r.itemId]: e.target.value }))} />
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

      {dialog === 'orders' && (
        <FollowUpDialog kind="orders" lines={produce} onClose={() => setDialog(null)} onDone={() => { setSelected({}); setDialog(null); }} />
      )}
      {dialog === 'requisition' && (
        <FollowUpDialog kind="requisition" lines={buy} onClose={() => setDialog(null)} onDone={() => { setSelected({}); setDialog(null); }} />
      )}
    </div>
  );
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

/** SPK Draft per saran produksi, atau satu SPP Draft dari saran beli. */
function FollowUpDialog({ kind, lines, onClose, onDone }: {
  kind: 'orders' | 'requisition';
  lines: Array<{ row: MrpRow; quantity: number }>;
  onClose: () => void;
  onDone: () => void;
}) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState('');
  const [plannedStart, setPlannedStart] = useState('');
  const [plannedEnd, setPlannedEnd] = useState('');
  const [error, setError] = useState('');
  const wh = warehouseId || (kind === 'orders' ? (warehouses?.find((w) => w.isDefault) ?? warehouses?.[0])?.value ?? '' : '');
  const save = useMutation({
    mutationFn: async () => {
      const body = {
        lines: lines.map((l) => ({ itemId: l.row.itemId, quantity: l.quantity, bomId: l.row.bomId })),
        warehouseId: wh || null,
        plannedStart: plannedStart || null,
        plannedEnd: plannedEnd || null,
        neededBy: plannedStart || null,
      };
      return (await api.post(kind === 'orders' ? '/mrp/orders' : '/mrp/requisition', body)).data as
        { orders?: Array<{ orderNumber: string }>; id?: string; prNumber?: string };
    },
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
  const invalid = lines.some((l) => !(l.quantity > 0)) || (kind === 'orders' && !wh) || (!!plannedStart && !!plannedEnd && plannedEnd < plannedStart);
  return (
    <Dialog open onOpenChange={(v) => !v && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t(kind === 'orders' ? 'mrp.ordersTitle' : 'mrp.requisitionTitle')}</DialogTitle>
          <DialogDescription>{t(kind === 'orders' ? 'mrp.ordersDescription' : 'mrp.requisitionDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <ul className="space-y-1 text-sm">
            {lines.map((l) => (
              <li key={l.row.itemId} className="flex justify-between gap-2">
                <span>{l.row.itemName}{l.row.bomLabel && kind === 'orders' ? <span className="text-xs text-muted-foreground"> · {l.row.bomLabel}</span> : null}</span>
                <span className="num font-medium">{qty(l.quantity)} {l.row.unit}</span>
              </li>
            ))}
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
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t(kind === 'orders' ? 'order.plannedStart' : 'mrp.neededBy')}><DateInput value={plannedStart} onChange={setPlannedStart} /></Field>
            {kind === 'orders' && <Field label={t('order.plannedEnd')}><DateInput value={plannedEnd} onChange={setPlannedEnd} /></Field>}
          </div>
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
