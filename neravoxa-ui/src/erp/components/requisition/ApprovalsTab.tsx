/**
 * Kotak persetujuan SPP: SPP yang menunggu keputusan saya (sebagai pemegang jabatan atau pengganti), dan pengaturan
 * pengganti sementara saya.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { CheckCircle2, UserPlus, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { DateInput, Field, StatusBadge } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError } from '../sales/dialog-parts-b';
import RequisitionDetail from './RequisitionDetail';
import { APPROVAL_BASE, errorMessage, money, plusDaysIso, todayIso, type Delegation, type ErpUser, type RequisitionRow } from './common';

export default function ApprovalsTab({ openId, onOpen, canAdmin }: { openId: string | null; onOpen: (id: string | null) => void; canAdmin: boolean }) {
  const { t } = useTranslation('requisition');
  const { data: inbox, isLoading } = useQuery({
    queryKey: ['requisition', 'inbox'],
    queryFn: async () => (await api.get<RequisitionRow[]>(`${APPROVAL_BASE}/inbox`)).data,
  });

  return (
    <div className="space-y-4">
      <Card>
        <CardHeader><CardTitle className="text-base">{t('approvals.inboxTitle')} <span className="text-muted-foreground">({inbox?.length ?? 0})</span></CardTitle></CardHeader>
        <CardContent>
          {!isLoading && (inbox ?? []).length === 0 ? (
            <p className="flex items-center gap-1.5 text-sm text-success-text"><CheckCircle2 className="size-4" aria-hidden />{t('approvals.empty')}</p>
          ) : (
            <div className="overflow-x-auto rounded-md border border-border">
              <table className="w-full text-sm">
                <thead className="bg-muted/50 text-xs text-muted-foreground">
                  <tr>
                    <th className="px-2 py-1.5 text-left">{t('list.columns.number')}</th>
                    <th className="px-2 py-1.5 text-left">{t('list.columns.requester')}</th>
                    <th className="px-2 py-1.5 text-left">{t('approvals.level')}</th>
                    <th className="px-2 py-1.5 text-right">{t('list.columns.total')}</th>
                    <th className="w-24" />
                  </tr>
                </thead>
                <tbody>
                  {(inbox ?? []).map((r) => (
                    <tr key={r.id} className="border-t border-border">
                      <td className="px-2 py-1.5">
                        <span className="font-medium">{r.prNumber}</span>
                        <span className="block max-w-72 truncate text-xs text-muted-foreground">{r.purpose ?? ''} · {formatDate(r.date)}</span>
                      </td>
                      <td className="px-2 py-1.5">{r.requesterName}<span className="block text-xs text-muted-foreground">{r.department ?? ''}</span></td>
                      <td className="px-2 py-1.5">L{r.stepLevel} · {r.stepPosition}</td>
                      <td className="num px-2 py-1.5 text-right">{money(r.totalEstimated)}</td>
                      <td className="px-2 py-1 text-right"><Button size="sm" onClick={() => onOpen(r.id)}>{t('approvals.review')}</Button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </CardContent>
      </Card>
      <DelegationsCard canAdmin={canAdmin} />
      {openId && <RequisitionDetail id={openId} viaApprovals canEdit={false} canOrder={false} onClose={() => onOpen(null)} />}
    </div>
  );
}

function DelegationsCard({ canAdmin }: { canAdmin: boolean }) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const [toUserId, setToUserId] = useState('');
  const [fromUserId, setFromUserId] = useState('');
  const [startDate, setStartDate] = useState(todayIso());
  const [endDate, setEndDate] = useState(plusDaysIso(7));
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const { data: users } = useQuery({
    queryKey: ['requisition', 'users'],
    queryFn: async () => (await api.get<ErpUser[]>(`${APPROVAL_BASE}/users`)).data,
    staleTime: 60_000,
  });
  const { data: delegations } = useQuery({
    queryKey: ['requisition', 'delegations', canAdmin],
    queryFn: async () => (await api.get<Delegation[]>(`${APPROVAL_BASE}/delegations`, { params: { all: canAdmin } })).data,
  });
  const options = (users ?? []).map((u) => ({ value: u.id, label: u.fullName, hint: u.email }));
  const create = useMutation({
    mutationFn: () => api.post(`${APPROVAL_BASE}/delegations`, { fromUserId: fromUserId || null, toUserId, startDate, endDate, reason: reason || null }),
    onSuccess: () => {
      toast.success(t('approvals.delegation.saved'));
      setToUserId('');
      setReason('');
      setError('');
      queryClient.invalidateQueries({ queryKey: ['requisition'] });
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const revoke = useMutation({
    mutationFn: (id: string) => api.post(`${APPROVAL_BASE}/delegations/${id}/cancel`),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['requisition'] }),
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });

  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('approvals.delegation.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-4">
        <p className="text-sm text-muted-foreground">{t('approvals.delegation.description')}</p>
        <div className="grid gap-3 sm:grid-cols-2">
          {canAdmin && (
            <ComboboxField label={t('approvals.delegation.from')} value={fromUserId} options={options} onChange={setFromUserId}
              placeholder={t('approvals.delegation.fromPlaceholder')} hint={t('approvals.delegation.fromHint')} />
          )}
          <ComboboxField label={t('approvals.delegation.to')} required value={toUserId} options={options} onChange={setToUserId}
            placeholder={t('approvals.delegation.toPlaceholder')} />
          <Field label={t('approvals.delegation.start')} required><DateInput value={startDate} onChange={setStartDate} /></Field>
          <Field label={t('approvals.delegation.end')} required><DateInput value={endDate} onChange={setEndDate} /></Field>
          <Field label={t('approvals.delegation.reason')} className="sm:col-span-2"><Input value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        </div>
        <FormError message={error} />
        <div className="flex justify-end">
          <Button onClick={() => create.mutate()} disabled={!toUserId || !startDate || !endDate || create.isPending}><UserPlus aria-hidden />{t('approvals.delegation.add')}</Button>
        </div>
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full text-sm">
            <tbody>
              {(delegations ?? []).map((d) => (
                <tr key={d.id} className="border-t border-border first:border-t-0">
                  <td className="px-2 py-1.5">
                    {t('approvals.delegation.row', { from: d.fromUserName, to: d.toUserName })}
                    <span className="block text-xs text-muted-foreground">{formatDate(d.startDate)} – {formatDate(d.endDate)}{d.reason ? ` · ${d.reason}` : ''}</span>
                  </td>
                  <td className="px-2 py-1.5"><StatusBadge status={d.isActive ? 'Active' : 'Inactive'} label={t(d.isActive ? 'approvals.delegation.active' : 'approvals.delegation.revoked')} tone={d.isActive ? 'success' : 'neutral'} /></td>
                  <td className="px-2 py-1 text-right">
                    {d.isActive && (
                      <Button size="sm" variant="ghost" onClick={() => revoke.mutate(d.id)} aria-label={t('approvals.delegation.revoke')}><XCircle aria-hidden />{t('approvals.delegation.revoke')}</Button>
                    )}
                  </td>
                </tr>
              ))}
              {(delegations ?? []).length === 0 && <tr><td className="px-2 py-4 text-center text-muted-foreground">{t('approvals.delegation.none')}</td></tr>}
            </tbody>
          </table>
        </div>
      </CardContent>
    </Card>
  );
}
