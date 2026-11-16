/** Master Mutu: pengaturan (aktif, tanggal mulai) dan rencana pemeriksaan per item × tahap beserta parameternya. */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DateInput, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions } from '../toll/common';
import { QC_BASE, STAGES, errorMessage, num, specLabel, useQcSettings, type Kind, type PlanDetail, type PlanRow, type Stage } from './common';

export default function MasterTab({ canEdit }: { canEdit: boolean }) {
  return (
    <div className="space-y-6">
      <SettingsCard canEdit={canEdit} />
      <PlansSection canEdit={canEdit} />
    </div>
  );
}

function SettingsCard({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('quality');
  const queryClient = useQueryClient();
  const { data } = useQcSettings();
  const [f, setF] = useState({ isEnabled: false, startDate: '', holdEnabled: false });
  const [error, setError] = useState('');
  useEffect(() => {
    if (data) setF({ isEnabled: data.isEnabled, startDate: data.startDate ?? '', holdEnabled: data.holdEnabled });
  }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${QC_BASE}/settings`, { isEnabled: f.isEnabled, startDate: f.startDate || null, holdEnabled: f.holdEnabled }),
    onSuccess: () => { toast.success(t('master.settings.saved')); queryClient.invalidateQueries({ queryKey: ['quality'] }); setError(''); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('master.settings.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-3">
        <fieldset disabled={!canEdit} className="grid gap-3 sm:grid-cols-2">
          <label className="flex items-center gap-3 sm:col-span-2">
            <Switch checked={f.isEnabled} onCheckedChange={(v: boolean) => setF({ ...f, isEnabled: v })} disabled={!canEdit} />
            <span className="text-sm">{t('master.settings.enabled')}</span>
          </label>
          <Field label={t('master.settings.startDate')} required={f.isEnabled} hint={t('master.settings.startDateHint')}>
            <DateInput value={f.startDate} onChange={(v) => setF({ ...f, startDate: v })} />
          </Field>
          <div className="space-y-1 sm:col-span-2">
            <label className="flex items-center gap-3">
              <Switch checked={f.holdEnabled} onCheckedChange={(v: boolean) => setF({ ...f, holdEnabled: v })} disabled={!canEdit || !f.isEnabled} />
              <span className="text-sm">{t('master.settings.hold')}</span>
            </label>
            <p className="pl-12 text-xs text-muted-foreground">{t('master.settings.holdHint')}</p>
          </div>
        </fieldset>
        {data && <p className="text-sm text-muted-foreground">{t('master.settings.summary', { count: data.activePlans })}</p>}
        <p className="text-xs text-muted-foreground">{t('master.settings.stockNote')}</p>
        <FormError message={error} />
        {canEdit && (
          <div className="flex justify-end">
            <Button onClick={() => save.mutate()} disabled={save.isPending || (f.isEnabled && !f.startDate)}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
          </div>
        )}
      </CardContent>
    </Card>
  );
}

const PLAN_FILTERS = ['stage'] as const;

function PlansSection({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('quality');
  const list = useListState({ filters: PLAN_FILTERS });
  const [editing, setEditing] = useState<{ open: boolean; id: string | null }>({ open: false, id: null });
  const query = useQuery({
    queryKey: ['quality', 'plans', list.params],
    queryFn: async () => (await api.get<Paginated<PlanRow>>(`${QC_BASE}/plans`, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });
  const columns = useMemo<ColumnDef<PlanRow>[]>(
    () => [
      {
        id: 'item',
        header: t('master.plans.item'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            {canEdit ? <DocumentLink onClick={() => setEditing({ open: true, id: row.original.id })}>{row.original.itemName}</DocumentLink>
              : <span className="font-medium">{row.original.itemName}</span>}
            <span className="text-xs text-muted-foreground">{row.original.itemCode}{row.original.name ? ` · ${row.original.name}` : ''}</span>
          </div>
        ),
      },
      { id: 'stage', header: t('master.plans.stage'), cell: ({ row }) => t(`stages.${row.original.stage}`) },
      { id: 'params', header: t('master.plans.params'), meta: { align: 'right' }, cell: ({ row }) => <span className="num">{row.original.paramCount}</span> },
      {
        id: 'status',
        header: t('common.status'),
        cell: ({ row }) => row.original.isActive
          ? <StatusBadge status="Active" label={t('master.plans.active')} tone="success" />
          : <StatusBadge status="Inactive" label={t('master.plans.inactive')} tone="neutral" />,
      },
    ],
    [t, canEdit],
  );
  return (
    <div className="space-y-3">
      <div>
        <h3 className="text-base font-medium">{t('master.plans.title')}</h3>
        <p className="text-sm text-muted-foreground">{t('master.plans.description')}</p>
      </div>
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('master.plans.searchPlaceholder')}
        status={{ key: 'stage', label: t('master.plans.stage'), allLabel: t('inspections.allStages'), options: STAGES.map((s) => ({ value: s, label: t(`stages.${s}`) })) }}
        actions={canEdit ? <Button onClick={() => setEditing({ open: true, id: null })}><Plus aria-hidden />{t('master.plans.create')}</Button> : undefined} />
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('master.plans.tableLabel')}
        itemLabel={t('master.plans.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={canEdit ? (r) => setEditing({ open: true, id: r.id }) : undefined}
        empty={{ title: t('master.plans.empty.title'), description: t('master.plans.empty.description') }}
      />
      {editing.open && <PlanModal id={editing.id} onClose={() => setEditing({ open: false, id: null })} />}
    </div>
  );
}

interface ParamForm {
  key: string;
  name: string;
  kind: Kind;
  minValue: string;
  maxValue: string;
  unit: string;
  isRequired: boolean;
}

const newParam = (): ParamForm => ({ key: Math.random().toString(36).slice(2), name: '', kind: 'Numeric', minValue: '', maxValue: '', unit: '', isRequired: true });

function PlanModal({ id, onClose }: { id: string | null; onClose: () => void }) {
  const { t } = useTranslation('quality');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions();
  const { data: existing } = useQuery({
    queryKey: ['quality', 'plan', id],
    queryFn: async () => (await api.get<PlanDetail>(`${QC_BASE}/plans/${id}`)).data,
    enabled: !!id,
  });
  const [f, setF] = useState({ itemId: '', stage: 'Receipt' as Stage, name: '', sampleNote: '', isActive: true });
  const [params, setParams] = useState<ParamForm[]>([newParam()]);
  const [loadedId, setLoadedId] = useState<string | null>(null);
  const [error, setError] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  if (existing && loadedId !== existing.id) {
    setLoadedId(existing.id);
    setF({ itemId: existing.itemId, stage: existing.stage, name: existing.name ?? '', sampleNote: existing.sampleNote ?? '', isActive: existing.isActive });
    setParams(existing.params.map((p) => ({
      key: p.id, name: p.name, kind: p.kind, minValue: p.minValue != null ? String(num(p.minValue)) : '', maxValue: p.maxValue != null ? String(num(p.maxValue)) : '',
      unit: p.unit ?? '', isRequired: p.isRequired,
    })));
  }
  const setParam = (key: string, patch: Partial<ParamForm>) => setParams((prev) => prev.map((p) => (p.key === key ? { ...p, ...patch } : p)));
  const save = useMutation({
    mutationFn: async () => {
      const body = {
        ...f,
        name: f.name || null,
        sampleNote: f.sampleNote || null,
        params: params.map((p) => ({
          name: p.name.trim(),
          kind: p.kind,
          minValue: p.kind === 'Numeric' && p.minValue !== '' ? Number(p.minValue) : null,
          maxValue: p.kind === 'Numeric' && p.maxValue !== '' ? Number(p.maxValue) : null,
          unit: p.kind === 'Numeric' ? p.unit || null : null,
          isRequired: p.isRequired,
        })),
      };
      return id ? api.put(`${QC_BASE}/plans/${id}`, body) : api.post(`${QC_BASE}/plans`, body);
    },
    onSuccess: () => { toast.success(t('master.plans.saved')); queryClient.invalidateQueries({ queryKey: ['quality'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${QC_BASE}/plans/${id}`),
    onSuccess: () => { toast.success(t('master.plans.deleted')); queryClient.invalidateQueries({ queryKey: ['quality'] }); onClose(); },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const valid = !!f.itemId && params.length > 0 && params.every((p) => p.name.trim()
    && (p.kind !== 'Numeric' || p.minValue === '' || p.maxValue === '' || Number(p.maxValue) >= Number(p.minValue)));

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{id ? t('master.plans.editTitle') : t('master.plans.create')}</DialogTitle>
          <DialogDescription>{t('master.plans.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-3">
            <div className="sm:col-span-2">
              <ComboboxField label={t('master.plans.item')} required value={f.itemId} options={items ?? []} onChange={(v) => setF({ ...f, itemId: v })}
                placeholder={t('master.plans.itemPlaceholder')} />
            </div>
            <Field label={t('master.plans.stage')} required>
              {(control) => (
                <Select value={f.stage} onValueChange={(v) => setF({ ...f, stage: v as Stage })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{STAGES.map((s) => <SelectItem key={s} value={s}>{t(`stages.${s}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('master.plans.name')} className="sm:col-span-2"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
            <label className="flex items-center gap-3 sm:pt-6">
              <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
              <span className="text-sm">{t('master.plans.active')}</span>
            </label>
            <Field label={t('master.plans.sampleNote')} hint={t('master.plans.sampleNoteHint')} className="sm:col-span-3">
              <Input value={f.sampleNote} onChange={(e) => setF({ ...f, sampleNote: e.target.value })} />
            </Field>
          </div>

          <div className="space-y-2">
            <p className="text-sm font-medium">{t('master.plans.params')}</p>
            {params.map((p, idx) => (
              <div key={p.key} className="grid items-end gap-3 rounded-md border border-border p-3 sm:grid-cols-12">
                <Field label={t('master.plans.paramName')} required className="sm:col-span-3">
                  <Input value={p.name} onChange={(e) => setParam(p.key, { name: e.target.value })} placeholder={t('master.plans.paramPlaceholder')} />
                </Field>
                <Field label={t('master.plans.kind')} className="sm:col-span-2">
                  {(control) => (
                    <Select value={p.kind} onValueChange={(v) => setParam(p.key, { kind: v as Kind })}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{(['Numeric', 'PassFail', 'Text'] as Kind[]).map((k) => <SelectItem key={k} value={k}>{t(`kinds.${k}`)}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
                {p.kind === 'Numeric' ? (
                  <>
                    <Field label={t('master.plans.min')} className="sm:col-span-2">
                      <NumberInput step="any" value={p.minValue} onChange={(e) => setParam(p.key, { minValue: e.target.value })} />
                    </Field>
                    <Field label={t('master.plans.max')} className="sm:col-span-2">
                      <NumberInput step="any" value={p.maxValue} onChange={(e) => setParam(p.key, { maxValue: e.target.value })} />
                    </Field>
                    <Field label={t('master.plans.unit')} className="sm:col-span-1"><Input value={p.unit} onChange={(e) => setParam(p.key, { unit: e.target.value })} /></Field>
                  </>
                ) : <div className="hidden sm:col-span-5 sm:block" />}
                <label className="flex items-center gap-2 pb-2 text-sm sm:col-span-1">
                  <Checkbox checked={p.isRequired} onCheckedChange={(v: boolean) => setParam(p.key, { isRequired: v })} />{t('master.plans.required')}
                </label>
                <div className="flex justify-end sm:col-span-1">
                  <Button variant="ghost" size="icon" aria-label={t('master.plans.removeParam', { n: idx + 1 })} disabled={params.length <= 1}
                    onClick={() => setParams((prev) => prev.filter((x) => x.key !== p.key))}><Trash2 aria-hidden /></Button>
                </div>
                {p.kind === 'Numeric' && specLabel(p) && <p className="text-xs text-muted-foreground sm:col-span-12">{t('inspect.spec')}: {specLabel(p)}</p>}
              </div>
            ))}
            <Button variant="outline" size="sm" onClick={() => setParams((prev) => [...prev, newParam()])}><Plus aria-hidden />{t('master.plans.addParam')}</Button>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {id && <Button variant="ghost" className="mr-auto" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('master.plans.delete')}</Button>}
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('master.plans.deleteConfirm')}
          description={t('master.plans.deleteHint')} confirmLabel={t('master.plans.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}
