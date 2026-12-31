import { useState } from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import ScanBar from '../ScanBar';
import type { ScanMatch } from '../common';

const get = vi.hoisted(() => vi.fn());
vi.mock('@/lib/api', () => ({ default: { get } }));
vi.mock('../feedback', () => ({ scanFeedback: vi.fn() }));
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));

const a = { type: 'bin', id: '1', code: 'B', name: null, warehouseName: 'WH1' };
const b = { ...a, id: '2', warehouseName: 'WH2' };
const response = (...matches: typeof a[]) => ({ data: { matches, code: 'B', isLabel: false } });

function Scanner({ disabled = false }) {
  const [ids, setIds] = useState('');
  const onMatch = (m: ScanMatch) => {
    setIds(ids + m.id);
    return { ok: true, message: m.code };
  };
  return <><ScanBar label="Kode" onMatch={onMatch} disabled={disabled} /><span data-testid="ids">{ids}</span></>;
}

function scan() {
  const input = screen.getByRole('textbox');
  fireEvent.change(input, { target: { value: 'B' } });
  fireEvent.keyDown(input, { key: 'Enter' });
}

describe('ScanBar', () => {
  it('menunggu pilihan sebelum memproses kode berikutnya tanpa kehilangan hitungan', async () => {
    get.mockReset().mockResolvedValueOnce(response(a, b)).mockResolvedValue(response(a));
    render(<Scanner />);
    scan();
    scan();
    scan();
    const choice = await screen.findByText('WH2');
    expect(get).toHaveBeenCalledTimes(1);
    fireEvent.click(choice);
    expect(await screen.findByText('211')).toBeInTheDocument();
    expect(screen.getByRole('textbox')).toHaveFocus();
  });

  it('membatalkan satu pilihan tanpa membuang antrean berikutnya', async () => {
    get.mockReset().mockResolvedValueOnce(response(a, b)).mockResolvedValue(response(a));
    render(<Scanner />);
    scan();
    scan();
    fireEvent.click(await screen.findByText('common.cancel'));
    expect(await screen.findByText('1')).toBeInTheDocument();
  });

  it('mengabaikan respons lama jika input sempat dinonaktifkan saat menyimpan', async () => {
    let resolve!: (value: ReturnType<typeof response>) => void;
    const pending = new Promise<ReturnType<typeof response>>((done) => { resolve = done; });
    get.mockReset().mockReturnValueOnce(pending).mockResolvedValue(response(b));
    const view = render(<Scanner />);
    await act(async () => { scan(); });
    expect(get).toHaveBeenCalledTimes(1);
    view.rerender(<Scanner disabled />);
    view.rerender(<Scanner />);
    scan();
    expect(await screen.findByText('2')).toBeInTheDocument();
    await act(async () => { resolve(response(a)); });
    expect(screen.getByTestId('ids').textContent).toBe('2');
  });
});
