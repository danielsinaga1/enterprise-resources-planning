/**
 * Sales pada detail invoice penjualan: sales efektif (dari invoice, Sales Order asal, atau bawaan pelanggan), komisi yang
 * sudah dihitung, dan penggantian sales selama komisinya belum dihitung.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { can } from '@/lib/permissions';
import { Button } from '@/components/ui/button';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Field } from '@/components/shared';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { useSalespeople } from '../pricing/common';
import { errorMessage, rupiah, type InvoiceSalesperson } from './common';

export default function InvoiceSalespersonPanel({ invoiceId, cancelled }: { invoiceId: string; cancelled: boolean }) {
  const { t } = useTranslation('incentive');
  const queryClient = useQueryClient();
  const canEdit = can('sales_invoice', 'edit');
  const [editing, setEditing] = useState(false);
  const [value, setValue] = useState(NONE_VALUE);
  const { data } = useQuery({
    queryKey: ['sales-invoice-salesperson', invoiceId],
    queryFn: async () => (await api.get<InvoiceSalesperson>(`/sales/invoices/${invoiceId}/salesperson`)).data,
  });
  const { data: salespeople } = useSalespeople(true, editing);
  const save = useMutation({
    mutationFn: async () => (await api.put<InvoiceSalesperson>(`/sales/invoices/${invoiceId}/salesperson`, { salespersonId: value === NONE_VALUE ? null : value })).data,
    onSuccess: () => {
      toast.success(t('invoice.saved'));
      setEditing(false);
      queryClient.invalidateQueries({ queryKey: ['sales-invoice-salesperson', invoiceId] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  if (!data) return null;
  const canChange = canEdit && !cancelled && !data.locked;
  return (
    <section className="border-b border-border px-6 py-4" aria-label={t('invoice.title')}>
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-xs text-muted-foreground">{t('invoice.title')}</p>
          <p className="text-sm font-medium">{data.salespersonName ? `${data.salespersonName} · ${data.salespersonCode}` : t('invoice.none')}</p>
          {data.source && <p className="text-xs text-muted-foreground">{t(`invoice.source.${data.source}`)}</p>}
          {data.locked && (
            <p className="text-xs text-muted-foreground">
              {t('invoice.commission', { amount: rupiah(data.commission), runs: data.commissionRuns.map((r) => r.runNumber).join(', ') })}
            </p>
          )}
        </div>
        {canChange && !editing && (
          <Button variant="outline" size="sm" onClick={() => { setValue(data.salespersonId ?? NONE_VALUE); setEditing(true); }}>{t('invoice.change')}</Button>
        )}
      </div>
      {editing && (
        <div className="mt-3 flex flex-wrap items-end gap-2">
          <Field label={t('invoice.title')} className="w-full sm:w-64">
            {(control) => (
              <Select value={value} onValueChange={setValue}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value={NONE_VALUE}>{t('invoice.followDefault')}</SelectItem>
                  {(salespeople ?? []).map((s) => <SelectItem key={s.id} value={s.id}>{s.code} · {s.name}</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          <Button size="sm" onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
          <Button size="sm" variant="ghost" onClick={() => setEditing(false)} disabled={save.isPending}>{t('common.cancel')}</Button>
        </div>
      )}
    </section>
  );
}
