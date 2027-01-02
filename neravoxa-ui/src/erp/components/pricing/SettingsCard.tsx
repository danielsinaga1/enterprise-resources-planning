/** Pengaturan batas kredit: cara pemeriksaan (nonaktif / peringatan / tolak) dan apakah pesanan terbuka ikut dihitung. */
import { useEffect, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Switch } from '@/components/ui/switch';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { FormError } from '../sales/dialog-parts-b';
import { CREDIT_MODES, SP_BASE, errorMessage, useCreditSettings, type CreditMode } from './common';

export default function SettingsCard() {
  const { t } = useTranslation('pricing');
  const queryClient = useQueryClient();
  const { data } = useCreditSettings();
  const canManage = !!data?.canManageCredit;
  const [f, setF] = useState<{ mode: CreditMode; includeOpenOrders: boolean }>({ mode: 'Off', includeOpenOrders: true });
  const [error, setError] = useState('');
  useEffect(() => {
    if (data) setF({ mode: data.mode, includeOpenOrders: data.includeOpenOrders });
  }, [data]);
  const save = useMutation({
    mutationFn: () => api.put(`${SP_BASE}/settings`, f),
    onSuccess: () => { toast.success(t('settings.saved')); queryClient.invalidateQueries({ queryKey: ['sales-pricing'] }); setError(''); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Card>
      <CardHeader><CardTitle className="text-base">{t('settings.title')}</CardTitle></CardHeader>
      <CardContent className="space-y-4">
        <fieldset disabled={!canManage} className="space-y-4">
          <legend className="sr-only">{t('settings.mode')}</legend>
          <div role="radiogroup" aria-label={t('settings.mode')} className="grid gap-2 sm:grid-cols-3">
            {CREDIT_MODES.map((m) => (
              <label key={m} className={`flex cursor-pointer flex-col gap-1 rounded-md border p-3 text-sm ${f.mode === m ? 'border-primary bg-primary-subtle/40' : 'border-border'}`}>
                <span className="flex items-center gap-2 font-medium">
                  <input type="radio" name="credit-mode" value={m} checked={f.mode === m} onChange={() => setF({ ...f, mode: m })} className="accent-primary" />
                  {t(`settings.modes.${m}.label`)}
                </span>
                <span className="text-xs text-muted-foreground">{t(`settings.modes.${m}.hint`)}</span>
              </label>
            ))}
          </div>
          <div className="space-y-1">
            <label className="flex items-center gap-3">
              <Switch checked={f.includeOpenOrders} onCheckedChange={(v: boolean) => setF({ ...f, includeOpenOrders: v })} disabled={!canManage} />
              <span className="text-sm">{t('settings.openOrders')}</span>
            </label>
            <p className="pl-12 text-xs text-muted-foreground">{t('settings.openOrdersHint')}</p>
          </div>
        </fieldset>
        {data && <p className="text-sm text-muted-foreground">{t('settings.summary', { limited: data.customersWithLimit, hold: data.customersOnHold })}</p>}
        <p className="text-xs text-muted-foreground">{t('settings.holdNote')}</p>
        {!canManage && <p className="text-xs text-muted-foreground">{t('settings.noCap')}</p>}
        <FormError message={error} />
        {canManage && (
          <div className="flex justify-end">
            <Button onClick={() => save.mutate()} disabled={save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
          </div>
        )}
      </CardContent>
    </Card>
  );
}
