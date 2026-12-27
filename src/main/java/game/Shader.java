package game;

import static org.lwjgl.opengl.GL33.*;

import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;

public final class Shader {
    private final int program;
    private final Map<String, Integer> cache = new HashMap<>();

    public Shader(String vertexSrc, String fragmentSrc) {
        int v = compile(GL_VERTEX_SHADER, vertexSrc);
        int f = compile(GL_FRAGMENT_SHADER, fragmentSrc);
        program = glCreateProgram();
        glAttachShader(program, v);
        glAttachShader(program, f);
        glLinkProgram(program);
        if (glGetProgrami(program, GL_LINK_STATUS) == 0) {
            throw new IllegalStateException("Erro ao linkar shader: " + glGetProgramInfoLog(program));
        }
        glDeleteShader(v);
        glDeleteShader(f);
    }

    private static int compile(int type, String src) {
        int s = glCreateShader(type);
        glShaderSource(s, src);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) {
            throw new IllegalStateException("Erro ao compilar shader: " + glGetShaderInfoLog(s));
        }
        return s;
    }

    public void use() {
        glUseProgram(program);
    }

    private int loc(String name) {
        return cache.computeIfAbsent(name, k -> glGetUniformLocation(program, k));
    }

    public void setMat4(String name, Matrix4f m) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer fb = stack.mallocFloat(16);
            m.get(fb);
            glUniformMatrix4fv(loc(name), false, fb);
        }
    }

    public void setVec3(String name, float x, float y, float z) {
        glUniform3f(loc(name), x, y, z);
    }

    public void setFloat(String name, float v) {
        glUniform1f(loc(name), v);
    }

    /** Envia um vetor de matrizes 4x4 (16 floats cada, coluna-principal). O tamanho do array define a quantidade. */
    public void setMat4Array(String name, float[] data) {
        glUniformMatrix4fv(loc(name), false, data);
    }

    public void setInt(String name, int v) {
        glUniform1i(loc(name), v);
    }

    public void setVec2(String name, float x, float y) {
        glUniform2f(loc(name), x, y);
    }

    public void setVec4(String name, float x, float y, float z, float w) {
        glUniform4f(loc(name), x, y, z, w);
    }
}
