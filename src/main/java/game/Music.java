package game;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;

/**
 * Músicas de fundo (.wav em {@code Sounds/Themes/}), tocadas em looping e lidas aos poucos do disco (os arquivos são grandes).
 * Uma só música toca por vez; ao trocar, a atual some em fade out enquanto a nova entra em fade in ao mesmo tempo.
 * O fade roda dentro da própria thread de áudio, então continua suave mesmo se o jogo travar um instante carregando uma fase.
 * Sem placa de som ou sem o arquivo: silêncio, sem erro.
 */
final class Music {
    static final float FADE_SECONDS = 2.5f;
    private static final AudioFormat OUT = new AudioFormat(44100f, 16, 2, true, false);   // PCM 16 bits estéreo little-endian

    /** Destino do som; nos testes é trocado por um que só mede o volume. */
    interface Sink {
        void write(byte[] b, int n);

        void end(boolean flush);
    }

    static java.util.function.Supplier<Sink> sinkFactory = Music::lineSink;

    private static Sink lineSink() {
        try {
            SourceDataLine line = AudioSystem.getSourceDataLine(OUT);
            line.open(OUT, 16384);                                                // buffer pequeno: o fade responde rápido
            line.start();
            return new Sink() {
                @Override
                public void write(byte[] b, int n) {
                    line.write(b, 0, n);
                }

                @Override
                public void end(boolean flush) {
                    try {
                        if (flush) line.flush();
                        else line.drain();
                        line.stop();
                        line.close();
                    } catch (Throwable ignored) {
                    }
                }
            };
        } catch (javax.sound.sampled.LineUnavailableException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private final Path dir;
    private final List<Track> tracks = new ArrayList<>();      // as que ainda tocam (a atual + as em fade out)
    private String current;
    private final float volume;
    private volatile float master = 1f;                         // volume geral das músicas (Configurações)
    private boolean enabled = true;
    static boolean record;                                      // só nos testes
    final List<String> log = new ArrayList<>();

    Music(Path dir, float volume) {
        this.dir = dir;
        this.volume = volume;
    }

    /** Volume geral das músicas (0..1): as faixas tocando ajustam o ganho suavemente. */
    void setMaster(float m) {
        master = Math.max(0f, Math.min(1f, m));
        synchronized (tracks) {
            for (Track t : tracks) if (!t.fadingOut) t.target = volume * master;
        }
    }

    /** Nome da música tocando agora (sem extensão), ou null. */
    String current() {
        return current;
    }

    /** Toca esta música (nome do arquivo sem .wav). Se já é a atual, não faz nada; senão faz o cruzamento de fade. null = silêncio. */
    void play(String name) {
        if (name == null ? current == null : name.equals(current)) return;
        if (record) log.add("music:" + name);
        current = name;
        synchronized (tracks) {
            for (Track t : tracks) t.fadeOut();
            if (name == null || !enabled) return;
            File f = dir.resolve(name + ".wav").toFile();
            if (!f.isFile()) {
                System.out.println("Música não encontrada: " + f.getPath());
                return;
            }
            Track t = new Track(f);
            tracks.add(t);
            t.start();
        }
    }

    /** Descarta as faixas que já terminaram o fade out. */
    void update() {
        synchronized (tracks) {
            tracks.removeIf(t -> !t.isAlive());
        }
    }

    void close() {
        synchronized (tracks) {
            for (Track t : tracks) t.quit = true;
            tracks.clear();
        }
        current = null;
    }

    private final class Track extends Thread {
        private final File file;
        volatile float target = 0f;
        volatile boolean fadingOut, quit;
        private float gain = 0f;

        Track(File f) {
            super("Music-" + f.getName());
            file = f;
            setDaemon(true);
            target = volume * master;
        }

        void fadeOut() {
            fadingOut = true;
            target = 0f;
        }

        private AudioInputStream open() throws Exception {
            AudioInputStream in = AudioSystem.getAudioInputStream(file);
            if (in.getFormat().matches(OUT)) return in;
            AudioInputStream conv = AudioSystem.getAudioInputStream(OUT, in);       // outras taxas / mono / 8 ou 24 bits
            return conv;
        }

        @Override
        public void run() {
            Sink line = null;
            try {
                line = sinkFactory.get();
                byte[] buf = new byte[4096];                                          // 1024 quadros
                final float step = 1f / (FADE_SECONDS * 44100f) * Math.max(volume, 0.01f);   // ganho por quadro
                while (!quit) {
                    try (AudioInputStream in = open()) {
                        int n;
                        while (!quit && (n = in.read(buf, 0, buf.length)) > 0) {
                            n -= n % 4;
                            for (int i = 0; i < n; i += 4) {
                                float tg = target;
                                if (gain < tg) gain = Math.min(tg, gain + step);
                                else if (gain > tg) gain = Math.max(tg, gain - step);
                                for (int ch = 0; ch < 2; ch++) {
                                    int p = i + ch * 2;
                                    int s = (short) ((buf[p] & 0xff) | (buf[p + 1] << 8));
                                    s = Math.round(s * gain);
                                    buf[p] = (byte) s;
                                    buf[p + 1] = (byte) (s >> 8);
                                }
                            }
                            line.write(buf, n);
                            if (fadingOut && gain <= 0f) {
                                quit = true;
                            }
                        }
                    }                                                                 // fim do arquivo: abre de novo = looping
                }
                line.end(fadingOut);
                line = null;
            } catch (Throwable e) {
                System.out.println("Música: não consegui tocar " + file.getName() + " (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
                if (e instanceof IllegalArgumentException || e instanceof javax.sound.sampled.LineUnavailableException) enabled = false;
            } finally {
                if (line != null) line.end(true);
            }
        }
    }
}
