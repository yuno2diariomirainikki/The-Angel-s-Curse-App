package game;

import static org.lwjgl.opengl.GL33.*;

/** Desenho 2D simples (retângulos e texto) em coordenadas de pixel, origem no canto superior esquerdo. */
final class Ui {
    static final int LEFT = 0, CENTER = 1, RIGHT = 2;

    private static final String VERT = """
        #version 330 core
        uniform vec2 uScreen;
        uniform vec4 uRect; // x, y, largura, altura (pixels)
        out vec2 vUv;
        void main() {
            vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
            vec2 p = uRect.xy + c * uRect.zw;
            gl_Position = vec4(p.x / uScreen.x * 2.0 - 1.0, 1.0 - p.y / uScreen.y * 2.0, 0.0, 1.0);
            vUv = c;
        }
        """;

    // uMode: 0 = cor lisa, 1 = textura (texto), 2 = vinheta nas bordas, 3 = degradê vertical (uColor -> uColor2), 4 = imagem
    private static final String FRAG = """
        #version 330 core
        in vec2 vUv;
        out vec4 frag;
        uniform sampler2D uTex;
        uniform int uMode;
        uniform vec4 uColor;
        uniform vec4 uColor2;
        uniform vec2 uUvScale;   // fração da textura mostrada (revela o texto aos poucos)
        uniform vec2 uUvOff;     // início da fatia mostrada (letras separadas)
        uniform vec2 uVig;   // x = onde começa a vinheta (0 = centro, 1 = canto), y = onde chega ao máximo
        void main() {
            vec4 c = uColor;
            if (uMode == 1) {
                c *= texture(uTex, uUvOff + vUv * uUvScale);
            } else if (uMode == 2) {
                vec2 d = abs(vUv * 2.0 - 1.0);
                float e = max(d.x, d.y);
                c.a *= smoothstep(uVig.x, uVig.y, e);
            } else if (uMode == 3) {
                c = mix(uColor, uColor2, vUv.y);
            } else if (uMode == 4) {
                c = texture(uTex, vUv);
                c.a *= uColor.a;
            }
            frag = c;
        }
        """;

    private final Shader shader = new Shader(VERT, FRAG);
    private final TextRenderer tr = new TextRenderer();
    private final int vao = glGenVertexArrays();

    void setFontFamily(String family) {
        tr.setFamily(family);
    }

    void begin(int w, int h) {
        glDisable(GL_DEPTH_TEST);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        shader.use();
        shader.setVec2("uScreen", w, h);
        shader.setInt("uTex", 0);
        glActiveTexture(GL_TEXTURE0);
        glBindVertexArray(vao);
    }

    void end() {
        glBindVertexArray(0);
        glDisable(GL_BLEND);
        glEnable(GL_DEPTH_TEST);
    }

