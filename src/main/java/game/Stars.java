package game;

import static org.lwjgl.opengl.GL33.*;

import java.nio.FloatBuffer;
import java.util.Random;

import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;

/**
 * Estrelas do céu noturno: poucos pontinhos em posições aleatórias (sempre as mesmas) que acendem e apagam
 * devagar, cada um no seu ritmo. Um único draw call, sem textura. É desenhado antes do mapa, no fundo
 * (profundidade máxima), então tudo que o mapa desenha cobre as estrelas.
 */
final class Stars {
    static final int COUNT = 80;
    private static final int FLOATS = 8;      // dir(3) | canto(2) | fase, velocidade, tamanho

    private static final String VERT = """
        #version 330 core
        layout(location = 0) in vec3 aDir;
        layout(location = 1) in vec2 aCorner;
        layout(location = 2) in vec3 aInfo;
        uniform mat4 uProj;
        uniform mat4 uView;
        uniform float uTime;
        uniform float uAspect;
        out vec2 vC;
        out float vA;
        void main() {
            vec4 p = uProj * vec4(mat3(uView) * aDir, 1.0);
            p.z = p.w * 0.9999;
            float s = sin(uTime * aInfo.y + aInfo.x);
            float a = clamp((s - 0.30) / 0.70, 0.0, 1.0);     // fica apagada na maior parte do tempo
            vA = a * a * (3.0 - 2.0 * a);
            p.xy += aCorner * aInfo.z * p.w * vec2(1.0 / uAspect, 1.0);
            vC = aCorner;
            gl_Position = p;
        }
        """;

    private static final String FRAG = """
        #version 330 core
        in vec2 vC;
        in float vA;
        out vec4 frag;
        void main() {
            float r = clamp(1.0 - length(vC), 0.0, 1.0);
            float a = vA * r * r;
            frag = vec4(0.82, 0.88, 1.0, a);
        }
        """;

    private final Shader shader = new Shader(VERT, FRAG);
    private final int vao = glGenVertexArrays();
    private final int vbo = glGenBuffers();

    Stars() {
        Random rnd = new Random(20261213L);
        FloatBuffer b = BufferUtils.createFloatBuffer(COUNT * 6 * FLOATS);
        float[][] corner = {{-1, -1}, {1, -1}, {1, 1}, {-1, -1}, {1, 1}, {-1, 1}};
        for (int i = 0; i < COUNT; i++) {
            float y = 0.06f + rnd.nextFloat() * 0.94f;                 // só acima do horizonte
            double ang = rnd.nextDouble() * Math.PI * 2;
            float r = (float) Math.sqrt(1.0 - y * y);
            float dx = (float) Math.cos(ang) * r, dz = (float) Math.sin(ang) * r;
            float phase = rnd.nextFloat() * 6.2832f;
            float speed = 0.45f + rnd.nextFloat() * 0.9f;             // ciclos de ~4,5 a ~14 s
            float size = 0.0028f + rnd.nextFloat() * 0.0042f;
            for (float[] c : corner) {
                b.put(dx).put(y).put(dz).put(c[0]).put(c[1]).put(phase).put(speed).put(size);
            }
        }
        b.flip();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, b, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, FLOATS * 4, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, FLOATS * 4, 12);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 3, GL_FLOAT, false, FLOATS * 4, 20);
        glEnableVertexAttribArray(2);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
    }

    void draw(Matrix4f proj, Matrix4f view, float time, float aspect) {
        shader.use();
        shader.setMat4("uProj", proj);
        shader.setMat4("uView", view);
        shader.setFloat("uTime", time);
        shader.setFloat("uAspect", aspect);
        glDisable(GL_DEPTH_TEST);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE);
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, COUNT * 6);
        glBindVertexArray(0);
        glDisable(GL_BLEND);
        glEnable(GL_DEPTH_TEST);
    }
}
