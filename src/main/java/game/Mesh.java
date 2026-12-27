package game;

import static org.lwjgl.opengl.GL33.*;

/** Malha de triângulos com formato intercalado: posição(3) + uv(2). */
public final class Mesh {
    private final int vao;
    private final int vbo;
    private final int count;

    public Mesh(float[] data) {
        count = data.length / 5;
        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, data, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 20, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, 20, 12);
        glEnableVertexAttribArray(1);
        glBindVertexArray(0);
    }

    public void draw() {
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, count);
        glBindVertexArray(0);
    }

    public void dispose() {
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
    }

    /** Cubo unitário centrado na origem (de -0.5 a 0.5). */
    public static Mesh cube() {
        float[][] c = {
            {-.5f, -.5f, -.5f}, {.5f, -.5f, -.5f}, {.5f, .5f, -.5f}, {-.5f, .5f, -.5f},
            {-.5f, -.5f, .5f}, {.5f, -.5f, .5f}, {.5f, .5f, .5f}, {-.5f, .5f, .5f}
        };
        int[][] faces = {
            {0, 1, 2, 3}, {5, 4, 7, 6}, {4, 0, 3, 7}, {1, 5, 6, 2}, {3, 2, 6, 7}, {4, 5, 1, 0}
        };
        float[] data = new float[6 * 6 * 5];
        int i = 0;
        for (int[] f : faces) {
            int[] order = {0, 1, 2, 0, 2, 3};
            for (int k : order) {
                float[] p = c[f[k]];
                data[i++] = p[0];
                data[i++] = p[1];
                data[i++] = p[2];
                data[i++] = 0f;
                data[i++] = 0f;
            }
        }
        return new Mesh(data);
    }
}
