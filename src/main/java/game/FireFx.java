package game;

import static org.lwjgl.opengl.GL33.*;

import java.nio.FloatBuffer;
import java.util.List;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;

/**
 * Chamas e brasas do fogo do isqueiro (e do brilho do próprio isqueiro). São quadrados virados para a câmera, de
 * mistura aditiva (a luz soma), calculados a cada quadro a partir do tempo: não há simulação para guardar.
 * Um único draw call por quadro.
 */
final class FireFx {
    /** Um fogo aceso no chão. */
    static final class Fire {
        float x, y, z;          // base da chama (y = altura do chão)
        float age, life;        // idade e duração (s)
        float scale = 1f;       // 1 = fogueirinha; maior = chama mais alta (o espantalho)
        boolean scarecrow;      // este fogo queima o espantalho
        float snuff;            // quanto tempo a Sara já passou batendo nele (s)

        /** Intensidade da luz e das chamas: acende rápido, tremula, e apaga no fim da vida. */
        float intensity(float time) {
            float in = Math.min(1f, age / 0.35f);
            float out = Math.min(1f, Math.max(0f, (life - age) / 1.6f));
            float flick = 0.86f + 0.14f * (float) Math.sin(time * 23f + x * 3f) * (float) Math.sin(time * 9.1f + z);
            return in * out * flick;
        }
    }

    static final int MAX_FLAMES = 360;
    static final int PER_FIRE = 26;
    private static final int FLOATS = 7;      // x y z | u v | alpha | cor (0 = brasa clara, 1 = vermelho/fumaça)
    private static final int VERTS = 6;

    private static final String VERT = """
        #version 330 core
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec2 aUv;
        layout(location = 2) in vec2 aInfo;   // x = transparência, y = posição na rampa de cor
        uniform mat4 uProj;
        uniform mat4 uView;
        out vec2 vUv;
        out vec2 vInfo;
        void main() {
            vUv = aUv;
            vInfo = aInfo;
            gl_Position = uProj * uView * vec4(aPos, 1.0);
        }
        """;

    private static final String FRAG = """
        #version 330 core
        in vec2 vUv;
        in vec2 vInfo;
        out vec4 frag;
        void main() {
            vec2 p = vUv * 2.0 - 1.0;
            // gota alongada para cima: mais fina no topo
            p.x *= 1.0 + 0.9 * max(p.y, 0.0);
            float a = 1.0 - smoothstep(0.15, 1.0, length(p));
            a *= a;
            float t = clamp(vInfo.y, 0.0, 1.0);
            vec3 hot = vec3(1.0, 0.92, 0.55);
            vec3 mid = vec3(1.0, 0.45, 0.08);
            vec3 cold = vec3(0.45, 0.07, 0.02);
            vec3 col = t < 0.5 ? mix(hot, mid, t * 2.0) : mix(mid, cold, (t - 0.5) * 2.0);
            frag = vec4(col * a * vInfo.x, a * vInfo.x);
        }
        """;

    private final Shader shader = new Shader(VERT, FRAG);
    private final int vao = glGenVertexArrays();
    private final int vbo = glGenBuffers();
    private final FloatBuffer buf = BufferUtils.createFloatBuffer(MAX_FLAMES * VERTS * FLOATS);
    private int n;

