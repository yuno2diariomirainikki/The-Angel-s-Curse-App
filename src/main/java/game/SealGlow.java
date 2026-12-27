package game;

import static org.lwjgl.opengl.GL33.*;

import java.nio.FloatBuffer;
import java.util.List;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;

/** Halo vermelho suave (quadrado virado para a câmera, mistura aditiva) ao redor de cada Selo. Um draw call. */
final class SealGlow {
    private static final int MAX = 16;

    private static final String VERT = """
        #version 330 core
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec3 aInfo;     // uv, intensidade
        uniform mat4 uProj;
        uniform mat4 uView;
        out vec2 vUv;
        out float vI;
        void main() {
            vUv = aInfo.xy;
            vI = aInfo.z;
            gl_Position = uProj * uView * vec4(aPos, 1.0);
        }
        """;

    private static final String FRAG = """
        #version 330 core
        in vec2 vUv;
        in float vI;
        out vec4 frag;
        void main() {
            float d = length(vUv * 2.0 - 1.0);
            float a = 1.0 - smoothstep(0.0, 1.0, d);
            a = a * a * a;
            vec3 col = vec3(1.0, 0.10, 0.06) * a * vI;
            frag = vec4(col, a * vI);
        }
        """;

    private final Shader shader = new Shader(VERT, FRAG);
    private final int vao = glGenVertexArrays();
    private final int vbo = glGenBuffers();
    private final FloatBuffer buf = BufferUtils.createFloatBuffer(MAX * 6 * 6);

    SealGlow() {
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, (long) MAX * 6 * 6 * 4, GL_DYNAMIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 24, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 3, GL_FLOAT, false, 24, 12);
        glEnableVertexAttribArray(1);
        glBindVertexArray(0);
    }

    /** glows: cada item = {x, y, z (centro), raio (m), intensidade}. */
    void draw(Matrix4f proj, Matrix4f view, Vector3f right, Vector3f up, List<float[]> glows) {
        if (glows.isEmpty()) return;
        buf.clear();
        int n = 0;
        for (float[] g : glows) {
            if (n >= MAX) break;
            float r = g[3];
            float[][] c = {{-1, -1, 0, 0}, {1, -1, 1, 0}, {1, 1, 1, 1}, {-1, -1, 0, 0}, {1, 1, 1, 1}, {-1, 1, 0, 1}};
            for (float[] k : c) {
                buf.put(g[0] + (right.x * k[0] + up.x * k[1]) * r);
                buf.put(g[1] + (right.y * k[0] + up.y * k[1]) * r);
                buf.put(g[2] + (right.z * k[0] + up.z * k[1]) * r);
                buf.put(k[2]);
                buf.put(k[3]);
                buf.put(g[4]);
            }
            n++;
        }
        buf.flip();
        shader.use();
        shader.setMat4("uProj", proj);
        shader.setMat4("uView", view);
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, buf);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE);
        glDepthMask(false);
        glDrawArrays(GL_TRIANGLES, 0, n * 6);
        glDepthMask(true);
        glDisable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glBindVertexArray(0);
    }
}
