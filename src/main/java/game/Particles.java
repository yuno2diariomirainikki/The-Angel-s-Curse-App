package game;

import static org.lwjgl.opengl.GL33.*;

import java.nio.FloatBuffer;
import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;

/**
 * Fumaça negra e borboletas negras (quadrados virados para a câmera). Tudo é desenhado em um único
 * draw call por quadro, com no máximo MAX partículas, então o efeito é barato.
 */
final class Particles {
    static final int MAX = 160;
    private static final int FLOATS = 7;      // x y z | u v | alpha | tipo+semente
    private static final int VERTS = 6;

    private static final String VERT = """
        #version 330 core
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec2 aUv;
        layout(location = 2) in vec2 aInfo;   // x = transparência, y = tipo (parte inteira) + semente (fração)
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
            float type = floor(vInfo.y);
            float seed = fract(vInfo.y);
            float a;
            vec3 col;
            if (type < 0.5) {
                // fumaça: mancha macia de contorno irregular (muda com a semente)
                float ang = atan(p.y, p.x + 1e-5);
                float wob = 0.18 * sin(3.0 * ang + seed * 20.0) + 0.12 * sin(5.0 * ang + seed * 37.0);
                a = 1.0 - smoothstep(0.2, 1.0, length(p) * (1.0 + wob));
                col = vec3(0.020, 0.017, 0.028);
            } else {
                // borboleta: asa de cima e de baixo (inclinadas, espelhadas) + corpo fino
                float w = abs(p.x);
                vec2 q = vec2(w - 0.42, p.y - 0.30);
                vec2 u = vec2(q.x * 0.8525 + q.y * 0.5227, -q.x * 0.5227 + q.y * 0.8525);
                float up = 1.0 - smoothstep(0.80, 1.0, length(u / vec2(0.62, 0.30)));
                vec2 q2 = vec2(w - 0.30, p.y + 0.38);
                vec2 l = vec2(q2.x * 0.9004 - q2.y * 0.4350, q2.x * 0.4350 + q2.y * 0.9004);
                float lo = 1.0 - smoothstep(0.80, 1.0, length(l / vec2(0.34, 0.22)));
                float body = (1.0 - smoothstep(0.03, 0.07, w)) * (1.0 - smoothstep(0.55, 0.70, abs(p.y)));
                a = max(max(up, lo), body);
                col = mix(vec3(0.16, 0.10, 0.24), vec3(0.012, 0.008, 0.018), smoothstep(0.0, 0.55, a));
            }
            frag = vec4(col, a * vInfo.x);
        }
        """;

    private final Shader shader = new Shader(VERT, FRAG);
    private final int vao = glGenVertexArrays();
    private final int vbo = glGenBuffers();
    private final FloatBuffer buf = BufferUtils.createFloatBuffer(MAX * VERTS * FLOATS);
    private final Random rnd = new Random(1234);

    private final float[] x = new float[MAX], y = new float[MAX], z = new float[MAX];
    private final float[] vx = new float[MAX], vy = new float[MAX], vz = new float[MAX];
    private final float[] age = new float[MAX], life = new float[MAX], size = new float[MAX];
    private final float[] seed = new float[MAX], phase = new float[MAX], spin = new float[MAX];
    private final boolean[] bfly = new boolean[MAX];
    private int n;

    Particles() {
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, (long) MAX * VERTS * FLOATS * 4, GL_DYNAMIC_DRAW);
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

    void clear() {
        n = 0;
    }

    private float r(float a, float b) {
        return a + rnd.nextFloat() * (b - a);
    }

    /** Solta partículas dentro de um cilindro (raio, altura) com base em (cx, cy, cz). */
    void emit(float cx, float cy, float cz, float radius, float height, int smoke, int butterflies) {
        for (int k = 0; k < smoke + butterflies && n < MAX; k++) {
            boolean b = k >= smoke;
            int i = n++;
            double a = rnd.nextDouble() * Math.PI * 2;
            float rr = (float) Math.sqrt(rnd.nextDouble()) * radius;
            x[i] = cx + (float) Math.cos(a) * rr;
            z[i] = cz + (float) Math.sin(a) * rr;
            y[i] = cy + rnd.nextFloat() * height;
            age[i] = 0f;
            seed[i] = rnd.nextFloat() * 0.98f;
            phase[i] = rnd.nextFloat() * 6.28f;
            bfly[i] = b;
            if (b) {
                life[i] = r(1.5f, 2.6f);
                size[i] = r(0.16f, 0.27f);
                vy[i] = r(0.7f, 1.5f);
                spin[i] = r(2f, 4f) * (rnd.nextBoolean() ? 1f : -1f);
                vx[i] = vz[i] = 0f;
            } else {
                life[i] = r(1.1f, 1.9f);
                size[i] = r(0.45f, 0.8f);
                vx[i] = r(-0.45f, 0.45f);
                vz[i] = r(-0.45f, 0.45f);
                vy[i] = r(0.35f, 0.9f);
                spin[i] = 0f;
            }
        }
    }

