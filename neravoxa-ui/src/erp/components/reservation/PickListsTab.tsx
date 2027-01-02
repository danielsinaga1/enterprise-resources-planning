/** Pick list: daftar, buat dari Sales Order, konfirmasi kuantitas terambil, cetak, dan jadikan Surat Jalan. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus, Printer } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { can } from '@/lib/permissions';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { labelPayload } from '../barcode/common';
import { qrSvg } from '../barcode/labels';
import { PICK_STATUSES, PICK_TONE, PL_BASE, errorMessage, num, qty, todayIso, useWarehouseOptions, type PickListDetail, type PickListRow } from './common';

const FILTERS = ['status'] as const;

export default function PickListsTab({ canEdit, openId, onOpen, createForSo }: {
  canEdit: boolean;
  openId: string | null;
  onOpen: (id: string | null) => void;
  /** Buka form buat pick list untuk SO ini (dari detail Sales Order). */
  createForSo?: string | null;
}) {
  const { t } = useTranslation('reservation');
  const list = useListState({ filters: FILTERS });
  const [creating, setCreating] = useState<boolean>(!!createForSo);
  const query = useQuery({
    queryKey: ['stock-reservations', 'pick-lists', list.params],
    queryFn: async () => (await api.get<Paginated<PickListRow>>(PL_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<PickListRow>[]>(() => [
    {
      id: 'number', header: t('pick.cols.number'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start gap-0.5">
          <DocumentLink onClick={() => onOpen(row.original.id)}>{row.original.pickNumber}</DocumentLink>
          <span className="text-xs text-muted-foreground">{formatDate(row.original.date)}</span>
        </div>
      ),
    },
    {
      id: 'so', header: t('pick.cols.salesOrder'),
      cell: ({ row }) => <div className="min-w-0"><span className="font-mono text-xs">{row.original.soNumber}</span>
        <span className="block text-sm">{row.original.customerName}</span></div>,
    },
    { id: 'wh', header: t('pick.cols.warehouse'), cell: ({ row }) => row.original.warehouseName },
    { id: 'lines', header: t('pick.cols.lines'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.lineCount}</span> },
    {
      id: 'status', header: t('common.status'),
      cell: ({ row }) => (
        <div className="flex flex-col items-start gap-0.5">
          <StatusBadge status={row.original.status} label={t(`pick.status.${row.original.status}`)} tone={PICK_TONE[row.original.status]} />
          {row.original.doNumber && <span className="font-mono text-xs text-muted-foreground">{row.original.doNumber}</span>}
        </div>
      ),
    },
  ], [t, onOpen]);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('pick.hint')}</p>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('pick.searchPlaceholder')}
        status={{ key: 'status', label: t('common.status'), allLabel: t('pick.allStatuses'),
          options: [{ value: 'active', label: t('pick.active') }, ...PICK_STATUSES.map((s) => ({ value: s, label: t(`pick.status.${s}`) }))] }}
        actions={canEdit ? <Button onClick={() => setCreating(true)}><Plus aria-hidden />{t('pick.create')}</Button> : undefined} />
      <DataTable {...listTableProps(list, query.data?.total)} label={t('pick.tableLabel')} itemLabel={t('pick.itemLabel')} columns={columns}
        data={query.data?.data} getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
        onRowClick={(r) => onOpen(r.id)} empty={{ title: t('pick.empty.title'), description: t('pick.empty.description') }} />
      {creating && <CreatePickListDialog initialSoId={createForSo ?? ''} onClose={() => setCreating(false)} onCreated={(id) => { setCreating(false); onOpen(id); }} />}
      {openId && <PickListDialog id={openId} canEdit={canEdit} onClose={() => onOpen(null)} />}
    </div>
  );
}

function useOpenSalesOrders() {
  return useQuery({
    queryKey: ['sales-orders', 'pick-options'],
    queryFn: async () => {
      const rows: Array<{ id: string; soNumber: string; status: string; customer?: { name: string } | null }> = [];
      for (const status of ['Submitted', 'PartiallyDelivered']) {
        const res = await api.get('/sales-orders', { params: { status, limit: 200 } });
        rows.push(...((res.data.data ?? res.data) as typeof rows));
      }
      return rows.map((so) => ({ value: so.id, label: `${so.soNumber} · ${so.customer?.name ?? ''}` }));
    },
  });
}

function CreatePickListDialog({ initialSoId, onClose, onCreated }: { initialSoId: string; onClose: () => void; onCreated: (id: string) => void }) {
  const { t } = useTranslation('reservation');
  const queryClient = useQueryClient();
  const { data: orders } = useOpenSalesOrders();
  const { data: warehouses } = useWarehouseOptions();
  const [f, setF] = useState({ salesOrderId: initialSoId, warehouseId: '', date: todayIso(), notes: '' });
  const [error, setError] = useState('');
  const warehouseId = f.warehouseId || warehouses?.find((w) => w.isDefault)?.id || '';
  const create = useMutation({
    mutationFn: async () => (await api.post<PickListDetail>(PL_BASE, { ...f, warehouseId, notes: f.notes.trim() || null })).data,
    onSuccess: (pl) => { toast.success(t('pick.created', { number: pl.pickNumber })); queryClient.invalidateQueries({ queryKey: ['stock-reservations'] }); onCreated(pl.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !create.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('pick.create')}</DialogTitle>
          <DialogDescription>{t('pick.createDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <ComboboxField label={t('pick.cols.salesOrder')} required value={f.salesOrderId} options={orders ?? []}
            onChange={(v) => setF({ ...f, salesOrderId: v })} placeholder={t('pick.soPlaceholder')} />
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('pick.cols.warehouse')} required>
              {(control) => (
                <Select value={warehouseId} onValueChange={(v) => setF({ ...f, warehouseId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('reserve.warehousePlaceholder')} /></SelectTrigger>
                  <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.id} value={w.id}>{w.name}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('pick.date')}><DateInput value={f.date} onChange={(v) => setF({ ...f, date: v })} /></Field>
          </div>
          <Field label={t('pick.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={create.isPending || !f.salesOrderId || !warehouseId}>{create.isPending ? t('common.saving') : t('pick.create')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c] as string));
}

/** Cetak pick list lewat iframe tersembunyi (tanpa bilah navigasi aplikasi). */
async function printPickList(pl: PickListDetail, t: (k: string, o?: Record<string, unknown>) => string) {
  const qr = await qrSvg(labelPayload.pick(pl.id));
  const rows = pl.lines.map((l) => `<tr><td>${l.lineNo}</td><td>${escapeHtml(l.itemCode)}</td><td>${escapeHtml(l.itemName)}</td>`
    + `<td class="r">${escapeHtml(qty(l.quantity))} ${escapeHtml(l.unit)}</td><td>${escapeHtml(l.locationHint ?? '')}</td><td class="box"></td></tr>`).join('');
  const html = `<!doctype html><html><head><meta charset="utf-8"><title>${escapeHtml(pl.pickNumber)}</title><style>
    body{font:12px system-ui,sans-serif;margin:24px;color:#111}h1{font-size:18px;margin:0 0 4px}p{margin:2px 0}
    table{width:100%;border-collapse:collapse;margin-top:12px}th,td{border:1px solid #999;padding:6px;text-align:left;vertical-align:top}
    th{background:#eee}.r{text-align:right}.box{width:90px}.sign{display:flex;gap:48px;margin-top:40px}.sign div{border-top:1px solid #999;padding-top:4px;width:180px}
    .qr{float:right;width:88px;height:88px}.qr svg{width:100%;height:100%}table{clear:both}
    </style></head><body><div class="qr">${qr}</div><h1>${escapeHtml(t('pick.print.title'))} ${escapeHtml(pl.pickNumber)}</h1>
    <p>${escapeHtml(t('pick.cols.salesOrder'))}: ${escapeHtml(pl.soNumber)} · ${escapeHtml(pl.customerName)}</p>
    <p>${escapeHtml(t('pick.cols.warehouse'))}: ${escapeHtml(pl.warehouseName)} · ${escapeHtml(formatDate(pl.date))}</p>
    ${pl.notes ? `<p>${escapeHtml(pl.notes)}</p>` : ''}
    <table><thead><tr><th>#</th><th>${escapeHtml(t('pick.print.code'))}</th><th>${escapeHtml(t('pick.lines.item'))}</th><th class="r">${escapeHtml(t('pick.lines.quantity'))}</th>
    <th>${escapeHtml(t('pick.lines.location'))}</th><th>${escapeHtml(t('pick.lines.picked'))}</th></tr></thead><tbody>${rows}</tbody></table>
    <div class="sign"><div>${escapeHtml(t('pick.print.picker'))}</div><div>${escapeHtml(t('pick.print.checker'))}</div></div></body></html>`;
  const frame = document.createElement('iframe');
  frame.style.position = 'fixed';
  frame.style.width = '0';
  frame.style.height = '0';
  frame.style.border = '0';
  document.body.appendChild(frame);
  const doc = frame.contentWindow?.document;
  if (!doc) return;
  doc.open();
  doc.write(html);
  doc.close();
  setTimeout(() => {
    frame.contentWindow?.focus();
    frame.contentWindow?.print();
    setTimeout(() => frame.remove(), 1000);
  }, 100);
}

function PickListDialog({ id, canEdit, onClose }: { id: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('reservation');
  const queryClient = useQueryClient();
  const { data: pl, isLoading } = useQuery({
    queryKey: ['stock-reservations', 'pick-list', id],
    queryFn: async () => (await api.get<PickListDetail>(`${PL_BASE}/${id}`)).data,
  });
  const [picked, setPicked] = useState<Record<string, string>>({});
  const [loadedId, setLoadedId] = useState('');
  const [deliver, setDeliver] = useState<null | { date: string; nomorMobil: string; driverName: string; recipientName: string }>(null);
  const [cancelReason, setCancelReason] = useState<string | null>(null);
  const [error, setError] = useState('');
  if (pl && loadedId !== `${pl.id}:${pl.status}`) {
    setLoadedId(`${pl.id}:${pl.status}`);
    setPicked(Object.fromEntries(pl.lines.map((l) => [l.id, String(l.pickedQty != null ? num(l.pickedQty) : num(l.quantity))])));
  }
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['stock-reservations'] });
    queryClient.invalidateQueries({ queryKey: ['sales-orders'] });
    queryClient.invalidateQueries({ queryKey: ['sales-order'] });
    queryClient.invalidateQueries({ queryKey: ['delivery-orders'] });
  };
  const onErr = (err: unknown) => setError(errorMessage(err, t('common.failed')));
  const savePicked = useMutation({
    mutationFn: () => api.put(`${PL_BASE}/${id}/picked`, { lines: (pl?.lines ?? []).map((l) => ({ id: l.id, pickedQty: Number(picked[l.id] || 0) })) }),
    onSuccess: () => { toast.success(t('pick.pickedSaved')); refresh(); setError(''); },
    onError: onErr,
  });
  const reopen = useMutation({ mutationFn: () => api.post(`${PL_BASE}/${id}/reopen`), onSuccess: () => { refresh(); setError(''); }, onError: onErr });
  const doDeliver = useMutation({
    mutationFn: async () => (await api.post<PickListDetail>(`${PL_BASE}/${id}/deliver`, deliver)).data,
    onSuccess: (res) => { toast.success(t('pick.delivered', { number: res.deliveryOrder?.doNumber ?? res.doNumber })); setDeliver(null); refresh(); setError(''); },
    onError: onErr,
  });
  const cancel = useMutation({
    mutationFn: () => api.post(`${PL_BASE}/${id}/cancel`, { reason: cancelReason }),
    onSuccess: () => { toast.success(t('pick.cancelled')); setCancelReason(null); refresh(); setError(''); },
    onError: onErr,
  });
  const busy = savePicked.isPending || reopen.isPending || doDeliver.isPending || cancel.isPending;
  const editable = canEdit && (pl?.status === 'Open');
  const canDeliver = canEdit && pl?.status === 'Picked' && can('delivery_order', 'edit');

  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">
            {pl?.pickNumber ?? t('pick.loading')}
            {pl && <StatusBadge status={pl.status} label={t(`pick.status.${pl.status}`)} tone={PICK_TONE[pl.status]} />}
          </DialogTitle>
          <DialogDescription>
            {pl ? `${pl.soNumber} · ${pl.customerName} · ${pl.warehouseName} · ${formatDate(pl.date)}` : ' '}
          </DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {pl?.doNumber && <p className="rounded-md bg-success-subtle px-3 py-2 text-sm text-success-text">{t('pick.doLinked', { number: pl.doNumber })}</p>}
          {pl?.cancelReason && <p className="rounded-md bg-muted px-3 py-2 text-sm">{t('pick.cancelReason', { reason: pl.cancelReason })}</p>}
          <ScrollRegion label={t('pick.lines.label')} className="border border-border">
            <table className="w-full min-w-[680px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('pick.lines.item')}</th>
                  <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('pick.lines.location')}</th>
                  <th className="px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('pick.lines.quantity')}</th>
                  <th className="px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('pick.lines.reserved')}</th>
                  <th className="w-36 px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('pick.lines.picked')}</th>
                </tr>
              </thead>
              <tbody>
                {(pl?.lines ?? []).map((l) => (
                  <tr key={l.id} className="border-t border-border align-top">
                    <td className="px-2 py-1.5">{l.itemName}<span className="block text-xs text-muted-foreground">{l.itemCode}</span></td>
                    <td className="px-2 py-1.5 text-xs">{l.locationHint ?? <span className="text-muted-foreground">{t('pick.lines.noLocation')}</span>}</td>
                    <td className="num px-2 py-1.5 text-right">{qty(l.quantity)} {l.unit}</td>
                    <td className="num px-2 py-1.5 text-right">{num(l.reservedQty) ? qty(l.reservedQty) : '—'}</td>
                    <td className="px-2 py-1.5 text-right">
                      {editable ? (
                        <NumberInput aria-label={t('pick.lines.pickedFor', { name: l.itemName })} min={0} max={num(l.quantity)} step="any" className="num text-right"
                          value={picked[l.id] ?? ''} onChange={(e) => setPicked((p) => ({ ...p, [l.id]: e.target.value }))} />
                      ) : <span className="num">{l.pickedQty != null ? qty(l.pickedQty) : '—'}</span>}
                    </td>
                  </tr>
                ))}
                {!isLoading && (pl?.lines.length ?? 0) === 0 && <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">—</td></tr>}
              </tbody>
            </table>
          </ScrollRegion>
          {deliver && (
            <section aria-label={t('pick.deliverTitle')} className="space-y-3 rounded-md border border-primary/30 bg-primary-subtle/30 p-3">
              <p className="text-sm font-medium">{t('pick.deliverTitle')}</p>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <Field label={t('pick.date')}><DateInput value={deliver.date} onChange={(v) => setDeliver({ ...deliver, date: v })} /></Field>
                <Field label={t('pick.vehicle')}><Input value={deliver.nomorMobil} onChange={(e) => setDeliver({ ...deliver, nomorMobil: e.target.value })} /></Field>
                <Field label={t('pick.driver')}><Input value={deliver.driverName} onChange={(e) => setDeliver({ ...deliver, driverName: e.target.value })} /></Field>
                <Field label={t('pick.recipient')}><Input value={deliver.recipientName} onChange={(e) => setDeliver({ ...deliver, recipientName: e.target.value })} /></Field>
              </div>
            </section>
          )}
          {cancelReason !== null && (
            <Field label={t('pick.cancelReasonLabel')} required>
              <Input value={cancelReason} onChange={(e) => setCancelReason(e.target.value)} />
            </Field>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {pl && <Button variant="ghost" className="mr-auto" onClick={() => void printPickList(pl, t)}><Printer aria-hidden />{t('pick.print.button')}</Button>}
          {canEdit && pl && (pl.status === 'Open' || pl.status === 'Picked') && cancelReason === null && !deliver && (
            <Button variant="ghost" className="text-danger-text" onClick={() => setCancelReason('')} disabled={busy}>{t('pick.cancel')}</Button>
          )}
          {cancelReason !== null && (
            <>
              <Button variant="outline" onClick={() => setCancelReason(null)} disabled={busy}>{t('common.back')}</Button>
              <Button variant="destructive" onClick={() => cancel.mutate()} disabled={busy || cancelReason.trim().length < 3}>{t('pick.cancelConfirm')}</Button>
            </>
          )}
          {cancelReason === null && editable && (
            <Button onClick={() => savePicked.mutate()} disabled={busy}>{savePicked.isPending ? t('common.saving') : t('pick.savePicked')}</Button>
          )}
          {cancelReason === null && canEdit && pl?.status === 'Picked' && !deliver && (
            <Button variant="outline" onClick={() => reopen.mutate()} disabled={busy}>{t('pick.reopen')}</Button>
          )}
          {cancelReason === null && canDeliver && !deliver && (
            <Button onClick={() => setDeliver({ date: todayIso(), nomorMobil: '', driverName: '', recipientName: '' })} disabled={busy}>{t('pick.deliver')}</Button>
          )}
          {deliver && (
            <>
              <Button variant="outline" onClick={() => setDeliver(null)} disabled={busy}>{t('common.back')}</Button>
              <Button onClick={() => doDeliver.mutate()} disabled={busy}>{doDeliver.isPending ? t('common.saving') : t('pick.deliverConfirm')}</Button>
            </>
          )}
          {!canEdit && <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
