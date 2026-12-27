package game;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;

/**
 * Apito curto do sinalizador de Selos. Sem bibliotecas extras: gera ondas senoidais e toca com javax.sound.
 * Se a máquina não tiver saída de áudio, fica mudo (o resto do jogo não é afetado).
 */
final class Beeper {
    static final int LEVELS = 6;                       // tons do mais grave (longe) ao mais agudo (perto)
    private final Clip[] clips = new Clip[LEVELS];
    private boolean dead;

    private static Clip make(float hz, float ms) throws Exception {
        float rate = 22050f;
        int n = (int) (rate * ms / 1000f);
        byte[] pcm = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            float t = i / rate;
            float env = Math.min(1f, Math.min(i / (rate * 0.006f), (n - i) / (rate * 0.020f)));   // entrada/saída suaves (sem estalo)
            float v = (float) (Math.sin(2 * Math.PI * hz * t) * 0.8 + Math.sin(4 * Math.PI * hz * t) * 0.12) * env * 0.38f;
            short s = (short) (v * 32767);
            pcm[2 * i] = (byte) (s & 0xff);
            pcm[2 * i + 1] = (byte) ((s >> 8) & 0xff);
        }
        Clip c = AudioSystem.getClip();
        c.open(new AudioFormat(rate, 16, 1, true, false), pcm, 0, pcm.length);
        return c;
    }

    /** Toca o apito do tom dado (0..LEVELS-1). */
    void beep(int level) {
        if (dead) return;
        try {
            level = Math.max(0, Math.min(LEVELS - 1, level));
            if (clips[level] == null) clips[level] = make(620f + level * 150f, 85f);
            Clip c = clips[level];
            c.stop();
            c.setFramePosition(0);
            c.start();
        } catch (Throwable e) {                         // sem áudio disponível
            dead = true;
        }
    }

    void close() {
        for (Clip c : clips) if (c != null) c.close();
    }
}
