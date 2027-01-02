export const UNITS = ['Kg', 'Ton', 'Sak', 'Liter', 'Pcs', 'Box', 'Unit', 'Set', 'Meter', 'Jasa'];

/** Opsi satuan; satuan baris yang tidak ada di daftar (mis. "kg" dari master barang) ikut ditampilkan agar pilihan tidak kosong. */
export function unitOptions(units: readonly string[], current?: string | null): Array<{ value: string; label: string }> {
  const list = current && !units.includes(current) ? [current, ...units] : units;
  return list.map((u) => ({ value: u, label: u }));
}