    void rect(float x, float y, float w, float h, float r, float g, float b, float a) {
        shader.setInt("uMode", 0);
        shader.setVec4("uRect", x, y, w, h);
        shader.setVec4("uColor", r, g, b, a);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    /** Degradê vertical: cor de cima (r1..a1) até a cor de baixo (r2..a2). */
    void gradient(float x, float y, float w, float h,
                  float r1, float g1, float b1, float a1, float r2, float g2, float b2, float a2) {
        shader.setInt("uMode", 3);
        shader.setVec4("uRect", x, y, w, h);
        shader.setVec4("uColor", r1, g1, b1, a1);
        shader.setVec4("uColor2", r2, g2, b2, a2);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    /** Escurece/colore as bordas: transparente no centro (até "inner") e com alpha "a" nas bordas (a partir de "outer"). */
    void vignette(float x, float y, float w, float h, float r, float g, float b, float a, float inner, float outer) {
        shader.setInt("uMode", 2);
        shader.setVec4("uRect", x, y, w, h);
        shader.setVec4("uColor", r, g, b, a);
        shader.setVec2("uVig", inner, outer);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    /** Largura em pixels de um texto (sem o recuo interno). */
    float textWidth(String s, int size) {
        return tr.get(s, Math.max(size, 8)).w;
    }

    /** Desenha texto; y é o topo. Retorna a largura desenhada. */
    float text(String s, int size, float x, float y, float r, float g, float b, float a, int align) {
        TextRenderer.Tex t = tr.get(s, Math.max(size, 8));
        float x0 = align == CENTER ? x - t.w / 2f : align == RIGHT ? x - t.w : x;
        glBindTexture(GL_TEXTURE_2D, t.id);
        shader.setInt("uMode", 1);
        shader.setVec2("uUvScale", 1f, 1f);
        shader.setVec2("uUvOff", 0f, 0f);
        shader.setVec4("uRect", x0, y, t.w, t.h);
        shader.setVec4("uColor", r, g, b, a);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        return t.w;
    }

    /** Largura em pixels do texto, sem criar textura (para quebrar linhas). */
    float measure(String s, int size) {
        return tr.width(s, Math.max(size, 8));
    }

    /**
     * Desenha só o começo de um texto (efeito de digitação): mostra "chars" caracteres.
     * x é a borda esquerda do texto inteiro (o texto não se mexe enquanto aparece).
     */
    void textPrefix(String s, int size, float x, float y, float r, float g, float b, float a, int chars) {
        if (chars <= 0 || s.isEmpty()) return;
        int sz = Math.max(size, 8);
        TextRenderer.Tex t = tr.get(s, sz);
        float total = tr.width(s, sz);
        float shown = chars >= s.length() ? total : tr.width(s.substring(0, chars), sz);
        float texW = Math.min(t.w, shown + TextRenderer.PAD * 2);
        glBindTexture(GL_TEXTURE_2D, t.id);
        shader.setInt("uMode", 1);
        shader.setVec2("uUvScale", texW / t.w, 1f);
        shader.setVec2("uUvOff", 0f, 0f);
        shader.setVec4("uRect", x - TextRenderer.PAD, y, texW, t.h);
        shader.setVec4("uColor", r, g, b, a);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    // largura de cada prefixo de um texto (posição de cada letra), guardada para não recalcular a cada quadro
    private final java.util.LinkedHashMap<String, float[]> offsetCache = new java.util.LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, float[]> e) {
            return size() > 128;
        }
    };

    private float[] glyphOffsets(String s, int size) {
        String key = size + "|" + s;
        float[] o = offsetCache.get(key);
        if (o == null) {
            o = new float[s.length() + 1];
            for (int i = 1; i <= s.length(); i++) o[i] = tr.width(s.substring(0, i), size);
            offsetCache.put(key, o);
        }
        return o;
    }

    private static float hash01(int i, int t) {
        int h = i * 374761393 + t * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xffff) / 65535f;
    }

    /**
     * Como textPrefix, mas cada letra treme sozinha (para a fala da Sara). "amp" é o tremor máximo em pixels;
     * a posição de cada letra muda ~22 vezes por segundo.
     */
    void textShaky(String s, int size, float x, float y, float r, float g, float b, float a,
                   int chars, float amp, float time) {
        if (chars <= 0 || s.isEmpty()) return;
        int sz = Math.max(size, 8);
        TextRenderer.Tex t = tr.get(s, sz);
        float[] off = glyphOffsets(s, sz);
        int n = Math.min(chars, s.length());
        int tick = (int) (time * 22f);
        glBindTexture(GL_TEXTURE_2D, t.id);
        shader.setInt("uMode", 1);
        shader.setVec4("uColor", r, g, b, a);
        for (int i = 0; i < n; i++) {
            if (s.charAt(i) == ' ') continue;
            // fatia da textura que contém essa letra (com 1 px de folga para o contorno)
            float x0 = i == 0 ? 0f : Math.max(0f, TextRenderer.PAD + off[i] - 1f);
            float x1 = i == s.length() - 1 ? t.w : Math.min(t.w, TextRenderer.PAD + off[i + 1] + 1f);
            if (x1 <= x0) continue;
            float dx = (hash01(i, tick) - 0.5f) * 2f * amp;
            float dy = (hash01(i + 977, tick + 31) - 0.5f) * 2f * amp;
            shader.setVec2("uUvScale", (x1 - x0) / t.w, 1f);
            shader.setVec2("uUvOff", x0 / t.w, 0f);
            shader.setVec4("uRect", x - TextRenderer.PAD + x0 + dx, y + dy, x1 - x0, t.h);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        }
        shader.setVec2("uUvOff", 0f, 0f);
    }

    /** Clareia a tela inteira somando branco (brilho acima de 100%). */
    void lift(float w, float h, float amount) {
        glBlendFunc(GL_SRC_ALPHA, GL_ONE);
        rect(0, 0, w, h, 1f, 1f, 1f, amount);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    }

    /** Desenha uma imagem (textura OpenGL) no retângulo dado, com transparência "a". */
    void image(int tex, float x, float y, float w, float h, float a) {
        glBindTexture(GL_TEXTURE_2D, tex);
        shader.setInt("uMode", 4);
        shader.setVec4("uRect", x, y, w, h);
        shader.setVec4("uColor", 1f, 1f, 1f, a);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    int textHeight(int size) {
        return tr.get("Ag", Math.max(size, 8)).h;
    }
}
