/**
 * Form proyek (header): nama, pelanggan, manajer, masa proyek, nilai kontrak, dan pengaturan penagihan (akun pendapatan,
 * PPN, PPh, termin). WBS & anggaran disusun di tab Rencana & Anggaran.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { OptionPicker } from '@/components/purchase-cash/OptionPicker';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { accountOptions, useLeafAccounts } from '@/components/contract/common';
import { PRJ_BASE, PRJ_KEY, addDays, errorMessage, n, todayIso, type ProjectDetail } from './common';

const NONE = '__none__';
const str = (v: unknown) => (v == null ? '' : String(Number(v)));
const toNum = (v: string) => Number(v.replace(',', '.'));

export default function ProjectFormDialog({ project, onClose, onSaved }: {
  project: ProjectDetail | null;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const { t } = useTranslation('project');
  const queryClient = useQueryClient();
  const { data: accounts } = useLeafAccounts();
  const { data: users } = useQuery({
    queryKey: ['users', 'project-manager-picker'],
    queryFn: async () => {
      const res = await api.get('/users', { params: { limit: 200 } });
      const all = (res.data?.data ?? res.data) as Array<{ id: string; fullName: string | null; username: string }>;
      return Array.isArray(all) ? all : [];
    },
  });
  const start = todayIso();
  const [f, setF] = useState({
    name: project?.name ?? '',
    customerId: project?.customerId ?? '',
    managerUserId: project?.managerUserId ?? '',
    startDate: project?.startDate ?? start,
    endDate: project?.endDate ?? addDays(start, 180),
    contractValue: project ? str(project.contractValue) : '',
    revenueAccountId: project?.revenueAccountId ?? '',
    taxPct: project ? str(project.taxPct) : '11',
    pphPct: project ? str(project.pphPct) : '',
    paymentTermDays: project?.paymentTermDays != null ? String(project.paymentTermDays) : '30',
    description: project?.description ?? '',
  });
  const [error, setError] = useState('');
  const set = (patch: Partial<typeof f>) => setF((prev) => ({ ...prev, ...patch }));
  const partyPicker = usePartyPicker({ type: 'Customer', selectedId: f.customerId || null,
    known: project?.customerId ? { id: project.customerId, name: project.customerName ?? '' } : null });

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        name: f.name.trim(),
        customerId: f.customerId || null,
        managerUserId: f.managerUserId || null,
        startDate: f.startDate,
        endDate: f.endDate,
        contractValue: f.contractValue.trim() === '' ? 0 : toNum(f.contractValue),
        revenueAccountId: f.revenueAccountId || null,
        taxPct: f.taxPct.trim() === '' ? 0 : toNum(f.taxPct),
        pphPct: f.pphPct.trim() === '' ? 0 : toNum(f.pphPct),
        paymentTermDays: f.paymentTermDays.trim() === '' ? null : toNum(f.paymentTermDays),
        description: f.description.trim() || null,
      };
      return (project
        ? await api.put<ProjectDetail>(`${PRJ_BASE}/${project.id}`, body)
        : await api.post<ProjectDetail>(PRJ_BASE, body)).data;
    },
    onSuccess: (d) => {
      toast.success(project ? t('form.updated') : t('form.created', { number: d.projectNumber }));
      queryClient.invalidateQueries({ queryKey: [PRJ_KEY] });
      onSaved(d.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = f.name.trim() !== '' && !!f.startDate && !!f.endDate && f.endDate >= f.startDate && !(n(f.contractValue || 0) < 0);

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{project ? t('form.editTitle', { number: project.projectNumber }) : t('form.createTitle')}</DialogTitle>
          <DialogDescription>{t('form.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4 [&>*]:min-w-0">
          <Field label={t('form.name')} required>
            <Input value={f.name} maxLength={200} onChange={(e) => set({ name: e.target.value })} placeholder={t('form.namePlaceholder')} />
          </Field>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('form.customer')} hint={t('form.customerHint')}>
              <OptionPicker {...partyPicker.pickerProps} value={f.customerId} onChange={(v: string) => set({ customerId: v })}
                emptyLabel={t('form.noCustomer')} placeholder={t('form.customerPlaceholder')} />
            </Field>
            <ComboboxField label={t('form.manager')} value={f.managerUserId || NONE}
              options={[{ value: NONE, label: t('form.noManager') }, ...(users ?? []).map((u) => ({ value: u.id, label: `${u.fullName ?? u.username} (${u.username})` }))]}
              onChange={(v) => set({ managerUserId: v === NONE ? '' : v })} placeholder={t('form.noManager')} />
          </div>
          <div className="grid min-w-0 grid-cols-2 gap-3 sm:grid-cols-3">
            <Field label={t('form.startDate')} required><DateInput value={f.startDate} onChange={(v) => set({ startDate: v })} /></Field>
            <Field label={t('form.endDate')} required error={f.endDate && f.startDate && f.endDate < f.startDate ? t('form.endBeforeStart') : undefined}>
              <DateInput value={f.endDate} onChange={(v) => set({ endDate: v })} />
            </Field>
            <Field label={t('form.contractValue')} hint={t('form.contractValueHint')} className="col-span-2 sm:col-span-1">
              <NumberInput min={0} step="any" value={f.contractValue} onChange={(e) => set({ contractValue: e.target.value })} placeholder="0" />
            </Field>
          </div>
          <fieldset className="min-w-0 space-y-3 rounded-md border border-border p-3">
            <legend className="px-1 text-sm font-medium">{t('form.billing')}</legend>
            <p className="text-xs text-muted-foreground">{t('form.billingHint')}</p>
            <ComboboxField label={t('form.revenueAccount')} value={f.revenueAccountId || NONE}
              options={[{ value: NONE, label: t('form.defaultRevenueAccount') }, ...accountOptions(accounts, ['REVENUE'])]}
              onChange={(v) => set({ revenueAccountId: v === NONE ? '' : v })} placeholder={t('form.defaultRevenueAccount')} />
            <div className="grid min-w-0 grid-cols-3 gap-3">
              <Field label={t('form.taxPct')}><NumberInput min={0} max={100} step="any" value={f.taxPct} onChange={(e) => set({ taxPct: e.target.value })} /></Field>
              <Field label={t('form.pphPct')}><NumberInput min={0} max={100} step="any" value={f.pphPct} onChange={(e) => set({ pphPct: e.target.value })} placeholder="0" /></Field>
              <Field label={t('form.paymentTerm')}><NumberInput min={0} max={365} step={1} value={f.paymentTermDays} onChange={(e) => set({ paymentTermDays: e.target.value })} /></Field>
            </div>
          </fieldset>
          <Field label={t('form.notes')}>
            <Textarea rows={2} value={f.description} maxLength={2000} onChange={(e) => set({ description: e.target.value })} />
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>
            {save.isPending ? t('common.saving') : project ? t('common.save') : t('form.create')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
