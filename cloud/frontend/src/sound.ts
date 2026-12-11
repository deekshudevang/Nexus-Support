// Audio notification utility using Web Audio API (Offline, Zero Assets)

type AudioWindow = Window &
  typeof globalThis & {
    webkitAudioContext?: typeof AudioContext;
  };

let sharedAudioCtx: AudioContext | null = null;

function getAudioContext(): AudioContext | null {
  if (typeof window === 'undefined') return null;
  const w = window as AudioWindow;
  const AudioContextClass = w.AudioContext || w.webkitAudioContext;
  if (!AudioContextClass) return null;
  if (!sharedAudioCtx || sharedAudioCtx.state === 'closed') {
    sharedAudioCtx = new AudioContextClass();
  }
  if (sharedAudioCtx.state === 'suspended' && typeof sharedAudioCtx.resume === 'function') {
    sharedAudioCtx.resume().catch(() => {});
  }
  return sharedAudioCtx;
}

export function playEmergencyAlert(severity = 8): void {
  try {
    const ctx = getAudioContext();
    if (!ctx) return;
    const now = ctx.currentTime;
    const isCritical = severity >= 8;

    const osc1 = ctx.createOscillator();
    const gain = ctx.createGain();

    osc1.type = isCritical ? 'sawtooth' : 'sine';

    osc1.frequency.setValueAtTime(isCritical ? 960 : 660, now);
    osc1.frequency.setValueAtTime(isCritical ? 720 : 550, now + 0.15);
    osc1.frequency.setValueAtTime(isCritical ? 960 : 660, now + 0.3);

    gain.gain.setValueAtTime(0.25, now);
    gain.gain.exponentialRampToValueAtTime(0.001, now + (isCritical ? 0.6 : 0.35));

    osc1.connect(gain);
    gain.connect(ctx.destination);

    osc1.start(now);
    osc1.stop(now + (isCritical ? 0.6 : 0.35));
  } catch {
    // Audio autoplay or permissions policy may block before interaction
  }
}

export function requestNotificationPermission(): void {
  if (typeof window !== 'undefined' && 'Notification' in window) {
    if (Notification.permission === 'default') {
      Notification.requestPermission();
    }
  }
}

export function sendBrowserNotification(title: string, body: string, severity: number): void {
  if (typeof window !== 'undefined' && 'Notification' in window) {
    if (Notification.permission === 'granted') {
      try {
        new Notification(`[SEV ${severity}] ${title}`, {
          body,
          tag: 'meshlink-alert',
          requireInteraction: severity >= 8,
        });
      } catch {
        // Ignored if notifications fail
      }
    }
  }
}
