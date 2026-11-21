/** Buat / ubah titik pemantauan kondisi: aset, parameter & satuan, batas waspada/alarm, interval baca, WO otomatis. */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field } from '@/components/shared';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../../sales/dialog-parts-b';
import { dialogShellClass } from '../../sales/dialog-classes-b';
import { assetOptions, useGaAssetOptions } from '../maintenance/queries';
import { CM_BASE, CM_KEY, DEFAULT_UNITS, PARAMETERS, WO_PRIORITIES, errorMessage, toNum, type Parameter, type PointDetail, type WoPriority } from './common';

const str = (v: unknown) => (v === null || v === undefined ? '' : String(toNum(v as string) ?? ''));

export default function PointFormDialog({ point, onClose, onSaved }: { point: PointDetail | null; onClose: () => void; onSaved: (id: string) => void }) {
  const { t } = useTranslation('condition');
  const queryClient = useQueryClient();
  const { data: assets, isLoading } = useGaAssetOptions();
  const [f, setF] = useState({
    assetId: point?.assetId ?? '',
    name: point?.name ?? '',
    parameter: (point?.parameter ?? 'Vibration') as Parameter,
    unit: point?.unit ?? DEFAULT_UNITS.Vibration,
    alarmLow: str(point?.alarmLow),
    warningLow: str(point?.warningLow),
    warningHigh: str(point?.warningHigh),
    alarmHigh: str(point?.alarmHigh),
    intervalDays: point?.intervalDays ? String(point.intervalDays) : '',
    autoWorkOrder: point?.autoWorkOrder ?? true,
    woPriority: (point?.woPriority ?? 'HIGH') as WoPriority,
    isActive: point?.isActive ?? true,
    notes: point?.notes ?? '',
  });
  const [error, setError] = useState('');
  const set = (patch: Partial<typeof f>) => setF((prev) => ({ ...prev, ...patch }));
  const num = (v: string) => (v.trim() === '' ? null : Number(v.replace(',', '.')));

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        assetId: f.assetId, name: f.name.trim(), parameter: f.parameter, unit: f.unit.trim(), alarmLow: num(f.alarmLow), warningLow: num(f.warningLow),
        warningHigh: num(f.warningHigh), alarmHigh: num(f.alarmHigh), intervalDays: f.intervalDays ? Number(f.intervalDays) : null,
        autoWorkOrder: f.autoWorkOrder, woPriority: f.woPriority, isActive: f.isActive, notes: f.notes.trim() || null,
      };
      return (point ? await api.put<PointDetail>(`${CM_BASE}/points/${point.id}`, body) : await api.post<PointDetail>(`${CM_BASE}/points`, body)).data;
    },
    onSuccess: (d) => {
      toast.success(t('form.saved'));
      queryClient.invalidateQueries({ queryKey: [CM_KEY] });
      onSaved(d.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const hasLimit = [f.alarmLow, f.warningLow, f.warningHigh, f.alarmHigh].some((v) => v.trim() !== '');
  const valid = !!f.assetId && f.name.trim() !== '' && f.unit.trim() !== '' && hasLimit;

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{point ? t('form.editTitle') : t('form.createTitle')}</DialogTitle>
          <DialogDescription>{t('form.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4 [&>*]:min-w-0">
          <ComboboxField label={t('form.asset')} required value={f.assetId} options={assetOptions(assets)} onChange={(v) => set({ assetId: v })}
            placeholder={isLoading ? t('common.loading') : t('form.assetPlaceholder')} />
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-4">
            <Field label={t('form.name')} required className="sm:col-span-2">
              <Input value={f.name} maxLength={120} onChange={(e) => set({ name: e.target.value })} placeholder={t('form.namePlaceholder')} />
            </Field>
            <Field label={t('form.parameter')} required>
              {(control) => (
                <Select value={f.parameter} onValueChange={(v) => {
                  const p = v as Parameter;
                  set({ parameter: p, unit: !f.unit || f.unit === DEFAULT_UNITS[f.parameter] ? DEFAULT_UNITS[p] : f.unit });
                }}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{PARAMETERS.map((p) => <SelectItem key={p} value={p}>{t(`parameter.${p}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('form.unit')} required><Input value={f.unit} maxLength={20} onChange={(e) => set({ unit: e.target.value })} /></Field>
          </div>
          <fieldset className="min-w-0 space-y-2">
            <legend className="text-sm font-medium">{t('form.limits')}</legend>
            <p className="text-xs text-muted-foreground">{t('form.limitsHint')}</p>
            <div className="grid min-w-0 grid-cols-2 gap-3 sm:grid-cols-4">
              <Field label={t('form.alarmLow')}><NumberInput step="any" value={f.alarmLow} onChange={(e) => set({ alarmLow: e.target.value })} /></Field>
              <Field label={t('form.warningLow')}><NumberInput step="any" value={f.warningLow} onChange={(e) => set({ warningLow: e.target.value })} /></Field>
              <Field label={t('form.warningHigh')}><NumberInput step="any" value={f.warningHigh} onChange={(e) => set({ warningHigh: e.target.value })} /></Field>
              <Field label={t('form.alarmHigh')}><NumberInput step="any" value={f.alarmHigh} onChange={(e) => set({ alarmHigh: e.target.value })} /></Field>
            </div>
          </fieldset>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('form.intervalDays')} hint={t('form.intervalHint')}>
              <NumberInput min={1} max={366} step={1} value={f.intervalDays} onChange={(e) => set({ intervalDays: e.target.value })} />
            </Field>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.autoWorkOrder} onCheckedChange={(v: boolean) => set({ autoWorkOrder: v })} />
              <span className="text-sm">{t('form.autoWorkOrder')}</span>
            </label>
            <Field label={t('form.woPriority')}>
              {(control) => (
                <Select value={f.woPriority} onValueChange={(v) => set({ woPriority: v as WoPriority })} disabled={!f.autoWorkOrder}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{WO_PRIORITIES.map((p) => <SelectItem key={p} value={p}>{t(`priority.${p}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <p className="-mt-2 text-xs text-muted-foreground">{t('form.autoHint')}</p>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-[minmax(0,1fr)_auto]">
            <Field label={t('form.notes')}><Input value={f.notes} maxLength={500} onChange={(e) => set({ notes: e.target.value })} /></Field>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => set({ isActive: v })} />
              <span className="text-sm">{t('form.active')}</span>
            </label>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