    void update(float dt) {
        for (int i = 0; i < n; ) {
            age[i] += dt;
            if (age[i] >= life[i]) {              // morreu: troca pelo último
                int l = --n;
                if (i != l) {
                    x[i] = x[l]; y[i] = y[l]; z[i] = z[l];
                    vx[i] = vx[l]; vy[i] = vy[l]; vz[i] = vz[l];
                    age[i] = age[l]; life[i] = life[l]; size[i] = size[l];
                    seed[i] = seed[l]; phase[i] = phase[l]; spin[i] = spin[l]; bfly[i] = bfly[l];
                }
                continue;
            }
            if (bfly[i]) {                         // sobe em espiral
                float ang = phase[i] + spin[i] * age[i];
                x[i] += (float) Math.cos(ang) * 0.8f * dt;
                z[i] += (float) Math.sin(ang) * 0.8f * dt;
                y[i] += vy[i] * dt;
            } else {                               // fumaça sobe devagar e vai parando
                float drag = Math.max(0f, 1f - 0.9f * dt);
                vx[i] *= drag;
                vz[i] *= drag;
                x[i] += vx[i] * dt;
                y[i] += vy[i] * dt;
                z[i] += vz[i] * dt;
            }
            i++;
        }
    }

    /** right/up = eixos da câmera (para as partículas ficarem de frente para ela). */
    void draw(Matrix4f proj, Matrix4f view, Vector3f right, Vector3f up) {
        if (n == 0) return;
        buf.clear();
        for (int i = 0; i < n; i++) {
            float t = age[i] / life[i];
            float alpha, s, wScale = 1f;
            float rx = right.x, ry = right.y, rz = right.z, ux = up.x, uy = up.y, uz = up.z;
            if (bfly[i]) {
                alpha = Math.min(t / 0.10f, 1f) * Math.min((1f - t) / 0.30f, 1f);
                s = size[i];
                wScale = 0.25f + 0.75f * Math.abs((float) Math.cos(age[i] * 16f + phase[i]));   // bater de asas
                float rot = (float) Math.sin(age[i] * 3f + phase[i]) * 0.6f;
                float c = (float) Math.cos(rot), sn = (float) Math.sin(rot);
                rx = right.x * c + up.x * sn; ry = right.y * c + up.y * sn; rz = right.z * c + up.z * sn;
                ux = -right.x * sn + up.x * c; uy = -right.y * sn + up.y * c; uz = -right.z * sn + up.z * c;
            } else {
                alpha = 0.85f * Math.min(t / 0.15f, 1f) * (1f - t);
                s = size[i] * (1f + 1.2f * t);
            }
            float kind = (bfly[i] ? 1f : 0f) + seed[i];
            float hx = rx * s * wScale, hy = ry * s * wScale, hz = rz * s * wScale;
            float vx_ = ux * s, vy_ = uy * s, vz_ = uz * s;
            // cantos: (-1,-1) (1,-1) (1,1) (-1,1)
            float[][] c = {
                {x[i] - hx - vx_, y[i] - hy - vy_, z[i] - hz - vz_, 0f, 0f},
                {x[i] + hx - vx_, y[i] + hy - vy_, z[i] + hz - vz_, 1f, 0f},
                {x[i] + hx + vx_, y[i] + hy + vy_, z[i] + hz + vz_, 1f, 1f},
                {x[i] - hx + vx_, y[i] - hy + vy_, z[i] - hz + vz_, 0f, 1f}
            };
            int[] order = {0, 1, 2, 0, 2, 3};
            for (int k : order) {
                buf.put(c[k][0]).put(c[k][1]).put(c[k][2]).put(c[k][3]).put(c[k][4]).put(alpha).put(kind);
            }
        }
        buf.flip();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, buf);

        shader.use();
        shader.setMat4("uProj", proj);
        shader.setMat4("uView", view);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDepthMask(false);
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, n * VERTS);
        glBindVertexArray(0);
        glDepthMask(true);
        glDisable(GL_BLEND);
    }

    void dispose() {
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
    }
}
