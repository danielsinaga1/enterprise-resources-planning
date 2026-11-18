/** Barang yang dilacak per nomor seri: pengaturan (tanggal mulai, garansi, awalan) dan saldo awal per gudang. */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions, useWarehouseOptions } from '../toll/common';
import { SN_BASE, duplicateSerials, errorMessage, parseSerials, type OpeningInfo, type TrackedItem } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export default function ItemsTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('serial');
  const { data: items, isLoading } = useQuery({
    queryKey: ['serial', 'items'],
    queryFn: async () => (await api.get<TrackedItem[]>(`${SN_BASE}/items`)).data,
  });
  const [editing, setEditing] = useState<TrackedItem | 'new' | null>(null);
  const [opening, setOpening] = useState<TrackedItem | null>(null);
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <p className="max-w-3xl text-sm text-muted-foreground">{t('items.hint')}</p>
        {canEdit && <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('items.add')}</Button>}
      </div>
      <ScrollRegion label={t('items.tableLabel')} className="relative rounded-md border border-border">
        <table className="w-full min-w-[760px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('items.cols.item')}</th>
              <th className={`${th} text-left`}>{t('items.cols.since')}</th>
              <th className={`${th} text-left`}>{t('items.cols.warranty')}</th>
              <th className={`${th} text-right`}>{t('items.cols.stock')}</th>
              <th className={`${th} text-right`}>{t('items.cols.inStock')}</th>
              <th className={`${th} text-right`}>{t('items.cols.pending')}</th>
              <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
            </tr>
          </thead>
          <tbody>
            {(items ?? []).map((it) => {
              const gap = Number(it.stock ?? 0) - it.inStock;
              return (
                <tr key={it.itemId} className={cn('border-t border-border', !it.trackSerial && 'text-muted-foreground')}>
                  <td className="px-2 py-1.5">
                    <p className="font-medium">{it.itemName}</p>
                    <p className="text-xs text-muted-foreground">{it.itemCode}{it.serialPrefix ? ` · ${t('items.prefix', { prefix: it.serialPrefix })}` : ''}</p>
                  </td>
                  <td className="whitespace-nowrap px-2 py-1.5">{it.trackSerial ? formatDate(it.trackedSince) : t('items.off')}</td>
                  <td className="px-2 py-1.5">{it.warrantyMonths != null ? t('items.months', { count: it.warrantyMonths }) : '—'}</td>
                  <td className="num px-2 py-1.5 text-right">{formatNumber(it.stock, { maxDecimals: 3 })} {it.unit}</td>
                  <td className="num px-2 py-1.5 text-right">
                    {it.inStock}
                    {it.trackSerial && Math.abs(gap) >= 0.0005 && <span className="block text-xs text-warning-text">{t('items.gap', { gap: formatNumber(gap, { maxDecimals: 3 }) })}</span>}
                  </td>
                  <td className="num px-2 py-1.5 text-right">{it.pendingIn + it.pendingOut > 0
                    ? t('items.pendingCount', { in: it.pendingIn, out: it.pendingOut }) : '—'}</td>
                  <td className="whitespace-nowrap px-2 py-1.5 text-right">
                    {canEdit && it.trackSerial && <Button variant="outline" size="sm" onClick={() => setOpening(it)}>{t('items.opening')}</Button>}
                    {canEdit && (
                      <Button variant="ghost" size="icon-sm" className="ml-1" aria-label={t('items.editFor', { item: it.itemName })} onClick={() => setEditing(it)}>
                        <Pencil aria-hidden />
                      </Button>
                    )}
                  </td>
                </tr>
              );
            })}
            {!isLoading && (items?.length ?? 0) === 0 && (
              <tr><td colSpan={7} className="px-2 py-8 text-center text-muted-foreground">{t('items.empty')}</td></tr>
            )}
          </tbody>
        </table>
      </ScrollRegion>
      {editing && <ItemDialog item={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
      {opening && <OpeningDialog item={opening} onClose={() => setOpening(null)} />}
    </div>
  );
}

