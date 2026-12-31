import { useCallback, useState } from 'react';
import { getStoredUser } from '@/lib/permissions';

/**
 * Hitungan pindaian yang belum disimpan, dititipkan di perangkat supaya tidak hilang saat layar HP terkunci, halaman
 * dimuat ulang, atau petugas berpindah tab.
 */
export function useScanDraft<T extends object>(key: string, empty: T) {
  // Jangan mengambil draf lama tanpa pemilik pada perangkat bersama.
  const owner = getStoredUser()?.id;
  const storageKey = owner ? `erp_scan_v2:${encodeURIComponent(owner)}:${key}` : null;
  const [loadedKey, setLoadedKey] = useState(storageKey);
  const read = (): T => {
    try {
      const raw = storageKey && localStorage.getItem(storageKey);
      if (!raw) return empty;
      const parsed = JSON.parse(raw);
      // Setiap bagian draf harus berupa peta, termasuk jika data perangkat rusak.
      if (!Object.keys(empty).every((k) => parsed?.[k] && typeof parsed[k] === 'object' && !Array.isArray(parsed[k]))) return empty;
      return parsed as T;
    } catch {
      return empty;
    }
  };
  const [value, setValue] = useState<T>(read);
  if (loadedKey !== storageKey) {
    setLoadedKey(storageKey);
    setValue(read());
  }
  const save = useCallback((next: T) => {
    setValue(next);
    try {
      if (storageKey) localStorage.setItem(storageKey, JSON.stringify(next));
    } catch {
      /* penyimpanan penuh/diblokir: tetap jalan di memori */
    }
  }, [storageKey]);
  const clear = useCallback((reset: T) => {
    setValue(reset);
    try {
      if (storageKey) localStorage.removeItem(storageKey);
    } catch {
      /* abaikan */
    }
  }, [storageKey]);
  return { value, save, clear };
}
