package game;

import static org.lwjgl.opengl.GL33.*;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;

/** Carrega imagens (png/jpg) como texturas OpenGL, uma vez por arquivo. */
final class TextureLib {
    /** Texturas maiores que isso são reduzidas (economiza memória de vídeo e tempo de carga). */
    static final int MAX_SIZE = 2048;

    /** Imagem de interface (diálogos): textura sem repetição e seu tamanho original em pixels. */
    static final class Image {
        final int id, w, h;

        Image(int id, int w, int h) {
            this.id = id;
            this.w = w;
            this.h = h;
        }
    }

    private final Map<String, Integer> cache = new HashMap<>();
    private final Map<String, Image> images = new HashMap<>();

    /** Devolve o id da textura, ou 0 se não der para carregar. */
    int get(String path) {
        if (path == null) return 0;
        Integer c = cache.get(path);
        if (c != null) return c;
        int id = 0;
        try {
            id = upload(path);
        } catch (IOException | RuntimeException e) {
            System.err.println("Não consegui carregar a textura " + path + ": " + e);
        }
        cache.put(path, id);
        return id;
    }

    private int upload(String path) throws IOException {
        return upload(path, false)[0];
    }

    /** Carrega uma imagem de interface (sem mipmaps repetidos). Null se não der. */
    Image getImage(String path) {
        if (path == null) return null;
        if (images.containsKey(path)) return images.get(path);
        Image im = null;
        try {
            int[] r = upload(path, true);
            im = new Image(r[0], r[1], r[2]);
        } catch (IOException | RuntimeException e) {
            System.err.println("Não consegui carregar a imagem " + path + ": " + e);
        }
        images.put(path, im);
        return im;
    }

    /** Imagem já decodificada (RGBA, só CPU): pode ser preparada em outra thread; o envio à placa de vídeo é na principal. */
    private static final class Decoded {
        int w, h;
        ByteBuffer buf;
    }

    /** Decodifica e reduz a imagem (sem tocar no OpenGL, então pode rodar em qualquer thread). */
    private static Decoded decode(String path) throws IOException {
        BufferedImage img = ImageIO.read(new File(path));
        if (img == null) throw new IOException("formato de imagem não suportado");
        return decode(img);
    }

    private static Decoded decode(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);         // de uma vez só (bem mais rápido que pixel a pixel)
        img = null;
        while (w > MAX_SIZE || h > MAX_SIZE) {                  // reduz à metade (média de 2x2) até caber
            px = halve(px, w, h);
            w = Math.max(1, w / 2);
            h = Math.max(1, h / 2);
        }
        Decoded d = new Decoded();
        d.w = w;
        d.h = h;
        d.buf = BufferUtils.createByteBuffer(w * h * 4);
        d.buf.order(ByteOrder.nativeOrder());
        IntBuffer ib = d.buf.asIntBuffer();
        boolean little = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
        for (int i = 0; i < px.length; i++) {                  // ARGB -> bytes R G B A na memória
            int p = px[i];
            ib.put(i, little ? (p & 0xFF00FF00) | ((p >> 16) & 0xFF) | ((p & 0xFF) << 16)
                : ((p << 8) & 0xFFFFFF00) | (p >>> 24));
        }
        d.buf.order(ByteOrder.BIG_ENDIAN);
        return d;
    }

    /**
     * Prepara várias texturas de uma vez: a decodificação (a parte lenta) roda em até 4 threads ao mesmo tempo e cada uma
     * é enviada à placa de vídeo assim que fica pronta. Depois disso {@link #get} só devolve o id.
     */
    void preload(Collection<String> paths) {
        List<String> todo = new ArrayList<>();
        for (String p : new LinkedHashSet<>(paths)) if (p != null && !cache.containsKey(p)) todo.add(p);
        if (todo.size() < 2) return;
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        ExecutorService ex = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "texturas");
            t.setDaemon(true);
            return t;
        });
        try {
            CompletionService<Object[]> cs = new ExecutorCompletionService<>(ex);
            Map<Future<Object[]>, String> names = new HashMap<>();
            for (String p : todo) {
                Callable<Object[]> job = () -> {
                    try {
                        return new Object[] {p, decode(p), null};
                    } catch (IOException | RuntimeException e) {
                        return new Object[] {p, null, e};
                    }
                };
                names.put(cs.submit(job), p);
            }
            for (int i = 0; i < todo.size(); i++) {
                try {
                    Object[] r = cs.take().get();
                    String p = (String) r[0];
                    if (r[1] != null) {
                        cache.put(p, upload((Decoded) r[1], false)[0]);
                    } else {
                        System.err.println("Não consegui carregar a textura " + p + ": " + r[2]);
                        cache.put(p, 0);
                    }
                } catch (InterruptedException | ExecutionException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            ex.shutdownNow();
        }
    }

    /** Cria uma textura (sem guardar no cache) a partir de uma imagem já carregada, por exemplo a miniatura de um save. */
    int fromImage(BufferedImage img) {
        return upload(decode(img), true)[0];
    }

    private int[] upload(String path, boolean clamp) throws IOException {
        return upload(decode(path), clamp);
    }

    private int[] upload(Decoded d, boolean clamp) {
        int w = d.w, h = d.h;
        ByteBuffer buf = d.buf;
        buf.clear();

        int id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, id);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf);
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        int wrap = clamp ? GL_CLAMP_TO_EDGE : GL_REPEAT;
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap);
        return new int[] {id, w, h};
    }

    /** Reduz os pixels (ARGB) à metade: média de 2x2. */
    private static int[] halve(int[] src, int sw, int sh) {
        int w = Math.max(1, sw / 2), h = Math.max(1, sh / 2);
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = Math.min(sh - 1, y * 2) * sw, y1 = Math.min(sh - 1, y * 2 + 1) * sw;
            for (int x = 0; x < w; x++) {
                int x0 = Math.min(sw - 1, x * 2), x1 = Math.min(sw - 1, x * 2 + 1);
                int p0 = src[y0 + x0], p1 = src[y0 + x1], p2 = src[y1 + x0], p3 = src[y1 + x1];
                int a = ((p0 >>> 24) + (p1 >>> 24) + (p2 >>> 24) + (p3 >>> 24)) >> 2;
                int r = (((p0 >> 16) & 255) + ((p1 >> 16) & 255) + ((p2 >> 16) & 255) + ((p3 >> 16) & 255)) >> 2;
                int g = (((p0 >> 8) & 255) + ((p1 >> 8) & 255) + ((p2 >> 8) & 255) + ((p3 >> 8) & 255)) >> 2;
                int b = ((p0 & 255) + (p1 & 255) + (p2 & 255) + (p3 & 255)) >> 2;
                out[y * w + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        return out;
    }

    void dispose() {
        for (int id : cache.values()) if (id != 0) glDeleteTextures(id);
        for (Image im : images.values()) if (im != null) glDeleteTextures(im.id);
        cache.clear();
        images.clear();
    }
}
