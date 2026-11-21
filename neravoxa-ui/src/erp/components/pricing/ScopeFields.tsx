/**
 * Cakupan pelanggan × barang yang dipakai bersama aturan diskon, perjanjian rebate, dan aturan komisi:
 * pelanggan tertentu / grup pelanggan / semua × barang / jasa / grup barang / semua.
 */
import { useTranslation } from 'react-i18next';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { useInventoryItemOptions } from '../toll/common';
import { useCustomerGroups, useItemGroups, useServiceItemOptions, type ScopeRow } from './common';

export type CustomerScope = 'all' | 'party' | 'group';
export type ItemScope = 'all' | 'item' | 'service' | 'group';

export interface ScopeForm {
  customerType: CustomerScope;
  partyId: string;
  customerGroupId: string;
  itemType: ItemScope;
  inventoryItemId: string;
  serviceItemId: string;
  itemGroupId: string;
}

export function emptyScope(customerType: CustomerScope = 'all'): ScopeForm {
  return { customerType, partyId: '', customerGroupId: '', itemType: 'all', inventoryItemId: '', serviceItemId: '', itemGroupId: '' };
}

export function scopeFromRow(r: ScopeRow): ScopeForm {
  return {
    customerType: r.partyId ? 'party' : r.customerGroupId ? 'group' : 'all',
    partyId: r.partyId ?? '',
    customerGroupId: r.customerGroupId ?? '',
    itemType: r.inventoryItemId ? 'item' : r.serviceItemId ? 'service' : r.itemGroupId ? 'group' : 'all',
    inventoryItemId: r.inventoryItemId ?? '',
    serviceItemId: r.serviceItemId ?? '',
    itemGroupId: r.itemGroupId ?? '',
  };
}

/** Body API cakupan (field yang tidak dipakai dikirim null). */
export function scopeBody(f: ScopeForm) {
  return {
    partyId: f.customerType === 'party' ? f.partyId || null : null,
    customerGroupId: f.customerType === 'group' ? f.customerGroupId || null : null,
    inventoryItemId: f.itemType === 'item' ? f.inventoryItemId || null : null,
    serviceItemId: f.itemType === 'service' ? f.serviceItemId || null : null,
    itemGroupId: f.itemType === 'group' ? f.itemGroupId || null : null,
  };
}

/** Semua pilihan "tertentu/grup" sudah terisi. */
export function scopeComplete(f: ScopeForm): boolean {
  const customer = f.customerType === 'all' || (f.customerType === 'party' ? !!f.partyId : !!f.customerGroupId);
  const item = f.itemType === 'all' || (f.itemType === 'item' ? !!f.inventoryItemId : f.itemType === 'service' ? !!f.serviceItemId : !!f.itemGroupId);
  return customer && item;
}

type TFn = (key: string, opts?: Record<string, unknown>) => string;

export function customerScopeLabel(r: ScopeRow, t: TFn): string {
  if (r.partyId) return r.partyName ?? '—';
  if (r.customerGroupId) return t('scope.groupLabel', { code: r.customerGroupCode, name: r.customerGroupName });
  return t('scope.allCustomers');
}

export function itemScopeLabel(r: ScopeRow, t: TFn): string {
  if (r.inventoryItemId || r.serviceItemId) return [r.itemCode, r.itemName].filter(Boolean).join(' · ');
  if (r.itemGroupId) return t('scope.groupLabel', { code: r.itemGroupCode, name: r.itemGroupName });
  return t('scope.allItems');
}

interface Props {
  value: ScopeForm;
  onChange: (next: ScopeForm) => void;
  /** Perjanjian rebate wajib pelanggan atau grup pelanggan. */
  requireCustomer?: boolean;
  /** Nama pelanggan yang sudah tersimpan (menghindari fetch). */
  knownPartyName?: string | null;
}

