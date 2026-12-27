package game;

import static org.lwjgl.opengl.GL33.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;

/**
 * Modelo 3D animado do monstro (malha com esqueleto + textura).
 *
 * Lê o arquivo "monster.bin" gerado por tools/fbx_to_monster.py. A malha está em
 * repouso, com altura 1 e pés em y=0, olhando para +Z. As animações (idle, walk,
 * run) são matrizes de ossos pré-calculadas; o vertex shader faz o "skinning".
 */
final class MonsterModel {

    static final int IDLE = 0, WALK = 1, RUN = 2, ATTACK = 3;

    private static final String VERT = """
        #version 330 core
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec2 aUv;
        layout(location = 2) in vec4 aBones;
        layout(location = 3) in vec4 aWeights;
        uniform mat4 uProj;
        uniform mat4 uView;
        uniform mat4 uModel;
        uniform mat4 uBones[32];
        out vec3 vWorld;
        out vec2 vUv;
        void main() {
            mat4 skin = uBones[int(aBones.x + 0.5)] * aWeights.x
                      + uBones[int(aBones.y + 0.5)] * aWeights.y
                      + uBones[int(aBones.z + 0.5)] * aWeights.z
                      + uBones[int(aBones.w + 0.5)] * aWeights.w;
            vec4 w = uModel * (skin * vec4(aPos, 1.0));
            vWorld = w.xyz;
            vUv = aUv;
            gl_Position = uProj * uView * w;
        }
        """;

    private static final String FRAG = """
        #version 330 core
        in vec3 vWorld;
        in vec2 vUv;
        out vec4 frag;
        uniform sampler2D uTex;
        uniform vec3 uCam;
        uniform vec3 uLightPos;
        uniform vec3 uLightDir;
        uniform vec3 uAmbient;
        uniform float uFlash;
        uniform float uInner;
        uniform float uOuter;
        uniform float uRange;
        uniform vec3 uFogColor;
        uniform float uFogStart;
        uniform float uFogEnd;

        void main() {
            vec3 albedo = pow(texture(uTex, vUv).rgb, vec3(2.2));

            vec3 n = normalize(cross(dFdx(vWorld), dFdy(vWorld)));
            if (dot(n, uCam - vWorld) < 0.0) n = -n;

            vec3 toL = uLightPos - vWorld;
            float d = length(toL);
            vec3 L = toL / max(d, 0.0001);
            float spot = smoothstep(uOuter, uInner, dot(-L, uLightDir));
            float att = clamp(1.0 - d / uRange, 0.0, 1.0);
            att *= att;
            float diff = max(dot(n, L), 0.0);
            vec3 light = vec3(1.0, 0.93, 0.78) * uFlash * spot * att * (0.25 + 0.9 * diff) * 2.4;

            vec3 col = albedo * (uAmbient * 1.6 + light);

            float fogT = smoothstep(uFogStart, uFogEnd, length(uCam - vWorld));
            col = mix(col, uFogColor, fogT);

            col = pow(col, vec3(1.0 / 2.2));
            frag = vec4(col, 1.0);
        }
        """;

    final Shader shader = new Shader(VERT, FRAG);

    private final int vao, vbo, ebo, indexCount, texture;
    private final int boneCount;
    private final float[] duration;
    private final float[][][] frames; // [clip][quadro][osso * 16]
    private final float[] tmpA, tmpB;

    private MonsterModel(Path bin, Path texPath) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(bin)).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic = new byte[4];
        b.get(magic);
        if (magic[0] != 'M' || magic[1] != 'N' || magic[2] != 'S' || magic[3] != 'T') {
            throw new IOException("Arquivo de modelo inválido: " + bin);
        }
        int version = b.getInt();
        if (version != 1) throw new IOException("Versão do modelo não suportada: " + version);
        boneCount = b.getInt();
        int vcount = b.getInt();
        int icount = b.getInt();
        int clips = b.getInt();
        b.getFloat(); // altura normalizada (sempre 1)

        float[] vdata = new float[vcount * 13];
        b.asFloatBuffer().get(vdata);
        b.position(b.position() + vdata.length * 4);
        int[] idata = new int[icount];
        b.asIntBuffer().get(idata);
        b.position(b.position() + idata.length * 4);
        indexCount = icount;

        duration = new float[clips];
        frames = new float[clips][][];
        for (int c = 0; c < clips; c++) {
            int n = b.getInt();
            duration[c] = b.getFloat();
            frames[c] = new float[n][boneCount * 16];
            for (int f = 0; f < n; f++) {
                b.asFloatBuffer().get(frames[c][f]);
                b.position(b.position() + boneCount * 64);
            }
        }
        tmpA = new float[boneCount * 16];
        tmpB = new float[boneCount * 16];

        // malha
        final int stride = 13 * 4;
        vao = glGenVertexArrays();
        glBindVertexArray(vao);
        vbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, vdata, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 12);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 4, GL_FLOAT, false, stride, 20);
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(3, 4, GL_FLOAT, false, stride, 36);
        glEnableVertexAttribArray(3);
        ebo = glGenBuffers();
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ebo);
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, idata, GL_STATIC_DRAW);
        glBindVertexArray(0);

        // textura
        BufferedImage img = ImageIO.read(texPath.toFile());
        if (img == null) throw new IOException("Não consegui ler a textura: " + texPath);
        int w = img.getWidth(), h = img.getHeight();
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        for (int p : px) {
            buf.put((byte) ((p >> 16) & 255));
            buf.put((byte) ((p >> 8) & 255));
            buf.put((byte) (p & 255));
            buf.put((byte) 255);
        }
        buf.flip();
        texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf);
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
    }

    static MonsterModel load(Path bin, Path texPath) throws IOException {
        return new MonsterModel(bin, texPath);
    }

    int boneArraySize() {
        return boneCount * 16;
    }

    /** Duração (segundos) de um ciclo da animação à velocidade normal. */
    /** Quantos clipes o arquivo tem (arquivos antigos podem não ter o de ataque). */
    int clipCount() {
        return duration.length;
    }

    float duration(int clip) {
        return duration[clip];
    }

    /**
     * Calcula as matrizes dos ossos misturando duas animações.
     * phase vai de 0 a 1 (um ciclo); blend 0 = só A, 1 = só B.
     */
    void evaluate(int clipA, float phaseA, int clipB, float phaseB, float blend, float[] out) {
        sample(clipA, phaseA, tmpA);
        if (blend <= 0.001f) {
            System.arraycopy(tmpA, 0, out, 0, out.length);
            return;
        }
        sample(clipB, phaseB, tmpB);
        for (int i = 0; i < out.length; i++) out[i] = tmpA[i] + (tmpB[i] - tmpA[i]) * blend;
    }

    private void sample(int clip, float phase, float[] out) {
        float[][] fr = frames[clip];
        int n = fr.length;
        float f = (phase - (float) Math.floor(phase)) * n;
        int i0 = Math.min((int) f, n - 1);
        int i1 = (i0 + 1) % n;
        float t = f - i0;
        float[] a = fr[i0], c = fr[i1];
        for (int i = 0; i < out.length; i++) out[i] = a[i] + (c[i] - a[i]) * t;
    }

    /** Desenha. O chamador já ativou o shader, enviou câmera/luz/neblina e a matriz uModel. */
    void draw(float[] boneMats) {
        shader.setMat4Array("uBones", boneMats);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texture);
        shader.setInt("uTex", 0);
        glBindVertexArray(vao);
        glDrawElements(GL_TRIANGLES, indexCount, GL_UNSIGNED_INT, 0);
        glBindVertexArray(0);
    }
}
