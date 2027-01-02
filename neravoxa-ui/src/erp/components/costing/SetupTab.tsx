/** Pengaturan pusat biaya: master pusat biaya (kode, nama, cabang, aktif) dan pusat biaya bawaan per akun. */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field, StatusBadge } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { CA_BASE, errorMessage, useCostCenters, usePlAccounts, type CostCenter, type CostRule } from './common';

export default function SetupTab({ canEdit }: { canEdit: boolean }) {
  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <CostCentersCard canEdit={canEdit} />
      <RulesCard canEdit={canEdit} />
    </div>
  );
}

function CostCentersCard({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('costing');
  const { data } = useCostCenters(false);
  const [editing, setEditing] = useState<{ open: boolean; row: CostCenter | null }>({ open: false, row: null });
  return (
    <Card>
      <CardHeader className="flex flex-row items-center justify-between gap-2">
        <CardTitle className="text-base">{t('setup.centers.title')}</CardTitle>
        {canEdit && <Button size="sm" onClick={() => setEditing({ open: true, row: null })}><Plus aria-hidden />{t('setup.centers.create')}</Button>}
      </CardHeader>
      <CardContent className="space-y-2">
        <p className="text-sm text-muted-foreground">{t('setup.centers.hint')}</p>
        <ul className="divide-y divide-border rounded-md border border-border">
          {(data ?? []).map((c) => (
            <li key={c.id} className="flex items-center justify-between gap-2 px-3 py-2 text-sm">
              <button type="button" className="min-w-0 text-left disabled:cursor-default" disabled={!canEdit} onClick={() => setEditing({ open: true, row: c })}>
                <span className="font-mono text-xs">{c.code}</span> <span className="font-medium">{c.name}</span>
                <span className="block text-xs text-muted-foreground">{c.branchName}{c.ruleCount ? ` · ${t('setup.centers.rules', { count: c.ruleCount })}` : ''}</span>
              </button>
              {!c.isActive && <StatusBadge status="Inactive" label={t('setup.centers.inactive')} tone="neutral" />}
            </li>
          ))}
          {(data?.length ?? 0) === 0 && <li className="px-3 py-6 text-center text-sm text-muted-foreground">{t('setup.centers.empty')}</li>}
        </ul>
      </CardContent>
      {editing.open && <CostCenterDialog row={editing.row} onClose={() => setEditing({ open: false, row: null })} />}
    </Card>
  );
}

function CostCenterDialog({ row, onClose }: { row: CostCenter | null; onClose: () => void }) {
  const { t } = useTranslation('costing');
  const queryClient = useQueryClient();
  const { data: branches } = useQuery({
    queryKey: ['cost-accounting', 'branches'],
    queryFn: async () => (await api.get<Array<{ id: string; code: string; name: string }>>(`${CA_BASE}/branches`)).data,
  });
  const [f, setF] = useState({ code: row?.code ?? '', name: row?.name ?? '', branchId: row?.branchId ?? '', isActive: row?.isActive ?? true });
  const [error, setError] = useState('');
  const branchId = f.branchId || (branches?.length === 1 ? branches[0]!.id : '');
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, branchId: branchId || null };
      return row ? api.put(`${CA_BASE}/cost-centers/${row.id}`, body) : api.post(`${CA_BASE}/cost-centers`, body);
    },
    onSuccess: () => { toast.success(t('setup.centers.saved')); queryClient.invalidateQueries({ queryKey: ['cost-accounting'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row ? t('setup.centers.edit') : t('setup.centers.create')}</DialogTitle>
          <DialogDescription>{t('setup.centers.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <Field label={t('setup.centers.code')} required><Input value={f.code} maxLength={30} onChange={(e) => setF({ ...f, code: e.target.value })} /></Field>
            <Field label={t('setup.centers.name')} required className="sm:col-span-2"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          </div>
          {(branches?.length ?? 0) > 1 && (
            <Field label={t('setup.centers.branch')} required>
              {(control) => (
                <Select value={branchId} onValueChange={(v) => setF({ ...f, branchId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('setup.centers.branchPlaceholder')} /></SelectTrigger>
                  <SelectContent>{(branches ?? []).map((b) => <SelectItem key={b.id} value={b.id}>{b.code} · {b.name}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
          )}
          <label className="flex items-center gap-3">
            <Switch checked={f.isActive} onCheckedChange={(v: boolean) => setF({ ...f, isActive: v })} />
            <span className="text-sm">{t('setup.centers.active')}</span>
          </label>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!f.code.trim() || !f.name.trim() || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function RulesCard({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('costing');
  const queryClient = useQueryClient();
  const { data: rules } = useQuery({ queryKey: ['cost-accounting', 'rules'], queryFn: async () => (await api.get<CostRule[]>(`${CA_BASE}/rules`)).data });
  const { data: accounts } = usePlAccounts();
  const { data: centers } = useCostCenters(true);
  const [f, setF] = useState({ accountId: '', costCenterId: '' });
  const options = useMemo(() => (accounts ?? []).map((a) => ({ value: a.id, label: `${a.accountNumber} · ${a.name}` })), [accounts]);
  const set = useMutation({
    mutationFn: ({ accountId, costCenterId }: { accountId: string; costCenterId: string | null }) => api.put(`${CA_BASE}/rules/${accountId}`, { costCenterId }),
    onSuccess: () => { toast.success(t('setup.rules.saved')); setF({ accountId: '', costCenterId: '' }); queryClient.invalidateQueries({ queryKey: ['cost-accounting'] }); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('setup.rules.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-3">
        <p className="text-sm text-muted-foreground">{t('setup.rules.hint')}</p>
        {canEdit && (
          <div className="grid grid-cols-1 items-end gap-2 sm:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)_auto]">
            <ComboboxField label={t('setup.rules.account')} value={f.accountId} options={options} onChange={(v) => setF({ ...f, accountId: v })}
              placeholder={t('setup.rules.accountPlaceholder')} />
            <Field label={t('setup.rules.costCenter')}>
              {(control) => (
                <Select value={f.costCenterId} onValueChange={(v) => setF({ ...f, costCenterId: v })}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('setup.rules.costCenterPlaceholder')} /></SelectTrigger>
                  <SelectContent>{(centers ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Button onClick={() => set.mutate({ accountId: f.accountId, costCenterId: f.costCenterId })} disabled={!f.accountId || !f.costCenterId || set.isPending}>
              {t('setup.rules.add')}
            </Button>
          </div>
        )}
        <ul className="divide-y divide-border rounded-md border border-border">
          {(rules ?? []).map((r) => (
            <li key={r.accountId} className="flex items-center justify-between gap-2 px-3 py-2 text-sm">
              <span className="min-w-0"><span className="font-mono text-xs text-muted-foreground">{r.accountNumber}</span> {r.accountName}
                <span className="block text-xs text-muted-foreground">→ {r.costCenterCode} · {r.costCenterName}</span></span>
              {canEdit && (
                <Button variant="ghost" size="icon" aria-label={t('setup.rules.remove', { account: r.accountName })}
                  onClick={() => set.mutate({ accountId: r.accountId, costCenterId: null })}><Trash2 aria-hidden /></Button>
              )}
            </li>
          ))}
          {(rules?.length ?? 0) === 0 && <li className="px-3 py-6 text-center text-sm text-muted-foreground">{t('setup.rules.empty')}</li>}
        </ul>
      </CardContent>
    </Card>
  );
}
