/** Input periode bulanan konsolidasi; nilai tak valid/kosong tidak diteruskan. */
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Input } from '@/components/ui/input';
import { Field } from '@/components/shared';
import { isPeriod } from './common';

export default function PeriodField({ period, onChange }: { period: string; onChange: (period: string) => void }) {
  const { t } = useTranslation('consolidation');
  const [value, setValue] = useState(period);
  useEffect(() => setValue(period), [period]);
  return (
    <Field label={t('page.period')} className="w-44">
      <Input type="month" value={value} onChange={(e) => {
        setValue(e.target.value);
        if (isPeriod(e.target.value)) onChange(e.target.value);
      }} />
    </Field>
  );
}
