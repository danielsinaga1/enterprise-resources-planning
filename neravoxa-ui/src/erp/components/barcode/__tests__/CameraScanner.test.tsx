import { act, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import CameraScanner from '../CameraScanner';

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));

const original = Object.getOwnPropertyDescriptor(navigator, 'mediaDevices');
function mockCamera(getUserMedia: () => Promise<unknown>) {
  Object.defineProperty(navigator, 'mediaDevices', { configurable: true, value: { getUserMedia } });
}

afterEach(() => {
  if (original) Object.defineProperty(navigator, 'mediaDevices', original);
  else Reflect.deleteProperty(navigator, 'mediaDevices');
  vi.unstubAllGlobals();
});

it('mematikan kamera ketika pemutar video gagal setelah izin diberikan', async () => {
  const stop = vi.fn();
  mockCamera(async () => ({ getTracks: () => [{ stop }] }));
  vi.stubGlobal('BarcodeDetector', class {
    static async getSupportedFormats() { return ['qr_code', 'ean_13']; }
  });
  vi.spyOn(HTMLMediaElement.prototype, 'play').mockRejectedValue(new Error('Video unavailable'));
  const view = render(<CameraScanner onScan={vi.fn()} />);
  expect(await screen.findByRole('alert')).toHaveTextContent('camera.failed');
  expect(stop).toHaveBeenCalledTimes(1);
  view.unmount();
  expect(stop).toHaveBeenCalledTimes(1);
});

it('mematikan kamera bila izin baru diberikan setelah panel ditutup', async () => {
  const stop = vi.fn();
  let allow!: () => void;
  mockCamera(() => new Promise((resolve) => { allow = () => resolve({ getTracks: () => [{ stop }] }); }));
  const view = render(<CameraScanner onScan={vi.fn()} />);
  view.unmount();
  await act(async () => { allow(); });
  expect(stop).toHaveBeenCalledTimes(1);
});
