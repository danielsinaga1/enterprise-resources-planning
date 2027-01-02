import React, { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import api from '@/lib/api';
import { Plus, Trash2 } from 'lucide-react';
import { formatRupiah } from '@/lib/format';
import { todayIso } from '@/lib/dates';
import { PickerSelect } from '@/components/sales-a/PickerSelect';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { OptionSelect } from '@/components/sales-a/OptionSelect';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { DateInput, Field } from '@/components/shared';
import {
  FooterButton,
  FormDialogBody,
  FormDialogFooter,
  FormDialogHeader,
  FormError,
  TableRegion,
} from '@/components/sales-a/overlay-parts';
import { formDialogClass, formShellClass, numberInputClass } from '@/components/sales-a/overlay-classes';
import { toast } from 'sonner';
import CreditStatusNote from '@/components/pricing/CreditStatusNote';
import { suggestPrice, suggestionLabel, useCreditStatus, useSalespeople } from '@/components/pricing/common';
import { unitOptions } from '@/components/sales-a/invoice-units';

interface SOItem {
  id: string;
  /** Id baris SO yang diedit (jadwal kirim baris itu ikut pindah ke baris baru). */
  sourceItemId?: string;
  /** product = dikirim lewat Surat Jalan; service = jasa, langsung ditagih di invoice. */
  itemType: 'product' | 'service';
  serviceItemId: string;
  inventoryItemId: string;
  itemName: string;
  quantity: number;
  unit: string;
  rate: number;
  discount: number;
  description: string;
  /** Keterangan asal harga & diskon baris ini (daftar harga / aturan diskon); kosong bila diisi manual. */
  priceFrom: string;
}

const UNITS = ['Kg', 'Ton', 'Sak', 'Liter', 'Pcs', 'Box', 'Unit', 'Set', 'Meter', 'Jasa'];

const defaultItem = (): SOItem => ({
  id: crypto.randomUUID(),
  itemType: 'product',
  serviceItemId: '',
  inventoryItemId: '',
  itemName: '',
  quantity: 1,
  unit: 'Kg',
  rate: 0,
  discount: 0,
  description: '',
  priceFrom: '',
});

interface Props {
  isOpen: boolean;
  onClose: () => void;
  editTarget?: any | null;
}

const SalesOrderModal: React.FC<Props> = ({ isOpen, onClose, editTarget }) => {
  const { t } = useTranslation('sales');
  const { t: tp } = useTranslation('pricing');
  const isEdit = Boolean(editTarget?.id);
  const today = todayIso();

  const [date, setDate] = useState(today);
  const [expectedDelivery, setExpectedDelivery] = useState('');
  const [partyId, setPartyId] = useState('');
  const [customerRefNo, setCustomerRefNo] = useState('');
  const [notes, setNotes] = useState('');
  const [potongan, setPotongan] = useState(0);
  const [biayaLain, setBiayaLain] = useState(0);
  const [taxPct, setTaxPct] = useState(0);
  const [items, setItems] = useState<SOItem[]>([defaultItem()]);
  // Source quotation link (edit keeps it; "dari penawaran" prefill sets it).
  const [quotationId, setQuotationId] = useState<string | null>(null);
  const [quotationNumber, setQuotationNumber] = useState('');
  // Sales: bawaan pelanggan sampai dipilih manual (atau SO yang diedit sudah punya sales).
  const [salespersonId, setSalespersonId] = useState('');
  const [salespersonTouched, setSalespersonTouched] = useState(false);
  const [error, setError] = useState('');

  const queryClient = useQueryClient();

  const partyPicker = usePartyPicker({ type: 'Customer', selectedId: partyId || null, known: editTarget?.customer ?? null });
  const { data: customerTerms } = useCreditStatus(isOpen ? partyId || null : null);
  const { data: salespeople } = useSalespeople(false, isOpen);
  useEffect(() => {
    if (!isOpen || salespersonTouched || !customerTerms || customerTerms.partyId !== partyId) return;
    setSalespersonId(customerTerms.salespersonId ?? '');
  }, [isOpen, salespersonTouched, customerTerms, partyId]);
  const salespersonOptions = useMemo(
    () => (salespeople ?? []).filter((sp) => sp.isActive || sp.id === salespersonId).map((sp) => ({ value: sp.id, label: `${sp.code} · ${sp.name}` })),
    [salespeople, salespersonId],
  );

  const { data: inventoryItems } = useQuery({
    queryKey: ['inventory-items-active'],
    queryFn: async () => {
      const res = await api.get('/inventory/items');
      const all: any[] = res.data.data ?? res.data;
      return all.filter((i: any) => i.isActive !== false);
    },
  });

  const { data: serviceItems } = useQuery({
    queryKey: ['service-items', 'so-picker'],
    queryFn: async () => {
      const res = await api.get('/service-items', { params: { limit: 500 } });
      const all: any[] = res.data.data ?? res.data;
      return all.filter((s: any) => s.isActive !== false);
    },
    enabled: isOpen,
  });
  const serviceOptions = useMemo(
    () => (serviceItems || []).map((s: any) => ({ value: s.id, label: s.name, subtitle: s.code })),
    [serviceItems],
  );
  const onPickService = (rowId: string, svcId: string) => {
    const svc = serviceItems?.find((s: any) => s.id === svcId);
    if (!svc) return;
    updateItem(rowId, { serviceItemId: svcId, itemName: svc.name, unit: svc.unit || 'Jasa', rate: Number(svc.defaultRate) || 0, discount: 0, priceFrom: '' });
    const row = items.find((x) => x.id === rowId);
    void applySuggestedPrice(rowId, { serviceItemId: svcId }, row?.quantity ?? 1);
  };

  /** Isi harga & diskon baris dari daftar harga (pelanggan → bawaan); tidak mengubah apa pun bila tidak ada harga. */
  const applySuggestedPrice = async (rowId: string, target: { inventoryItemId?: string; serviceItemId?: string }, quantity: number, customer = partyId) => {
    const p = await suggestPrice({ partyId: customer, date, quantity, ...target });
    if (!p) return;
    setItems((arr) => arr.map((it) => (it.id === rowId
      && (target.inventoryItemId ? it.inventoryItemId === target.inventoryItemId : it.serviceItemId === target.serviceItemId)
      ? { ...it, rate: p.rate ?? it.rate, discount: p.discount, priceFrom: suggestionLabel(p, tp) } : it)));
  };
  const rowTarget = (it: SOItem) => (it.itemType === 'service'
    ? (it.serviceItemId ? { serviceItemId: it.serviceItemId } : null)
    : (it.inventoryItemId ? { inventoryItemId: it.inventoryItemId } : null));

  // Ganti pelanggan → harga baris yang berasal dari daftar harga (atau masih 0) diusulkan ulang.
  useEffect(() => {
    if (!isOpen) return;
    for (const it of items) {
      const target = rowTarget(it);
      if (target && (it.priceFrom || !it.rate)) void applySuggestedPrice(it.id, target, it.quantity, partyId);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [partyId]);

  useEffect(() => {
    if (!isOpen) return;
    if (editTarget) {
      setDate(editTarget.date ? new Date(editTarget.date).toISOString().split('T')[0] : today);
      setQuotationId(editTarget.quotationId ?? null);
      setQuotationNumber(editTarget.quotation?.quotationNumber ?? editTarget.quotationNumber ?? '');
      setExpectedDelivery(editTarget.expectedDelivery ? new Date(editTarget.expectedDelivery).toISOString().split('T')[0] : '');
      setPartyId(editTarget.partyId || '');
      setCustomerRefNo(editTarget.customerRefNo || '');
      setNotes(editTarget.notes || '');
      setPotongan(Number(editTarget.potongan) || 0);
      setBiayaLain(Number(editTarget.biayaLain) || 0);
      setTaxPct(Number(editTarget.taxPct) || 0);
      setSalespersonId(editTarget.salespersonId || '');
      setSalespersonTouched(!!editTarget.id);
      if (editTarget.items?.length) {
        setItems(editTarget.items.map((it: any) => ({
          id: crypto.randomUUID(),
          sourceItemId: editTarget.id ? it.id : undefined,
          itemType: it.itemType === 'service' ? 'service' : 'product',
          serviceItemId: it.serviceItemId || '',
          inventoryItemId: it.inventoryItemId || '',
          itemName: it.itemName || '',
          quantity: Number(it.quantity) || 1,
          unit: it.unit || 'Kg',
          rate: Number(it.rate) || 0,
          discount: Number(it.discount) || 0,
          description: it.description || '',
          priceFrom: '',
        })));
      } else {
        setItems([defaultItem()]);
      }
    } else {
      setDate(today);
      setExpectedDelivery('');
      setPartyId('');
      setCustomerRefNo('');
      setNotes('');
      setPotongan(0);
      setBiayaLain(0);
      setTaxPct(0);
      setItems([defaultItem()]);
      setQuotationId(null);
      setQuotationNumber('');
      setSalespersonId('');
      setSalespersonTouched(false);
    }
    setError('');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isOpen, editTarget?.id, editTarget?.quotationId]);


  const itemOptions = useMemo(
    () => (inventoryItems || []).map((i: any) => ({ value: i.id, label: i.name, subtitle: i.code })),
    [inventoryItems],
  );

  const computeAmount = (qty: number, rate: number, disc: number) => {
    const gross = qty * rate;
    return Math.round(gross * (1 - disc / 100) * 100) / 100;
  };

  const totals = useMemo(() => {
    const subtotal = items.reduce((s, it) => s + computeAmount(it.quantity, it.rate, it.discount), 0);
    const afterDisc = Math.max(0, subtotal - potongan);
    const tax = afterDisc * (taxPct / 100);
    const grandTotal = afterDisc + tax + biayaLain;
    return { subtotal, tax, grandTotal };
  }, [items, potongan, biayaLain, taxPct]);

  const updateItem = (id: string, patch: Partial<SOItem>) => {
    setItems((arr) => arr.map((it) => (it.id === id ? { ...it, ...patch } : it)));
  };

  const onPickInventory = (rowId: string, invId: string) => {
    const inv = inventoryItems?.find((i: any) => i.id === invId);
    if (!inv) return;
    updateItem(rowId, {
      inventoryItemId: invId,
      itemName: inv.name,
      unit: inv.unit || 'Kg',
      priceFrom: '',
    });
    const row = items.find((x) => x.id === rowId);
    void applySuggestedPrice(rowId, { inventoryItemId: invId }, row?.quantity ?? 1);
  };

  /** Kuantitas berubah → tingkat harga bisa berubah; diusulkan ulang hanya bila harga baris dari daftar harga. */
  const onQuantityChange = (it: SOItem, quantity: number) => {
    updateItem(it.id, { quantity });
    const target = rowTarget(it);
    if (target && it.priceFrom) void applySuggestedPrice(it.id, target, quantity);
  };

  const mutation = useMutation({
    mutationFn: async () => {
      const payload = {
        date,
        expectedDelivery: expectedDelivery || null,
        partyId,
        customerRefNo: customerRefNo || null,
        quotationId,
        salespersonId: salespersonId || null,
        notes: notes || null,
        potongan,
        biayaLain,
        taxPct,
        items: items.map((it) => ({
          itemType: it.itemType,
          serviceItemId: it.itemType === 'service' ? (it.serviceItemId || null) : null,
          inventoryItemId: it.itemType === 'service' ? null : (it.inventoryItemId || null),
          itemName: it.itemName,
          quantity: it.quantity,
          unit: it.unit,
          rate: it.rate,
          discount: it.discount,
          amount: computeAmount(it.quantity, it.rate, it.discount),
          description: it.description || null,
          sourceItemId: isEdit ? (it.sourceItemId ?? null) : null,
        })),
      };
      if (isEdit) {
        const res = await api.put(`/sales-orders/${editTarget.id}`, payload);
        return res.data;
      }
      const res = await api.post('/sales-orders', payload);
      return res.data;
    },
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['sales-orders'] });
      if (isEdit) queryClient.invalidateQueries({ queryKey: ['sales-order-schedule', editTarget.id] });
      toast.success(isEdit ? t('salesOrderModal.toast.updated') : t('salesOrderModal.toast.created'));
      onClose();
    },
    onError: (err: any) => {
      const msg = err?.response?.data?.error || err?.response?.data?.message || err?.message || t('salesOrderModal.errors.saveFailed');
      setError(msg);
    },
  });

  const handleSubmit = () => {
    setError('');
    if (!partyId) { setError(t('salesOrderModal.errors.customerRequired')); return; }
    if (items.length === 0) { setError(t('salesOrderModal.errors.noItems')); return; }
    for (let i = 0; i < items.length; i++) {
      const it = items[i];
      if (!it.itemName) { setError(t('salesOrderModal.errors.itemNameRequired', { row: i + 1 })); return; }
      if (it.quantity <= 0) { setError(t('salesOrderModal.errors.qtyPositive', { row: i + 1 })); return; }
    }
    mutation.mutate();
  };

  const num = (setter: (n: number) => void) => (e: React.ChangeEvent<HTMLInputElement>) => setter(Number(e.target.value));

  return (
    <Dialog open={isOpen} onOpenChange={(open) => !open && !mutation.isPending && onClose()}>
      <DialogContent className={`${formDialogClass} sm:max-w-5xl`}>
        <form
          noValidate
          onSubmit={(e) => { e.preventDefault(); handleSubmit(); }}
          className={formShellClass}
        >
          <FormDialogHeader>
            <DialogTitle>{isEdit ? t('salesOrderModal.titleEdit') : t('salesOrderModal.titleCreate')}</DialogTitle>
            <DialogDescription>{t('salesOrderModal.description')}</DialogDescription>
          </FormDialogHeader>

          <FormDialogBody>
            {quotationId && (
              <p className="rounded-md bg-info-subtle px-3 py-2 text-xs text-info-text">
                {t('salesOrderModal.fromQuotation')} <span className="font-mono font-semibold">{quotationNumber || '—'}</span>
              </p>
            )}
            <div className="grid grid-cols-1 gap-3 md:grid-cols-2 lg:grid-cols-4">
              <Field label={t('salesOrderModal.fields.date')}>
                {(c) => <DateInput id={c.id} value={date} onChange={setDate} />}
              </Field>
              <Field label={t('salesOrderModal.fields.expectedDelivery')}>
                {(c) => <DateInput id={c.id} value={expectedDelivery} onChange={setExpectedDelivery} />}
              </Field>
              <Field label={t('salesOrderModal.fields.customer')} required className="md:col-span-2">
                {() => (
                  <PickerSelect
                    aria-label={t('salesOrderModal.fields.customer')}
                    value={partyId}
                    onChange={setPartyId}
                    {...partyPicker.pickerProps}
                    placeholder={t('salesOrderModal.fields.customerPlaceholder')}
                  />
                )}
              </Field>
              <Field label={t('salesOrderModal.fields.customerRefNo')}>
                <Input value={customerRefNo} onChange={(e) => setCustomerRefNo(e.target.value)} placeholder={t('salesOrderModal.fields.optional')} autoComplete="off" />
              </Field>
              <Field label={tp('salesperson.label')} hint={!salespersonTouched && customerTerms?.salespersonId ? tp('salesperson.fromCustomer') : undefined}>
                {(c) => (
                  <OptionSelect
                    id={c.id}
                    aria-label={tp('salesperson.label')}
                    value={salespersonId}
                    onChange={(v) => { setSalespersonId(v); setSalespersonTouched(true); }}
                    options={salespersonOptions}
                    emptyLabel={tp('salesperson.none')}
                  />
                )}
              </Field>
              <Field label={t('salesOrderModal.fields.notes')} className="md:col-span-2">
                <Input value={notes} onChange={(e) => setNotes(e.target.value)} placeholder={t('salesOrderModal.fields.optional')} autoComplete="off" />
              </Field>
            </div>

            <div className="overflow-hidden rounded-lg border border-border">
              <TableRegion label={t('salesOrderModal.table.label')} className="rounded-none border-0">
                <table className="min-w-[880px] w-full text-sm">
                  <thead className="bg-muted/50">
                    <tr>
                      <th scope="col" className="px-3 py-2 text-left text-xs font-medium">{t('salesOrderModal.table.item')}</th>
                      <th scope="col" className="w-24 px-3 py-2 text-right text-xs font-medium">{t('salesOrderModal.table.qty')}</th>
                      <th scope="col" className="w-24 px-3 py-2 text-left text-xs font-medium">{t('salesOrderModal.table.unit')}</th>
                      <th scope="col" className="w-32 px-3 py-2 text-right text-xs font-medium">{t('salesOrderModal.table.rate')}</th>
                      <th scope="col" className="w-20 px-3 py-2 text-right text-xs font-medium">{t('salesOrderModal.table.discount')}</th>
                      <th scope="col" className="w-32 px-3 py-2 text-right text-xs font-medium">{t('salesOrderModal.table.subtotal')}</th>
                      <th scope="col" className="w-12 px-1 py-2"><span className="sr-only">{t('salesOrderModal.table.actions')}</span></th>
                    </tr>
                  </thead>
                  <tbody>
                    {items.map((it, idx) => (
                      <tr key={it.id} className="border-t border-border">
                        <td className="px-3 py-2">
                          <div className="flex gap-2">
                            <OptionSelect
                              aria-label={t('salesOrderModal.table.typeRow', { row: idx + 1 })}
                              value={it.itemType}
                              onChange={(v) => updateItem(it.id, v === 'service'
                                ? { itemType: 'service', inventoryItemId: '', unit: 'Jasa' }
                                : { itemType: 'product', serviceItemId: '' })}
                              options={[
                                { value: 'product', label: t('salesOrderModal.table.product') },
                                { value: 'service', label: t('salesOrderModal.table.service') },
                              ]}
                              className="w-28 shrink-0"
                            />
                            <div className="min-w-0 flex-1">
                              {it.itemType === 'service' ? (
                                <PickerSelect
                                  aria-label={t('salesOrderModal.table.itemRow', { row: idx + 1 })}
                                  value={it.serviceItemId}
                                  onChange={(v) => onPickService(it.id, v)}
                                  options={serviceOptions}
                                  placeholder={t('salesOrderModal.table.servicePlaceholder')}
                                />
                              ) : (
                                <PickerSelect
                                  aria-label={t('salesOrderModal.table.itemRow', { row: idx + 1 })}
                                  value={it.inventoryItemId}
                                  onChange={(v) => onPickInventory(it.id, v)}
                                  options={itemOptions}
                                  placeholder={t('salesOrderModal.table.itemPlaceholder')}
                                />
                              )}
                            </div>
                          </div>
                        </td>
                        <td className="px-3 py-2">
                          <NumberInput
                            aria-label={t('salesOrderModal.table.qtyRow', { row: idx + 1 })}
                            value={it.quantity}
                            onChange={(e) => onQuantityChange(it, Number(e.target.value))}
                            className={numberInputClass}
                            min={0}
                            step="0.001"
                          />
                        </td>
                        <td className="px-3 py-2">
                          <OptionSelect
                            aria-label={t('salesOrderModal.table.unitRow', { row: idx + 1 })}
                            value={it.unit}
                            onChange={(v) => updateItem(it.id, { unit: v })}
                            options={unitOptions(UNITS, it.unit)}
                          />
                        </td>
                        <td className="px-3 py-2">
                          <NumberInput
                            aria-label={t('salesOrderModal.table.rateRow', { row: idx + 1 })}
                            value={it.rate}
                            onChange={(e) => updateItem(it.id, { rate: Number(e.target.value), priceFrom: '' })}
                            className={numberInputClass}
                            min={0}
                          />
                          {it.priceFrom && <p className="mt-0.5 truncate text-right text-[11px] text-muted-foreground" title={it.priceFrom}>{it.priceFrom}</p>}
                        </td>
                        <td className="px-3 py-2">
                          <NumberInput
                            aria-label={t('salesOrderModal.table.discountRow', { row: idx + 1 })}
                            value={it.discount}
                            onChange={(e) => updateItem(it.id, { discount: Number(e.target.value), priceFrom: '' })}
                            className={numberInputClass}
                            min={0}
                            max={100}
                          />
                        </td>
                        <td className="px-3 py-2 text-right tabular-nums">
                          {formatRupiah(computeAmount(it.quantity, it.rate, it.discount))}
                        </td>
                        <td className="px-1 text-center">
                          {items.length > 1 && (
                            <Button
                              variant="ghost"
                              size="icon-sm"
                              className="text-danger-text max-sm:size-11"
                              aria-label={t('salesOrderModal.table.removeRow', { row: idx + 1 })}
                              onClick={() => setItems((arr) => arr.filter((x) => x.id !== it.id))}
                            >
                              <Trash2 aria-hidden />
                            </Button>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </TableRegion>
              <div className="border-t border-border bg-muted/30 px-3 py-2">
                <Button variant="ghost" size="sm" className="text-primary max-sm:h-11" onClick={() => setItems((arr) => [...arr, defaultItem()])}>
                  <Plus aria-hidden /> {t('salesOrderModal.table.addRow')}
                </Button>
              </div>
            </div>

            <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
              <div className="grid gap-3 sm:grid-cols-3 md:grid-cols-1">
                <Field label={t('salesOrderModal.fields.discountAmount')}>
                  <NumberInput value={potongan} onChange={num(setPotongan)} className={numberInputClass} min={0} />
                </Field>
                <Field label={t('salesOrderModal.fields.taxPct')}>
                  <NumberInput value={taxPct} onChange={num(setTaxPct)} className={numberInputClass} min={0} max={100} />
                </Field>
                <Field label={t('salesOrderModal.fields.otherCosts')}>
                  <NumberInput value={biayaLain} onChange={num(setBiayaLain)} className={numberInputClass} />
                </Field>
              </div>
              <div className="space-y-1.5 rounded-lg border border-border bg-muted/30 p-3">
                <div className="flex justify-between text-sm">
                  <span className="text-muted-foreground">{t('salesOrderModal.totals.subtotal')}</span>
                  <span className="tabular-nums">{formatRupiah(totals.subtotal)}</span>
                </div>
                <div className="flex justify-between text-sm">
                  <span className="text-muted-foreground">{t('salesOrderModal.totals.tax', { pct: taxPct })}</span>
                  <span className="tabular-nums">{formatRupiah(totals.tax)}</span>
                </div>
                <div className="flex justify-between border-t border-border pt-1.5 text-base font-semibold">
                  <span>{t('salesOrderModal.totals.grandTotal')}</span>
                  <span className="tabular-nums text-primary">{formatRupiah(totals.grandTotal)}</span>
                </div>
              </div>
            </div>

            <CreditStatusNote partyId={partyId || null} orderValue={totals.grandTotal} />
            <FormError>{error}</FormError>
          </FormDialogBody>

          <FormDialogFooter>
            <FooterButton variant="ghost" onClick={onClose} disabled={mutation.isPending}>{t('salesOrderModal.cancel')}</FooterButton>
            <FooterButton type="submit" loading={mutation.isPending}>
              {mutation.isPending ? t('salesOrderModal.saving') : isEdit ? t('salesOrderModal.saveChanges') : t('salesOrderModal.saveDraft')}
            </FooterButton>
          </FormDialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
};

export default SalesOrderModal;
