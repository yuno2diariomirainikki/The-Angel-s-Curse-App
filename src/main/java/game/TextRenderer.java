package game;

import static org.lwjgl.opengl.GL33.*;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.lwjgl.BufferUtils;

/** Converte texto em texturas OpenGL (usando as fontes do Java) e guarda em cache. */
final class TextRenderer {

    static final class Tex {
        final int id, w, h;

        Tex(int id, int w, int h) {
            this.id = id;
            this.w = w;
            this.h = h;
        }
    }

    private static final int MAX_CACHE = 300;   // textos guardados ao mesmo tempo
    // LinkedHashMap em ordem de uso: quando passa do limite, apaga o menos usado (e libera a textura da placa de vídeo)
    private final LinkedHashMap<String, Tex> cache = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<Integer, Font> fonts = new HashMap<>();
    private String family = Font.SANS_SERIF;                  // fonte atual (japonês usa uma fonte com kanji/kana)

    /** Troca a família da fonte e descarta o que estava em cache. */
    void setFamily(String f) {
        if (f == null || f.equals(family)) return;
        family = f;
        fonts.clear();
        for (Tex t : cache.values()) glDeleteTextures(t.id);
        cache.clear();
    }
    private final BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);

    private void trim() {
        if (cache.size() < MAX_CACHE) return;
        Iterator<Map.Entry<String, Tex>> it = cache.entrySet().iterator();
        for (int n = cache.size() - MAX_CACHE + 1; n > 0 && it.hasNext(); n--) {
            glDeleteTextures(it.next().getValue().id);
            it.remove();
        }
    }

    /** Largura do texto em pixels (sem criar textura): para quebrar linhas e animar a digitação. */
    float width(String text, int size) {
        Font font = fonts.computeIfAbsent(size, sz -> new Font(family, Font.BOLD, sz));
        Graphics2D g = scratch.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setFont(font);
        int w = g.getFontMetrics().stringWidth(text);
        g.dispose();
        return w;
    }

    /** Espaço vazio em volta do texto dentro da textura (em pixels). */
    static final int PAD = 4;

    Tex get(String text, int size) {
        String key = size + "|" + text;
        Tex cached = cache.get(key);
        if (cached != null) return cached;
        trim();

        Font font = fonts.computeIfAbsent(size, s -> new Font(family, Font.BOLD, s));

        Graphics2D g0 = scratch.createGraphics();
        g0.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g0.setFont(font);
        FontMetrics fm = g0.getFontMetrics();
        int tw = fm.stringWidth(text);
        int th = fm.getHeight();
        int ascent = fm.getAscent();
        g0.dispose();

        int pad = 4;
        int w = Math.max(tw + pad * 2, 1);
        int h = th + pad * 2;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setFont(font);

        // contorno/sombra preto para legibilidade
        g.setColor(new Color(0, 0, 0, 210));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (dx != 0 || dy != 0) g.drawString(text, pad + dx, pad + ascent + dy);
            }
        }
        g.drawString(text, pad + 2, pad + ascent + 2);
        g.setColor(Color.WHITE);
        g.drawString(text, pad, pad + ascent);
        g.dispose();

        int[] px = new int[w * h];
        img.getRGB(0, 0, w, h, px, 0, w);
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        for (int p : px) {
            buf.put((byte) ((p >> 16) & 255));
            buf.put((byte) ((p >> 8) & 255));
            buf.put((byte) (p & 255));
            buf.put((byte) ((p >>> 24) & 255));
        }
        buf.flip();

        int id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, id);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        Tex t = new Tex(id, w, h);
        cache.put(key, t);
        return t;
    }
}