export default function ScopeFields({ value: f, onChange, requireCustomer = false, knownPartyName }: Props) {
  const { t } = useTranslation('pricing');
  const party = usePartyPicker({ type: 'Customer', selectedId: f.partyId || null, known: f.partyId && knownPartyName ? { id: f.partyId, name: knownPartyName } : null });
  const { data: groups } = useCustomerGroups();
  const { data: itemGroups } = useItemGroups();
  const { data: items } = useInventoryItemOptions(f.itemType === 'item');
  const { data: services } = useServiceItemOptions(f.itemType === 'service');
  const customerTypes: CustomerScope[] = requireCustomer ? ['party', 'group'] : ['all', 'party', 'group'];
  return (
    <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-[12rem_minmax(0,1fr)]">
      <Field label={t('scope.customer')} required>
        {(control) => (
          <Select value={f.customerType} onValueChange={(v) => onChange({ ...f, customerType: v as CustomerScope })}>
            <SelectTrigger {...control}><SelectValue /></SelectTrigger>
            <SelectContent>
              {customerTypes.map((c) => <SelectItem key={c} value={c}>{t(`scope.customerTypes.${c}`)}</SelectItem>)}
            </SelectContent>
          </Select>
        )}
      </Field>
      {f.customerType === 'party' ? (
        <ComboboxField label={t('scope.party')} required {...party.pickerProps} value={f.partyId}
          onChange={(v) => onChange({ ...f, partyId: v })} placeholder={t('scope.partyPlaceholder')} />
      ) : f.customerType === 'group' ? (
        <Field label={t('scope.customerGroup')} required>
          {(control) => (
            <Select value={f.customerGroupId} onValueChange={(v) => onChange({ ...f, customerGroupId: v })}>
              <SelectTrigger {...control}><SelectValue placeholder={t('scope.groupPlaceholder')} /></SelectTrigger>
              <SelectContent>
                {(groups ?? []).map((g) => (
                  <SelectItem key={g.id} value={g.id}>{g.code} · {g.name}{g.isActive ? '' : ` (${t('lists.status.Inactive')})`}</SelectItem>
                ))}
              </SelectContent>
            </Select>
          )}
        </Field>
      ) : (
        <p className="self-end pb-2 text-sm text-muted-foreground">{t('scope.allCustomersHint')}</p>
      )}

      <Field label={t('scope.item')} required>
        {(control) => (
          <Select value={f.itemType} onValueChange={(v) => onChange({ ...f, itemType: v as ItemScope })}>
            <SelectTrigger {...control}><SelectValue /></SelectTrigger>
            <SelectContent>
              {(['all', 'item', 'service', 'group'] as const).map((c) => <SelectItem key={c} value={c}>{t(`scope.itemTypes.${c}`)}</SelectItem>)}
            </SelectContent>
          </Select>
        )}
      </Field>
      {f.itemType === 'item' ? (
        <ComboboxField label={t('scope.inventoryItem')} required value={f.inventoryItemId} onChange={(v) => onChange({ ...f, inventoryItemId: v })}
          options={(items ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('lists.rows.itemPlaceholder')} />
      ) : f.itemType === 'service' ? (
        <ComboboxField label={t('scope.serviceItem')} required value={f.serviceItemId} onChange={(v) => onChange({ ...f, serviceItemId: v })}
          options={(services ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('lists.rows.servicePlaceholder')} />
      ) : f.itemType === 'group' ? (
        <Field label={t('scope.itemGroup')} required>
          {(control) => (
            <Select value={f.itemGroupId} onValueChange={(v) => onChange({ ...f, itemGroupId: v })}>
              <SelectTrigger {...control}><SelectValue placeholder={t('scope.groupPlaceholder')} /></SelectTrigger>
              <SelectContent>
                {(itemGroups ?? []).map((g) => (
                  <SelectItem key={g.id} value={g.id}>{g.code} · {g.name}{g.isActive ? '' : ` (${t('lists.status.Inactive')})`}</SelectItem>
                ))}
              </SelectContent>
            </Select>
          )}
        </Field>
      ) : (
        <p className="self-end pb-2 text-sm text-muted-foreground">{t('scope.allItemsHint')}</p>
      )}
    </div>
  );
}
