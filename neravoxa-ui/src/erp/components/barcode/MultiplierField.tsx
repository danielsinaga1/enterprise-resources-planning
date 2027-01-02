import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { NumberInput } from '@/components/ui/number-input';
import { Field } from '@/components/shared';

/** Pengali per pindai untuk barang banyak/curah: pindai sekali, tambah N. Kosong atau 0 dianggap 1. */
export default function MultiplierField({ value, onChange }: { value: number; onChange: (v: number) => void }) {
  const { t } = useTranslation('barcode');
  const [text, setText] = useState(String(value));
  return (
    <Field label={t('scan.multiplier')} hint={t('scan.multiplierHint')} className="max-w-xs">
      <NumberInput className="num h-11 text-right" min={0} step="any" inputMode="decimal" value={text}
        onChange={(e) => { setText(e.target.value); onChange(Number(e.target.value) > 0 ? Number(e.target.value) : 1); }}
        onBlur={() => setText(String(value))} />
    </Field>
  );
}