function ItemDialog({ item, onClose }: { item: TrackedItem | null; onClose: () => void }) {
  const { t } = useTranslation('serial');
  const queryClient = useQueryClient();
  const { data: options } = useInventoryItemOptions(!item);
  const [f, setF] = useState({
    itemId: item?.itemId ?? '', trackSerial: item?.trackSerial ?? true, trackedSince: item?.trackedSince ?? todayIso(),
    warrantyMonths: item?.warrantyMonths != null ? String(item.warrantyMonths) : '', serialPrefix: item?.serialPrefix ?? '',
  });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.put(`${SN_BASE}/items/${f.itemId}`, {
      trackSerial: f.trackSerial, trackedSince: f.trackedSince, warrantyMonths: f.warrantyMonths === '' ? null : Number(f.warrantyMonths),
      serialPrefix: f.serialPrefix || null,
    }),
    onSuccess: () => { toast.success(t('items.saved')); queryClient.invalidateQueries({ queryKey: ['serial'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{item ? t('items.editTitle', { item: item.itemName }) : t('items.add')}</DialogTitle>
          <DialogDescription>{t('items.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {!item && (
            <ComboboxField label={t('items.cols.item')} required value={f.itemId} onChange={(v) => setF({ ...f, itemId: v })}
              options={(options ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('items.itemPlaceholder')} />
          )}
          <label className="flex items-center gap-2 text-sm">
            <Checkbox checked={f.trackSerial} onCheckedChange={(v) => setF({ ...f, trackSerial: v === true })} />
            {t('items.trackLabel')}
          </label>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('items.cols.since')} required hint={t('items.sinceHint')}>
              <DateInput value={f.trackedSince} onChange={(v) => setF({ ...f, trackedSince: v })} />
            </Field>
            <Field label={t('items.warrantyLabel')} hint={t('items.warrantyHint')}>
              <NumberInput min={0} max={600} step={1} value={f.warrantyMonths} onChange={(e) => setF({ ...f, warrantyMonths: e.target.value })} />
            </Field>
          </div>
          <Field label={t('items.prefixLabel')} hint={t('items.prefixHint')}>
            <Input value={f.serialPrefix} maxLength={20} className="font-mono" onChange={(e) => setF({ ...f, serialPrefix: e.target.value })} />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.itemId || !f.trackedSince || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function OpeningDialog({ item, onClose }: { item: TrackedItem; onClose: () => void }) {
  const { t } = useTranslation('serial');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState('');
  const whId = warehouseId || warehouses?.find((w) => w.isDefault)?.value || warehouses?.[0]?.value || '';
  const [text, setText] = useState('');
  const [error, setError] = useState('');
  const { data: info } = useQuery({
    queryKey: ['serial', 'opening', item.itemId, whId],
    queryFn: async () => (await api.get<OpeningInfo>(`${SN_BASE}/opening`, { params: { itemId: item.itemId, warehouseId: whId } })).data,
    enabled: !!whId,
  });
  const typed = parseSerials(text);
  const dups = duplicateSerials(typed);
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['serial'] });
  const save = useMutation({
    mutationFn: () => api.post(`${SN_BASE}/opening`, { itemId: item.itemId, warehouseId: whId, serials: typed }),
    onSuccess: () => { toast.success(t('opening.saved', { count: typed.length })); setText(''); setError(''); refresh(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: (eventId: string) => api.delete(`${SN_BASE}/events/${eventId}`),
    onSuccess: () => { toast.success(t('assign.removed')); setError(''); refresh(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const available = info?.available ?? 0;
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('opening.title', { item: item.itemName })}</DialogTitle>
          <DialogDescription>{t('opening.description', { date: formatDate(item.trackedSince) })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('common.warehouse')} required>
            {(control) => (
              <Select value={whId} onValueChange={setWarehouseId}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>{(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}</SelectContent>
              </Select>
            )}
          </Field>
          {info && (
            <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">
              {t('opening.summary', { stock: formatNumber(info.stockAtStart, { maxDecimals: 3 }), unit: info.unit, date: formatDate(info.trackedSince),
                opened: info.opened, available })}
            </p>
          )}
          {available > 0 && (
            <Field label={t('assign.serialsLabel')} hint={dups.length ? undefined : t('assign.serialsHint', { count: typed.length, remaining: available })}
              error={dups.length ? t('assign.duplicates', { serials: dups.join(', ') }) : typed.length > available ? t('assign.tooMany', { remaining: available }) : undefined}>
              <Textarea rows={5} className="font-mono" value={text} onChange={(e) => setText(e.target.value)} placeholder={t('assign.serialsPlaceholder')} />
            </Field>
          )}
          {(info?.rows.length ?? 0) > 0 && (
            <section aria-label={t('opening.registered')} className="space-y-1.5">
              <p className="text-sm font-medium">{t('opening.registered')}</p>
              <ul className="flex flex-wrap gap-1.5">
                {info!.rows.map((r) => (
                  <li key={r.eventId} className={cn('inline-flex items-center gap-1 rounded-md border border-border py-0.5 pl-2 pr-1 font-mono text-xs',
                    r.inStock ? 'bg-muted/40' : 'text-muted-foreground')}>
                    {r.serialNo}
                    {r.inStock ? (
                      <button type="button" className="rounded p-0.5 text-muted-foreground hover:bg-muted hover:text-foreground disabled:opacity-50"
                        aria-label={t('assign.removeOne', { serial: r.serialNo })} disabled={remove.isPending} onClick={() => remove.mutate(r.eventId)}>
                        <Trash2 className="size-3.5" aria-hidden />
                      </button>
                    ) : <span className="pr-1 font-sans">{t('opening.moved')}</span>}
                  </li>
                ))}
              </ul>
            </section>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.close')}</Button>
          {available > 0 && (
            <Button onClick={() => save.mutate()} disabled={typed.length === 0 || typed.length > available || dups.length > 0 || save.isPending}>
              {t('opening.save', { count: typed.length })}
            </Button>
          )}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
