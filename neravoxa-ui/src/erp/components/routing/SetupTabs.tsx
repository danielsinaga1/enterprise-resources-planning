/** Master pusat kerja dan kalender hari libur/perawatan. */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DateInput, Field } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { NONE_VALUE, dialogShellClass } from '../sales/dialog-classes-b';
import { useCostCenters } from '../costing/common';
import { RT_BASE, WEEKDAYS, addDays, errorMessage, hours, todayIso, useWorkCenters, type Downtime, type WorkCenter } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

export function CentersTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('routing');
  const queryClient = useQueryClient();
  const { data: centers, isLoading } = useWorkCenters(false);
  const [editing, setEditing] = useState<WorkCenter | 'new' | null>(null);
  const [deleting, setDeleting] = useState<WorkCenter | null>(null);
  const remove = useMutation({
    mutationFn: (id: string) => api.delete(`${RT_BASE}/work-centers/${id}`),
    onSuccess: () => { toast.success(t('centers.deleted')); setDeleting(null); queryClient.invalidateQueries({ queryKey: ['routing'] }); },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setDeleting(null); },
  });
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <p className="max-w-3xl text-sm text-muted-foreground">{t('centers.hint')}</p>
        {canEdit && <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('centers.add')}</Button>}
      </div>
      <ScrollRegion label={t('centers.tableLabel')} className="relative rounded-md border border-border">
        <table className="w-full min-w-[760px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('centers.cols.center')}</th>
              <th className={`${th} text-left`}>{t('centers.cols.days')}</th>
              <th className={`${th} text-right`}>{t('centers.cols.capacity')}</th>
              <th className={`${th} text-right`}>{t('centers.cols.rate')}</th>
              <th className={`${th} text-right`}>{t('centers.cols.open')}</th>
              <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
            </tr>
          </thead>
          <tbody>
            {(centers ?? []).map((w) => (
              <tr key={w.id} className={cn('border-t border-border', !w.isActive && 'text-muted-foreground')}>
                <td className="px-2 py-1.5">
                  <p className="font-medium">{w.code} · {w.name}</p>
                  <p className="text-xs text-muted-foreground">
                    {[w.costCenterName && t('centers.costCenter', { name: w.costCenterName }), !w.isActive && t('centers.inactive'),
                      w.routingCount > 0 && t('centers.routings', { count: w.routingCount })].filter(Boolean).join(' · ')}
                  </p>
                </td>
                <td className="px-2 py-1.5">{WEEKDAYS.filter((_, i) => w.workingDays[i] === '1').map((d) => t(`weekdays.${d}`)).join(', ')}</td>
                <td className="num px-2 py-1.5 text-right">{t('centers.capacityValue', { hours: hours(w.dailyCapacity) })}
                  <span className="block text-xs text-muted-foreground">{t('centers.capacityFormula', { h: hours(w.hoursPerDay), u: w.units,
                    e: formatNumber(w.efficiencyPct, { maxDecimals: 1 }) })}</span></td>
                <td className="num px-2 py-1.5 text-right">{formatRupiah(w.hourlyCost)}</td>
                <td className="num px-2 py-1.5 text-right">{t('centers.hoursValue', { hours: hours(w.openHours) })}</td>
                <td className="whitespace-nowrap px-2 py-1.5 text-right">
                  {canEdit && (
                    <>
                      <Button variant="ghost" size="icon-sm" aria-label={t('centers.editFor', { code: w.code })} onClick={() => setEditing(w)}><Pencil aria-hidden /></Button>
                      <Button variant="ghost" size="icon-sm" aria-label={t('centers.deleteFor', { code: w.code })} onClick={() => setDeleting(w)}><Trash2 aria-hidden /></Button>
                    </>
                  )}
                </td>
              </tr>
            ))}
            {!isLoading && (centers?.length ?? 0) === 0 && <tr><td colSpan={6} className="px-2 py-8 text-center text-muted-foreground">{t('centers.empty')}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
      {editing && <CenterDialog center={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
      <ConfirmDialog open={!!deleting} onOpenChange={(o) => !o && setDeleting(null)} tone="danger" title={t('centers.deleteTitle')}
        description={deleting ? t('centers.deleteDescription', { code: deleting.code }) : undefined} confirmLabel={t('common.delete')}
        loading={remove.isPending} onConfirm={() => (deleting ? remove.mutateAsync(deleting.id) : undefined)} />
    </div>
  );
}

function CenterDialog({ center, onClose }: { center: WorkCenter | null; onClose: () => void }) {
  const { t } = useTranslation('routing');
  const queryClient = useQueryClient();
  const { data: costCenters } = useCostCenters(true);
  const [f, setF] = useState({
    code: center?.code ?? '', name: center?.name ?? '', hoursPerDay: String(center?.hoursPerDay ?? 8), units: String(center?.units ?? 1),
    efficiencyPct: String(center?.efficiencyPct ?? 100), workingDays: center?.workingDays ?? '1111100', hourlyCost: String(center?.hourlyCost ?? 0),
    costCenterId: center?.costCenterId ?? '', isActive: center?.isActive ?? true, notes: center?.notes ?? '',
  });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, hoursPerDay: Number(f.hoursPerDay), units: Number(f.units), efficiencyPct: Number(f.efficiencyPct),
        hourlyCost: Number(f.hourlyCost || 0), costCenterId: f.costCenterId || null, notes: f.notes || null };
      return center ? api.put(`${RT_BASE}/work-centers/${center.id}`, body) : api.post(`${RT_BASE}/work-centers`, body);
    },
    onSuccess: () => { toast.success(t('centers.saved')); queryClient.invalidateQueries({ queryKey: ['routing'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const toggleDay = (i: number) => setF({ ...f, workingDays: f.workingDays.split('').map((c, j) => (j === i ? (c === '1' ? '0' : '1') : c)).join('') });
  const daily = Number(f.hoursPerDay || 0) * Number(f.units || 0) * Number(f.efficiencyPct || 0) / 100;
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{center ? t('centers.editTitle', { code: center.code }) : t('centers.add')}</DialogTitle>
          <DialogDescription>{t('centers.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('centers.code')} required><Input value={f.code} maxLength={20} className="font-mono uppercase" onChange={(e) => setF({ ...f, code: e.target.value })} /></Field>
            <Field label={t('centers.name')} required className="sm:col-span-2"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
            <Field label={t('centers.hoursPerDay')} required><NumberInput min={0} max={24} step="any" value={f.hoursPerDay} onChange={(e) => setF({ ...f, hoursPerDay: e.target.value })} /></Field>
            <Field label={t('centers.units')} required hint={t('centers.unitsHint')}><NumberInput min={1} max={100} step={1} value={f.units} onChange={(e) => setF({ ...f, units: e.target.value })} /></Field>
            <Field label={t('centers.efficiency')} required><NumberInput min={1} max={200} step="any" value={f.efficiencyPct} onChange={(e) => setF({ ...f, efficiencyPct: e.target.value })} /></Field>
          </div>
          <fieldset className="space-y-1.5">
            <legend className="text-sm font-medium">{t('centers.workingDays')}</legend>
            <div className="flex flex-wrap gap-3">
              {WEEKDAYS.map((d, i) => (
                <label key={d} className="flex items-center gap-1.5 text-sm">
                  <Checkbox checked={f.workingDays[i] === '1'} onCheckedChange={() => toggleDay(i)} />{t(`weekdays.${d}`)}
                </label>
              ))}
            </div>
          </fieldset>
          <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('centers.dailyPreview', { hours: hours(daily) })}</p>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('centers.rate')} hint={t('centers.rateHint')}><NumberInput min={0} step="any" value={f.hourlyCost} onChange={(e) => setF({ ...f, hourlyCost: e.target.value })} /></Field>
            <Field label={t('centers.costCenterLabel')}>
              {(control) => (
                <Select value={f.costCenterId || NONE_VALUE} onValueChange={(v) => setF({ ...f, costCenterId: v === NONE_VALUE ? '' : v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('centers.noCostCenter')}</SelectItem>
                    {(costCenters ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <Field label={t('centers.notes')}><Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <label className="flex items-center gap-2 text-sm">
            <Checkbox checked={f.isActive} onCheckedChange={(v) => setF({ ...f, isActive: v === true })} />{t('centers.active')}
          </label>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.code.trim() || !f.name.trim() || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

export function CalendarTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('routing');
  const queryClient = useQueryClient();
  const { data: centers } = useWorkCenters(false);
  const { data: rows, isLoading } = useQuery({
    queryKey: ['routing', 'downtime'],
    queryFn: async () => (await api.get<Downtime[]>(`${RT_BASE}/downtime`)).data,
  });
  const [f, setF] = useState({ workCenterId: '', date: todayIso(), toDate: '', hours: '0', reason: '' });
  const [error, setError] = useState('');
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['routing'] });
  const save = useMutation({
    mutationFn: () => api.post(`${RT_BASE}/downtime`, { workCenterId: f.workCenterId || null, date: f.date, toDate: f.toDate || null,
      hours: Number(f.hours || 0), reason: f.reason || null }),
    onSuccess: () => { toast.success(t('calendar.saved')); setError(''); setF({ ...f, toDate: '', reason: '' }); refresh(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: (id: string) => api.delete(`${RT_BASE}/downtime/${id}`),
    onSuccess: () => { toast.success(t('calendar.deleted')); refresh(); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  return (
    <div className="space-y-4">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('calendar.hint')}</p>
      {canEdit && (
        <section aria-label={t('calendar.add')} className="space-y-3 rounded-md border border-border p-3">
          <p className="text-sm font-medium">{t('calendar.add')}</p>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-5">
            <Field label={t('common.workCenter')}>
              {(control) => (
                <Select value={f.workCenterId || NONE_VALUE} onValueChange={(v) => setF({ ...f, workCenterId: v === NONE_VALUE ? '' : v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('common.allWorkCenters')}</SelectItem>
                    {(centers ?? []).map((w) => <SelectItem key={w.id} value={w.id}>{w.code} · {w.name}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('calendar.date')} required><DateInput value={f.date} onChange={(v) => setF({ ...f, date: v })} /></Field>
            <Field label={t('calendar.toDate')} hint={t('calendar.toDateHint')}><DateInput value={f.toDate} onChange={(v) => setF({ ...f, toDate: v })} /></Field>
            <Field label={t('calendar.hours')} hint={t('calendar.hoursHint')}><NumberInput min={0} max={24} step="any" value={f.hours} onChange={(e) => setF({ ...f, hours: e.target.value })} /></Field>
            <Field label={t('calendar.reason')}><Input value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} /></Field>
          </div>
          <FormError message={error} />
          <Button onClick={() => save.mutate()} disabled={!f.date || save.isPending}><Plus aria-hidden />{t('calendar.save')}</Button>
        </section>
      )}
      <ScrollRegion label={t('calendar.tableLabel')} className="relative rounded-md border border-border">
        <table className="w-full min-w-[560px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('calendar.date')}</th>
              <th className={`${th} text-left`}>{t('common.workCenter')}</th>
              <th className={`${th} text-right`}>{t('calendar.hours')}</th>
              <th className={`${th} text-left`}>{t('calendar.reason')}</th>
              <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
            </tr>
          </thead>
          <tbody>
            {(rows ?? []).map((r) => (
              <tr key={r.id} className={cn('border-t border-border', r.date < addDays(todayIso(), 0) && 'text-muted-foreground')}>
                <td className="whitespace-nowrap px-2 py-1.5">{formatDate(r.date)}</td>
                <td className="px-2 py-1.5">{r.workCenterCode ? `${r.workCenterCode} · ${r.workCenterName}` : t('common.allWorkCenters')}</td>
                <td className="num px-2 py-1.5 text-right">{Number(r.hours) === 0 ? t('calendar.closed') : t('centers.hoursValue', { hours: hours(r.hours) })}</td>
                <td className="px-2 py-1.5">{r.reason ?? '—'}</td>
                <td className="px-2 py-1.5 text-right">
                  {canEdit && (
                    <Button variant="ghost" size="icon-sm" aria-label={t('calendar.deleteFor', { date: formatDate(r.date) })} disabled={remove.isPending}
                      onClick={() => remove.mutate(r.id)}><Trash2 aria-hidden /></Button>
                  )}
                </td>
              </tr>
            ))}
            {!isLoading && (rows?.length ?? 0) === 0 && <tr><td colSpan={5} className="px-2 py-8 text-center text-muted-foreground">{t('calendar.empty')}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
    </div>
  );
}
