/** Umpan balik pindaian: nada pendek + getar, supaya petugas tidak perlu melihat layar setiap kali memindai. */
let ctx: AudioContext | null = null;

export function scanFeedback(ok: boolean): void {
  try {
    navigator.vibrate?.(ok ? 40 : [80, 60, 80]);
  } catch {
    /* tidak didukung */
  }
  try {
    const Ctor = window.AudioContext;
    if (!Ctor) return;
    ctx ??= new Ctor();
    void ctx.resume();
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.frequency.value = ok ? 1200 : 300;
    gain.gain.value = 0.08;
    osc.connect(gain).connect(ctx.destination);
    osc.start();
    osc.stop(ctx.currentTime + (ok ? 0.08 : 0.25));
  } catch {
    /* audio diblokir browser */
  }
}
