/**
 * Pemindai kamera. Memakai BarcodeDetector bawaan browser bila ada (Android/Chrome), selain itu ZXing yang dimuat saat
 * dibutuhkan (iPhone, Firefox, Chrome Windows). Kamera hanya bisa dibuka di HTTPS atau localhost.
 */
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { createRepeatGuard } from './common';

interface Detector {
  detect(source: HTMLVideoElement): Promise<Array<{ rawValue: string }>>;
}
interface DetectorCtor {
  new (options: { formats: string[] }): Detector;
  getSupportedFormats(): Promise<string[]>;
}

const FORMATS = ['qr_code', 'ean_13', 'ean_8', 'upc_a', 'upc_e', 'code_128', 'code_39', 'itf', 'data_matrix'];

async function nativeDetector(): Promise<Detector | null> {
  const Ctor = (window as unknown as { BarcodeDetector?: DetectorCtor }).BarcodeDetector;
  if (!Ctor) return null;
  try {
    const supported = await Ctor.getSupportedFormats();
    const formats = FORMATS.filter((f) => supported.includes(f));
    // Sebagian perangkat punya API-nya tanpa mesin pembaca (daftar format kosong).
    return formats.includes('qr_code') && formats.includes('ean_13') ? new Ctor({ formats }) : null;
  } catch {
    return null;
  }
}

type CameraError = 'insecure' | 'denied' | 'notFound' | 'failed';

function errorKind(err: unknown): CameraError {
  const name = (err as { name?: string })?.name;
  if (name === 'NotAllowedError' || name === 'SecurityError') return 'denied';
  if (name === 'NotFoundError' || name === 'OverconstrainedError') return 'notFound';
  return 'failed';
}

export default function CameraScanner({ onScan }: { onScan: (code: string) => void }) {
  const { t } = useTranslation('barcode');
  const videoRef = useRef<HTMLVideoElement>(null);
  const onScanRef = useRef(onScan);
  const [error, setError] = useState<CameraError | null>(null);
  const [ready, setReady] = useState(false);
  useEffect(() => {
    onScanRef.current = onScan;
  }, [onScan]);

  useEffect(() => {
    const video = videoRef.current;
    if (!video) return undefined;
    if (!navigator.mediaDevices?.getUserMedia) {
      setError('insecure');
      return undefined;
    }
    let stopped = false;
    let stream: MediaStream | null = null;
    let timer = 0;
    let stopZxing: (() => void) | null = null;
    const release = () => {
      window.clearTimeout(timer);
      stopZxing?.();
      stopZxing = null;
      stream?.getTracks().forEach((track) => track.stop());
      stream = null;
      video.srcObject = null;
    };
    const isNew = createRepeatGuard();
    const emit = (raw: string) => {
      const code = raw.trim();
      if (!stopped && code && isNew(code, Date.now())) onScanRef.current(code);
    };

    void (async () => {
      try {
        stream = await navigator.mediaDevices.getUserMedia({
          video: { facingMode: { ideal: 'environment' }, width: { ideal: 1280 }, height: { ideal: 720 } }, audio: false,
        });
        // Panel ditutup saat izin kamera masih ditanyakan: jangan biarkan kamera menyala.
        if (stopped) {
          release();
          return;
        }
        const detector = await nativeDetector();
        if (stopped) return;
        if (detector) {
          video.srcObject = stream;
          await video.play();
          const tick = async () => {
            if (stopped) return;
            try {
              const [hit] = await detector.detect(video);
              if (hit) emit(hit.rawValue);
            } catch {
              /* frame belum siap */
            }
            if (!stopped) timer = window.setTimeout(() => void tick(), 150);
          };
          void tick();
        } else {
          const { BrowserMultiFormatReader } = await import('@zxing/browser');
          if (stopped) return;
          const controls = await new BrowserMultiFormatReader(undefined, { delayBetweenScanAttempts: 150, delayBetweenScanSuccess: 300 })
            .decodeFromStream(stream, video, (result) => { if (result) emit(result.getText()); });
          if (stopped) {
            controls.stop();
            return;
          }
          stopZxing = () => controls.stop();
        }
        setReady(true);
      } catch (err) {
        if (!stopped) {
          release();
          setError(errorKind(err));
        }
      }
    })();

    return () => {
      stopped = true;
      release();
    };
  }, []);

  if (error) {
    return <p role="alert" className="rounded-md border border-warning/40 bg-warning-subtle p-3 text-sm text-warning-text">{t(`camera.${error}`)}</p>;
  }
  return (
    <div className="relative overflow-hidden rounded-lg border border-border bg-[#000]">
      <video ref={videoRef} muted playsInline aria-label={t('camera.preview')} className="mx-auto block max-h-64 w-full object-cover" />
      <div aria-hidden className="pointer-events-none absolute inset-x-[15%] inset-y-[20%] rounded-md border-2 border-[#ffffffb3]" />
      {!ready && <p role="status" className="absolute inset-0 flex items-center justify-center text-sm text-[#fff]">{t('camera.starting')}</p>}
    </div>
  );
}
