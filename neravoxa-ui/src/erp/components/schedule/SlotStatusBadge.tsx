import { useTranslation } from 'react-i18next';
import { StatusBadge } from '@/components/shared';
import { SLOT_TONE, type SlotStatus } from './common';

interface SlotLike {
  status: SlotStatus;
  daysLate: number;
  onTime?: boolean | null;
  partial?: boolean;
}

/** Label status jadwal: terkirim (tepat waktu / terlambat n hari), terlambat n hari, hari ini, segera, akan datang, tanpa tanggal. */
export function useSlotStatusLabel() {
  const { t } = useTranslation('schedule');
  return (s: SlotLike) => {
    if (s.status === 'Delivered') return s.onTime === false ? t('status.deliveredLate', { count: s.daysLate }) : t('status.Delivered');
    if (s.status === 'Overdue') return t('status.overdueDays', { count: s.daysLate });
    return t(`status.${s.status}`);
  };
}

export default function SlotStatusBadge({ slot }: { slot: SlotLike }) {
  const { t } = useTranslation('schedule');
  const label = useSlotStatusLabel();
  const tone = slot.status === 'Delivered' && slot.onTime === false ? 'warning' : SLOT_TONE[slot.status];
  return (
    <span className="inline-flex flex-wrap items-center gap-1">
      <StatusBadge status={slot.status} label={label(slot)} tone={tone} />
      {slot.partial && <span className="text-xs text-muted-foreground">{t('status.partial')}</span>}
    </span>
  );
}