    FireFx() {
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, (long) MAX_FLAMES * VERTS * FLOATS * 4, GL_DYNAMIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, FLOATS * 4, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, FLOATS * 4, 12);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 2, GL_FLOAT, false, FLOATS * 4, 20);
        glEnableVertexAttribArray(2);
        glBindVertexArray(0);
    }

    int count() {
        return n;
    }

    private void quad(Vector3f right, Vector3f up, float cx, float cy, float cz, float hw, float hh, float alpha, float color) {
        if (n >= MAX_FLAMES) return;
        n++;
        float rx = right.x * hw, ry = right.y * hw, rz = right.z * hw;
        float ux = up.x * hh, uy = up.y * hh, uz = up.z * hh;
        float[][] c = {
            {cx - rx - ux, cy - ry - uy, cz - rz - uz, 0f, 0f},
            {cx + rx - ux, cy + ry - uy, cz + rz - uz, 1f, 0f},
            {cx + rx + ux, cy + ry + uy, cz + rz + uz, 1f, 1f},
            {cx - rx + ux, cy - ry + uy, cz - rz + uz, 0f, 1f}
        };
        int[] order = {0, 1, 2, 0, 2, 3};
        for (int k : order) buf.put(c[k][0]).put(c[k][1]).put(c[k][2]).put(c[k][3]).put(c[k][4]).put(alpha).put(color);
    }

    private static float fract(float v) {
        return v - (float) Math.floor(v);
    }

    /**
     * Desenha as chamas dos fogos e (se glintAt != null) um pontinho de brilho do isqueiro caído no chão.
     * right/up = eixos da câmera.
     */
    void draw(Matrix4f proj, Matrix4f view, Vector3f right, Vector3f up, List<Fire> fires, float time, float[] glint) {
        buf.clear();
        n = 0;
        for (int fi = 0; fi < fires.size(); fi++) {
            Fire f = fires.get(fi);
            float inten = f.intensity(time);
            if (inten <= 0.01f) continue;
            float h = 1.15f * f.scale;                  // altura máxima das línguas de fogo
            float w = 0.34f * f.scale;                  // largura da base
            for (int k = 0; k < PER_FIRE; k++) {
                float ph = (k * 0.6180339f) % 1f;       // fase fixa de cada língua
                float t = fract(time * (0.9f + 0.5f * ((k * 7) % 5) / 4f) + ph);
                float ang = (k * 2.399f) + time * 0.7f;
                float spread = w * (1f - t * 0.55f) * (0.35f + 0.65f * ((k * 13) % 7) / 6f);
                float sway = 0.12f * f.scale * (float) Math.sin(time * 3.1f + k) * t;
                float cx = f.x + (float) Math.cos(ang) * spread + sway;
                float cz = f.z + (float) Math.sin(ang) * spread + sway * 0.7f;
                float cy = f.y + 0.08f + h * t * (0.6f + 0.4f * ((k * 5) % 4) / 3f);
                float size = (0.30f + 0.18f * ((k * 3) % 4) / 3f) * f.scale * (1f - 0.65f * t);
                float alpha = inten * (1f - t) * 0.95f;
                quad(right, up, cx, cy, cz, size * 0.62f, size, alpha, t * 0.9f);
            }
            // brasa grande e clara na base: dá o miolo brilhante
            quad(right, up, f.x, f.y + 0.22f * f.scale, f.z, 0.55f * f.scale, 0.42f * f.scale, inten * 0.8f, 0.05f);
            // faíscas subindo
            for (int k = 0; k < 5; k++) {
                float t = fract(time * 0.55f + k * 0.2f + f.x);
                float cx = f.x + (float) Math.sin(time * 1.7f + k * 2.1f) * 0.5f * f.scale * t;
                float cz = f.z + (float) Math.cos(time * 1.3f + k * 1.7f) * 0.5f * f.scale * t;
                float cy = f.y + 0.3f + 2.2f * f.scale * t;
                quad(right, up, cx, cy, cz, 0.035f, 0.05f, inten * (1f - t), 0.2f);
            }
        }
        if (glint != null) {                           // isqueiro no chão: um brilho dourado que pulsa
            float pulse = 0.55f + 0.45f * (float) Math.sin(time * 3.2f);
            quad(right, up, glint[0], glint[1] + 0.05f, glint[2], 0.22f, 0.22f, 0.55f * pulse, 0.25f);
            quad(right, up, glint[0], glint[1] + 0.05f, glint[2], 0.07f, 0.07f, 0.9f * pulse, 0.0f);
        }
        if (n == 0) return;
        buf.flip();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, buf);

        shader.use();
        shader.setMat4("uProj", proj);
        shader.setMat4("uView", view);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE);                   // aditivo: o fogo brilha por cima da escuridão
        glDepthMask(false);
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, n * VERTS);
        glBindVertexArray(0);
        glDepthMask(true);
        glDisable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    }

    void dispose() {
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
    }
}
