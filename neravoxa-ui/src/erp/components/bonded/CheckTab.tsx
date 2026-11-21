/**
 * Pemeriksaan kelengkapan IT Inventory: STT / surat jalan / gerakan manual berisi barang KB di gudang berikat yang
 * belum tercatat di dokumen pabean, pemusnahan scrap tanpa dokumen pabean, dan item yang bergerak di gudang berikat tanpa
 * kelompok barang KB.
 */
import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, CheckCircle2, FilePlus2 } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { DateInput, Field, StatCard } from '@/components/shared';
import DocumentDialog from './DocumentDialog';
import { KB_BASE, qty, type Direction, type Num, type SourceType } from './common';

interface SourceRow {
  sourceId: string;
  number: string;
  date: string;
  partyName?: string | null;
  lineCount?: number;
  movementType?: 'In' | 'Out';
  itemName?: string;
  quantity?: Num;
  unit?: string;
  source?: string;
}

interface CheckData {
  since: string;
  enabled: boolean;
  receipts: SourceRow[];
  deliveries: SourceRow[];
  movements: SourceRow[];
  scraps?: SourceRow[];
  unclassifiedItems: Array<{ itemId: string; itemCode: string; itemName: string; unit: string; movementCount: number }>;
  summary: { receipts: number; deliveries: number; movements: number; scraps?: number; unclassifiedItems: number; total: number };
}

export default function CheckTab({ canEdit, onOpenItems }: { canEdit: boolean; onOpenItems: () => void }) {
  const { t } = useTranslation('bonded');
  const [since, setSince] = useState('');
  const [create, setCreate] = useState<{ direction: Direction; sourceType: SourceType; sourceId: string; number: string } | null>(null);
  const { data, isLoading } = useQuery({
    queryKey: ['bonded', 'check', since],
    queryFn: async () => (await api.get<CheckData>(`${KB_BASE}/reports/check`, { params: { since: since || undefined } })).data,
  });
  const s = data?.summary;

  const section = (title: string, rows: SourceRow[], sourceType: SourceType, direction: (r: SourceRow) => Direction) => (
    <Card>
      <CardHeader><CardTitle className="text-base">{title} <span className="text-muted-foreground">({rows.length})</span></CardTitle></CardHeader>
      <CardContent>
        {rows.length === 0 ? (
          <p className="flex items-center gap-1.5 text-sm text-success-text"><CheckCircle2 className="size-4" aria-hidden />{t('check.allRecorded')}</p>
        ) : (
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <tbody>
                {rows.map((r) => (
                  <tr key={r.sourceId} className="border-t border-border first:border-t-0">
                    <td className="px-2 py-1.5">
                      <span className="font-medium">{r.number}</span>
                      <span className="block text-xs text-muted-foreground">
                        {formatDate(r.date)}{r.partyName ? ` · ${r.partyName}` : ''}{r.itemName ? ` · ${r.itemName} ${qty(r.quantity)} ${r.unit ?? ''}` : ''}
                      </span>
                    </td>
                    <td className="px-2 py-1 text-right">
                      {canEdit && (
                        <Button size="sm" variant="outline" onClick={() => setCreate({ direction: direction(r), sourceType, sourceId: r.sourceId, number: r.number })}>
                          <FilePlus2 aria-hidden />{t('check.record')}
                        </Button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </CardContent>
    </Card>
  );

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t('check.since')} hint={data ? t('check.sinceHint', { date: formatDate(data.since) }) : undefined} className="w-56">
          <DateInput value={since} onChange={setSince} />
        </Field>
      </div>
      {data && !data.enabled && (
        <p className="flex items-center gap-1.5 rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text" role="status">
          <AlertTriangle className="size-4 shrink-0" aria-hidden />{t('check.disabled')}
        </p>
      )}
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-5">
        <StatCard label={t('check.cards.receipts')} loading={isLoading} value={s ? String(s.receipts) : '—'} />
        <StatCard label={t('check.cards.deliveries')} loading={isLoading} value={s ? String(s.deliveries) : '—'} />
        <StatCard label={t('check.cards.movements')} loading={isLoading} value={s ? String(s.movements) : '—'} />
        <StatCard label={t('check.cards.scraps')} loading={isLoading} value={s ? String(s.scraps ?? 0) : '—'} />
        <StatCard label={t('check.cards.unclassified')} loading={isLoading} value={s ? String(s.unclassifiedItems) : '—'} />
      </section>
      {data && (
        <>
          {section(t('check.receipts'), data.receipts, 'GoodsReceipt', () => 'In')}
          {section(t('check.deliveries'), data.deliveries, 'DeliveryOrder', () => 'Out')}
          {section(t('check.movements'), data.movements, 'StockMovement', (r) => (r.movementType === 'In' ? 'In' : 'Out'))}
          {section(t('check.scraps'), (data.scraps ?? []).map((r) => ({ ...r, partyName: r.source ? t(`scrap.sources.${r.source}`) : null })),
            'KbScrap', () => 'Out')}
          <Card>
            <CardHeader>
              <CardTitle className="flex flex-wrap items-center justify-between gap-2 text-base">
                <span>{t('check.unclassified')} <span className="text-muted-foreground">({data.unclassifiedItems.length})</span></span>
                {data.unclassifiedItems.length > 0 && canEdit && <Button size="sm" variant="outline" onClick={onOpenItems}>{t('check.classify')}</Button>}
              </CardTitle>
            </CardHeader>
            <CardContent>
              {data.unclassifiedItems.length === 0 ? (
                <p className="flex items-center gap-1.5 text-sm text-success-text"><CheckCircle2 className="size-4" aria-hidden />{t('check.allClassified')}</p>
              ) : (
                <>
                  <p className="mb-2 text-sm text-muted-foreground">{t('check.unclassifiedHint')}</p>
                  <ul className="grid gap-1 text-sm sm:grid-cols-2">
                    {data.unclassifiedItems.map((i) => (
                      <li key={i.itemId}>{i.itemName} <span className="text-xs text-muted-foreground">{i.itemCode} · {t('check.movementCount', { count: i.movementCount })}</span></li>
                    ))}
                  </ul>
                </>
              )}
            </CardContent>
          </Card>
        </>
      )}
      {create && (
        <DocumentDialog direction={create.direction}
          preselect={{ sourceType: create.sourceType, sourceId: create.sourceId, number: create.number }}
          onClose={() => setCreate(null)} />
      )}
    </div>
  );
}
