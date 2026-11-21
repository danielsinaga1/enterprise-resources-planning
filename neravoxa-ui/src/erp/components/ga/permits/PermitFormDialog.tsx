/**
 * Buat / ubah izin kerja Draft: work order atau aset/lokasi, jenis pekerjaan (langkah pengamanan bawaan ikut otomatis),
 * masa berlaku, pelaksana, langkah pengamanan tambahan, dan titik isolasi energi (LOTO).
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../../sales/dialog-parts-b';
import { dialogShellClass } from '../../sales/dialog-classes-b';
import { assetOptions, useGaAssetOptions } from '../maintenance/queries';
import type { WorkOrderRow } from '../maintenance/wo-meta';
import {
  ENERGY_TYPES,
  PTW_BASE,
  PTW_KEY,
  WORK_TYPES,
  errorMessage,
  fromLocalParts,
  localPartsFromNow,
  toLocalParts,
  type EnergyType,
  type PermitDetail,
  type WorkType,
} from './common';

const NONE = '__none__';

interface CheckForm {
  key: string;
  id?: string;
  label: string;
}

interface IsolationForm {
  key: string;
  id?: string;
  point: string;
  energyType: EnergyType;
  method: string;
  locked: boolean;
}

const key = () => crypto.randomUUID();

export default function PermitFormDialog({ permit, workOrderId, onClose, onSaved }: {
  permit: PermitDetail | null;
  workOrderId?: string | null;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const { t } = useTranslation('permit');
  const queryClient = useQueryClient();
  const { data: assets, isLoading: assetsLoading } = useGaAssetOptions();
  const { data: workOrders } = useQuery({
    queryKey: ['ga-work-orders', 'permit-picker'],
    queryFn: async () => {
      // Jalur berhalaman: hanya jalur ini yang mengenal status=ACTIVE (OPEN/ASSIGNED/IN_PROGRESS).
      const res = await api.get<{ data: WorkOrderRow[] }>('/ga/maintenance/work-orders', { params: { status: 'ACTIVE', page: 1, limit: 200 } });
      return Array.isArray(res.data?.data) ? res.data.data : [];
    },
  });
  const { data: users } = useQuery({
    queryKey: ['ga-technicians'],
    queryFn: async () => {
      const res = await api.get('/users', { params: { limit: 200 } });
      const all = (res.data?.data ?? res.data) as Array<{ id: string; fullName: string | null; username: string }>;
      return Array.isArray(all) ? all : [];
    },
  });
  const start = permit ? toLocalParts(permit.validFrom) : localPartsFromNow(0, 15);
  const end = permit ? toLocalParts(permit.validTo) : localPartsFromNow(8, 15);
  const [f, setF] = useState({
    workOrderId: permit?.workOrderId ?? workOrderId ?? '',
    assetId: permit?.assetId ?? '',
    title: permit?.title ?? '',
    location: permit?.location ?? '',
    hazards: permit?.hazards ?? '',
    fromDate: start.date,
    fromTime: start.time,
    toDate: end.date,
    toTime: end.time,
    receiverName: permit?.receiverName ?? '',
    receiverUserId: permit?.receiverUserId ?? '',
    contractor: permit?.contractor ?? '',
    crewCount: permit?.crewCount ? String(permit.crewCount) : '',
    notes: permit?.notes ?? '',
  });
  const [types, setTypes] = useState<WorkType[]>(permit?.workTypes ?? []);
  const [checks, setChecks] = useState<CheckForm[]>(
    (permit?.checks ?? []).filter((c) => !c.workType).map((c) => ({ key: key(), id: c.id, label: c.label })));
  const [isolations, setIsolations] = useState<IsolationForm[]>((permit?.isolations ?? []).map((i) => ({
    key: key(), id: i.id, point: i.point, energyType: i.energyType, method: i.method ?? '', locked: i.state === 'Isolated' || i.state === 'Verified',
  })));
  const [error, setError] = useState('');
  const set = (patch: Partial<typeof f>) => setF((prev) => ({ ...prev, ...patch }));

  const woOptions = useMemo(() => {
    const rows = workOrders ?? [];
    const opts = rows.map((w) => ({ value: w.id, label: `${w.code} · ${w.title}${w.asset ? ` (${w.asset.code})` : ''}` }));
    if (f.workOrderId && !rows.some((w) => w.id === f.workOrderId) && permit?.workOrderCode) {
      opts.unshift({ value: f.workOrderId, label: `${permit.workOrderCode} · ${permit.workOrderTitle ?? ''}` });
    }
    return [{ value: NONE, label: t('form.noWorkOrder') }, ...opts];
  }, [workOrders, f.workOrderId, permit, t]);
  const selectedWo = (workOrders ?? []).find((w) => w.id === f.workOrderId);

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        workOrderId: f.workOrderId || null,
        assetId: f.workOrderId ? null : f.assetId || null,
        title: f.title.trim(),
        location: f.location.trim() || null,
        workTypes: types,
        hazards: f.hazards.trim() || null,
        validFrom: fromLocalParts(f.fromDate, f.fromTime),
        validTo: fromLocalParts(f.toDate, f.toTime),
        receiverName: f.receiverName.trim(),
        receiverUserId: f.receiverUserId || null,
        contractor: f.contractor.trim() || null,
        crewCount: f.crewCount ? Number(f.crewCount) : null,
        notes: f.notes.trim() || null,
        customChecks: checks.filter((c) => c.label.trim()).map((c) => ({ id: c.id ?? null, label: c.label.trim(), required: true })),
        isolations: isolations.filter((i) => i.point.trim()).map((i) => ({
          id: i.id ?? null, point: i.point.trim(), energyType: i.energyType, method: i.method.trim() || null,
        })),
      };
      return (permit
        ? await api.put<PermitDetail>(`${PTW_BASE}/${permit.id}`, body)
        : await api.post<PermitDetail>(PTW_BASE, body)).data;
    },
    onSuccess: (d) => {
      toast.success(permit ? t('form.updated') : t('form.created', { number: d.permitNumber }));
      queryClient.invalidateQueries({ queryKey: [PTW_KEY] });
      queryClient.invalidateQueries({ queryKey: ['ga-work-orders'] });
      onSaved(d.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const valid = f.title.trim() !== '' && types.length > 0 && !!f.fromDate && !!f.toDate && f.receiverName.trim() !== ''
    && (!!f.workOrderId || !!f.assetId || f.location.trim() !== '');
  const toggleType = (wt: WorkType, on: boolean) => setTypes((prev) => (on ? [...prev, wt] : prev.filter((x) => x !== wt)));

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{permit ? t('form.editTitle', { number: permit.permitNumber }) : t('form.createTitle')}</DialogTitle>
          <DialogDescription>{t('form.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4 [&>*]:min-w-0">
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
            <ComboboxField label={t('form.workOrder')} value={f.workOrderId || NONE} options={woOptions}
              onChange={(v) => set({ workOrderId: v === NONE ? '' : v })} placeholder={t('form.workOrderPlaceholder')}
              hint={selectedWo?.asset ? t('form.assetFromWo', { asset: `${selectedWo.asset.code} · ${selectedWo.asset.name}` }) : undefined} />
            {!f.workOrderId && (
              <ComboboxField label={t('form.asset')} value={f.assetId} options={assetOptions(assets)} onChange={(v) => set({ assetId: v })}
                placeholder={assetsLoading ? t('common.loading') : t('form.assetPlaceholder')} />
            )}
          </div>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('form.title')} required className="sm:col-span-2">
              <Input value={f.title} maxLength={200} onChange={(e) => set({ title: e.target.value })} placeholder={t('form.titlePlaceholder')} />
            </Field>
            <Field label={t('form.location')} hint={!f.workOrderId && !f.assetId ? t('form.locationHint') : undefined}>
              <Input value={f.location} maxLength={200} onChange={(e) => set({ location: e.target.value })} />
            </Field>
          </div>

          <fieldset className="min-w-0 space-y-2">
            <legend className="text-sm font-medium">{t('form.workTypes')} <span className="text-danger-text" aria-hidden>*</span></legend>
            <p className="text-xs text-muted-foreground">{t('form.workTypesHint')}</p>
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
              {WORK_TYPES.map((wt) => (
                <label key={wt} className="flex cursor-pointer items-start gap-2 rounded-md border border-border px-3 py-2 text-sm max-sm:min-h-11">
                  <Checkbox className="mt-0.5" checked={types.includes(wt)} onCheckedChange={(c) => toggleType(wt, c === true)} />
                  <span>
                    <span className="block font-medium">{t(`workType.${wt}`)}</span>
                    {(wt === 'HOT_WORK' || wt === 'CONFINED_SPACE') && <span className="block text-xs text-muted-foreground">{t('form.gasRequired')}</span>}
                  </span>
                </label>
              ))}
            </div>
          </fieldset>
          <Field label={t('form.hazards')}>
            <Textarea value={f.hazards} rows={2} maxLength={1000} onChange={(e) => set({ hazards: e.target.value })} placeholder={t('form.hazardsPlaceholder')} />
          </Field>

          <div className="grid min-w-0 grid-cols-2 gap-3 sm:grid-cols-4">
            <Field label={t('form.fromDate')} required><DateInput value={f.fromDate} onChange={(v) => set({ fromDate: v })} /></Field>
            <Field label={t('form.fromTime')}><Input type="time" value={f.fromTime} onChange={(e) => set({ fromTime: e.target.value })} /></Field>
            <Field label={t('form.toDate')} required><DateInput value={f.toDate} onChange={(v) => set({ toDate: v })} /></Field>
            <Field label={t('form.toTime')}><Input type="time" value={f.toTime} onChange={(e) => set({ toTime: e.target.value })} /></Field>
          </div>
          <p className="-mt-2 text-xs text-muted-foreground">{t('form.validityHint')}</p>

          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('form.receiverName')} required hint={t('form.receiverHint')}>
              <Input value={f.receiverName} maxLength={120} onChange={(e) => set({ receiverName: e.target.value })} />
            </Field>
            <ComboboxField label={t('form.receiverUser')} value={f.receiverUserId || NONE}
              options={[{ value: NONE, label: t('form.noUser') }, ...(users ?? []).map((u) => ({ value: u.id, label: `${u.fullName ?? u.username} (${u.username})` }))]}
              onChange={(v) => set({ receiverUserId: v === NONE ? '' : v })} placeholder={t('form.receiverUserPlaceholder')} hint={t('form.receiverUserHint')} />
            <Field label={t('form.contractor')}>
              <Input value={f.contractor} maxLength={120} onChange={(e) => set({ contractor: e.target.value })} />
            </Field>
            <Field label={t('form.crewCount')}>
              <NumberInput min={1} step={1} value={f.crewCount} onChange={(e) => set({ crewCount: e.target.value })} />
            </Field>
          </div>

          <section className="min-w-0 space-y-2" aria-labelledby="ptw-form-checks">
            <div>
              <h3 id="ptw-form-checks" className="text-sm font-medium">{t('form.customChecks')}</h3>
              <p className="text-xs text-muted-foreground">{t('form.customChecksHint')}</p>
            </div>
            {checks.map((c, idx) => (
              <div key={c.key} className="grid grid-cols-[minmax(0,1fr)_auto] items-end gap-2">
                <Field label={t('form.checkLabel', { n: idx + 1 })}>
                  <Input value={c.label} maxLength={300} onChange={(e) => setChecks((prev) => prev.map((x) => (x.key === c.key ? { ...x, label: e.target.value } : x)))} />
                </Field>
                <Button variant="ghost" size="icon" className="max-sm:size-11" aria-label={t('form.removeCheck', { n: idx + 1 })}
                  onClick={() => setChecks((prev) => prev.filter((x) => x.key !== c.key))}><Trash2 aria-hidden /></Button>
              </div>
            ))}
            <Button variant="outline" size="sm" onClick={() => setChecks((prev) => [...prev, { key: key(), label: '' }])}><Plus aria-hidden />{t('form.addCheck')}</Button>
          </section>

          <section className="min-w-0 space-y-2" aria-labelledby="ptw-form-iso">
            <div>
              <h3 id="ptw-form-iso" className="text-sm font-medium">{t('form.isolations')}</h3>
              <p className="text-xs text-muted-foreground">{t('form.isolationsHint')}</p>
            </div>
            {isolations.map((i, idx) => (
              <div key={i.key} className="grid min-w-0 grid-cols-[minmax(0,1fr)_auto] items-end gap-2 sm:grid-cols-[minmax(0,1.4fr)_minmax(0,0.8fr)_minmax(0,1fr)_auto]">
                <Field label={t('form.isoPoint', { n: idx + 1 })} required>
                  <Input value={i.point} maxLength={200} disabled={i.locked}
                    onChange={(e) => setIsolations((prev) => prev.map((x) => (x.key === i.key ? { ...x, point: e.target.value } : x)))} />
                </Field>
                <Field label={t('form.isoEnergy', { n: idx + 1 })} className="row-start-2 sm:row-start-auto">
                  {(control) => (
                    <Select value={i.energyType} disabled={i.locked}
                      onValueChange={(v) => setIsolations((prev) => prev.map((x) => (x.key === i.key ? { ...x, energyType: v as EnergyType } : x)))}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{ENERGY_TYPES.map((e) => <SelectItem key={e} value={e}>{t(`energy.${e}`)}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
                <Field label={t('form.isoMethod', { n: idx + 1 })} className="row-start-2 sm:row-start-auto">
                  <Input value={i.method} maxLength={200} disabled={i.locked} placeholder={t('form.isoMethodPlaceholder')}
                    onChange={(e) => setIsolations((prev) => prev.map((x) => (x.key === i.key ? { ...x, method: e.target.value } : x)))} />
                </Field>
                <Button variant="ghost" size="icon" className="row-start-1 max-sm:size-11 sm:row-start-auto" disabled={i.locked}
                  aria-label={t('form.removeIsolation', { n: idx + 1 })} onClick={() => setIsolations((prev) => prev.filter((x) => x.key !== i.key))}>
                  <Trash2 aria-hidden />
                </Button>
              </div>
            ))}
            <Button variant="outline" size="sm" onClick={() => setIsolations((prev) => [...prev, { key: key(), point: '', energyType: 'Electrical', method: '', locked: false }])}>
              <Plus aria-hidden />{t('form.addIsolation')}
            </Button>
          </section>

          <Field label={t('form.notes')}><Input value={f.notes} maxLength={1000} onChange={(e) => set({ notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>
            {save.isPending ? t('common.saving') : permit ? t('common.save') : t('form.createDraft')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
