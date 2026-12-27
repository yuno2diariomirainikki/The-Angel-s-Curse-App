package game;

import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.FloatControl;

/**
 * Efeitos sonoros (.wav) lidos de {@code Sounds/SFX/}. Usa só o javax.sound do Java (sem biblioteca extra).
 * Tudo é à prova de falhas: sem placa de som, sem a pasta ou sem um arquivo, o jogo segue em silêncio.
 * Os nomes são os dos arquivos sem a extensão (ex.: {@code play("Sara_Hit")} toca {@code Sara_Hit.wav}).
 */
final class Sfx {
    private static final int POOL = 3;                         // quantas cópias do mesmo efeito podem tocar juntas

    private final Map<String, Clip[]> clips = new HashMap<>();
    private final Map<String, Integer> next = new HashMap<>();
    private String lastLogLoop = "-";
    private String loopName;                                   // efeito em looping neste momento (passos)
    private boolean enabled = true;
    private float master = 1f;                                 // volume geral dos efeitos (Configurações)
    private float loopVol = 1f;
    static boolean record;                                     // só nos testes: anota o que foi pedido, mesmo sem placa de som
    final java.util.List<String> log = new java.util.ArrayList<>();

    Sfx(Path dir, String... names) {
        File d = dir.toFile();
        if (!d.isDirectory()) {
            System.out.println("Sons: pasta " + dir + " não encontrada; o jogo fica sem efeitos sonoros.");
            enabled = false;
            return;
        }
        int loaded = 0;
        for (String n : names) {
            File f = new File(d, n + ".wav");
            if (!f.isFile()) {
                System.out.println("Sons: arquivo não encontrado: " + f.getPath());
                continue;
            }
            try {
                int copies = isLoopName(n) ? 1 : POOL;
                Clip[] arr = new Clip[copies];
                for (int i = 0; i < copies; i++) {
                    try (AudioInputStream in = AudioSystem.getAudioInputStream(f)) {
                        Clip c = AudioSystem.getClip();
                        c.open(in);
                        arr[i] = c;
                    }
                }
                clips.put(n, arr);
                loaded++;
            } catch (Throwable e) {                            // sem dispositivo de áudio, formato estranho...
                System.out.println("Sons: não deu para carregar " + f.getName() + " (" + e.getClass().getSimpleName() + ")");
                if (e instanceof IllegalArgumentException || e instanceof IllegalStateException || e instanceof SecurityException
                    || e instanceof javax.sound.sampled.LineUnavailableException) {
                    enabled = false;                           // sem placa de som: não adianta insistir
                    return;
                }
            }
        }
        System.out.println("Sons: " + loaded + " de " + names.length + " efeitos carregados de " + dir + ".");
    }

    static boolean isLoopName(String n) {
        return n.startsWith("Walk_") || n.startsWith("Run_");
    }

    private static void setVolume(Clip c, float v) {
        try {
            if (!c.isControlSupported(FloatControl.Type.MASTER_GAIN)) return;
            FloatControl g = (FloatControl) c.getControl(FloatControl.Type.MASTER_GAIN);
            float db = v <= 0.0001f ? g.getMinimum() : 20f * (float) Math.log10(Math.min(1f, v));
            g.setValue(Math.max(g.getMinimum(), Math.min(g.getMaximum(), db)));
        } catch (Throwable ignored) {
        }
    }

    /** Toca uma vez (volume 0..1). Várias chamadas seguidas se sobrepõem, até POOL cópias. */
    void play(String name, float volume) {
        if (record) log.add("play:" + name);
        if (!enabled) return;
        Clip[] arr = clips.get(name);
        if (arr == null) return;
        try {
            int i = next.merge(name, 1, (a, b) -> (a + b) % arr.length);
            Clip c = arr[i % arr.length];
            c.stop();
            c.setFramePosition(0);
            setVolume(c, volume * master);
            c.start();
        } catch (Throwable ignored) {
        }
    }

    void play(String name) {
        play(name, 1f);
    }

    /** Algum exemplar desse efeito ainda está tocando? */
    boolean isPlaying(String name) {
        Clip[] arr = clips.get(name);
        if (arr == null) return false;
        for (Clip c : arr) if (c != null && c.isRunning()) return true;
        return false;
    }

    /** Em looping só o efeito pedido (null = silêncio). Chamar todo quadro é barato. */
    void setLoop(String name, float volume) {
        if (record && !(name == null ? "-" : name).equals(lastLogLoop)) log.add("loop:" + name);
        lastLogLoop = name == null ? "-" : name;
        if (!enabled) return;
        if (name != null && !clips.containsKey(name)) name = null;
        if (name == null ? loopName == null : name.equals(loopName)) return;
        try {
            if (loopName != null) {
                Clip old = clips.get(loopName)[0];
                old.stop();
            }
            loopName = name;
            if (name != null) {
                Clip c = clips.get(name)[0];
                loopVol = volume;
                setVolume(c, volume * master);
                c.setFramePosition(0);
                c.loop(Clip.LOOP_CONTINUOUSLY);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Volume geral dos efeitos (0..1); vale já para o looping que estiver tocando. */
    void setMaster(float m) {
        master = Math.max(0f, Math.min(1f, m));
        if (loopName != null) {
            Clip[] arr = clips.get(loopName);
            if (arr != null) setVolume(arr[0], loopVol * master);
        }
    }

    void stopLoops() {
        setLoop(null, 0f);
    }

    /** Corta tudo (menu, morte, créditos). */
    void stopAll() {
        if (!enabled) return;
        stopLoops();
        for (Clip[] arr : clips.values()) for (Clip c : arr) if (c != null) try { c.stop(); } catch (Throwable ignored) { }
    }

    void close() {
        if (clips.isEmpty()) return;
        for (Clip[] arr : clips.values()) for (Clip c : arr) if (c != null) try { c.close(); } catch (Throwable ignored) { }
        clips.clear();
    }
}
