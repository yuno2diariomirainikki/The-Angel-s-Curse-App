package game;

import static org.lwjgl.opengl.GL33.*;

import java.util.ArrayList;
import java.util.List;

import org.joml.FrustumIntersection;
import org.joml.Vector3f;

/**
 * Mapa na placa de vídeo: um único buffer de vértices e, para cada pedaço do mapa e material,
 * uma lista de índices. A cada quadro só são desenhados os pedaços que estão perto
 * (dentro da névoa) e dentro do campo de visão.
 */
final class ChunkedMesh {

    /** Diz se há uma parede alta entre dois pontos do plano XZ (usado para não desenhar o que está atrás de paredes). */
    interface Occluder {
        boolean blocked(float x0, float z0, float x1, float z1);
    }

    /** Pontos de teste por pedaço (grade 5x5 sobre o retângulo do pedaço) e tamanho máximo de pedaço testado. */
    private static final int SAMPLE_GRID = 5;
    private static final float OCC_MAX_EXTENT = 24f;
    /** Pedaços a esta distância da câmera (m) são sempre desenhados. */
    private static final float OCC_ALWAYS_NEAR = 3f;

    private static final class Part {
        int vao, ebo, count, texture;
        float r = 1f, g = 1f, b = 1f;
        boolean ground;                         // plano do terreno: recua um pouco para não brigar com pisos na mesma altura
        float minX, minY, minZ, maxX, maxY, maxZ;
        int triangles;
        float[] sx, sz;                         // alguns pontos reais da geometria (XZ) para testar se está atrás de uma parede
    }

    private final List<Part> parts = new ArrayList<>();
    private final TextureLib textures = new TextureLib();
    private int vbo;
    private int drawn, occluded;
    private long drawnTris;

    ChunkedMesh(ObjLoader.MapData md) {
        textures.preload(java.util.Arrays.asList(md.materialTexture));     // decodifica as texturas em paralelo
        vbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, md.vertices, GL_STATIC_DRAW);

        for (ObjLoader.Batch bt : md.batches) {
            Part p = new Part();
            p.count = bt.indices.length;
            p.triangles = p.count / 3;
            p.minX = bt.minX;
            p.minY = bt.minY;
            p.minZ = bt.minZ;
            p.maxX = bt.maxX;
            p.maxY = bt.maxY;
            p.maxZ = bt.maxZ;
            p.ground = md.terrain && bt.cls == ObjLoader.CLS_FLOOR;
            buildSamples(p, bt, md.vertices);
            p.texture = textures.get(md.materialTexture[bt.material]);
            if (p.texture == 0) {                       // sem textura: cor simples por tipo
                float[] kd = bt.material < md.materialKd.length ? md.materialKd[bt.material] : null;
                float[] c = kd != null ? kd : ObjLoader.fallbackColor(bt.cls);     // cor do .mtl (Kd) se houver
                p.r = c[0];
                p.g = c[1];
                p.b = c[2];
            }
            p.vao = glGenVertexArrays();
            p.ebo = glGenBuffers();
            glBindVertexArray(p.vao);
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glVertexAttribPointer(0, 3, GL_FLOAT, false, 20, 0);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(1, 2, GL_FLOAT, false, 20, 12);
            glEnableVertexAttribArray(1);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, p.ebo);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, bt.indices, GL_STATIC_DRAW);
            glBindVertexArray(0);
            parts.add(p);
        }
    }

    /**
     * Escolhe até 25 vértices reais do pedaço (um por célula de uma grade 5x5 sobre ele). Se nenhum deles é visível da
     * câmera (parede alta no caminho), o pedaço inteiro fica de fora do desenho.
     */
    private static void buildSamples(Part p, ObjLoader.Batch bt, float[] vertices) {
        float ex = p.maxX - p.minX, ez = p.maxZ - p.minZ;
        if (ex > OCC_MAX_EXTENT || ez > OCC_MAX_EXTENT) return;          // pedaços enormes (planos do chão): sempre desenhados
        int g = SAMPLE_GRID;
        float[] sx = new float[g * g], sz = new float[g * g];
        boolean[] has = new boolean[g * g];
        float ix = ex > 1e-4f ? g / ex : 0f, iz = ez > 1e-4f ? g / ez : 0f;
        int found = 0;
        for (int i = 0; i < bt.indices.length && found < g * g; i++) {
            int v = bt.indices[i] * 5;
            float x = vertices[v], z = vertices[v + 2];
            int cx = Math.min(g - 1, (int) ((x - p.minX) * ix)), cz = Math.min(g - 1, (int) ((z - p.minZ) * iz));
            int c = cz * g + cx;
            if (has[c]) continue;
            has[c] = true;
            sx[found] = x;
            sz[found] = z;
            found++;
        }
        if (found == 0) return;
        p.sx = java.util.Arrays.copyOf(sx, found);
        p.sz = java.util.Arrays.copyOf(sz, found);
    }

    /** O pedaço está atrás de paredes altas? (nenhum de seus pontos é visível da câmera) */
    private static boolean hidden(Part p, Vector3f cam, Occluder occ) {
        if (p.sx == null) return false;
        if (cam.x > p.minX - OCC_ALWAYS_NEAR && cam.x < p.maxX + OCC_ALWAYS_NEAR
            && cam.z > p.minZ - OCC_ALWAYS_NEAR && cam.z < p.maxZ + OCC_ALWAYS_NEAR) return false;
        for (int i = 0; i < p.sx.length; i++) {
            float dx = p.sx[i] - cam.x, dz = p.sz[i] - cam.z;
            float len = (float) Math.sqrt(dx * dx + dz * dz);
            float k = len > 0.3f ? (len - 0.1f) / len : 0f;                // termina um pouco antes, para a própria parede não se esconder
            if (!occ.blocked(cam.x, cam.z, cam.x + dx * k, cam.z + dz * k)) return false;
        }
        return true;
    }

    void draw(Vector3f cam, float maxDist, FrustumIntersection frustum, Shader sh) {
        draw(cam, maxDist, frustum, sh, null);
    }

    void draw(Vector3f cam, float maxDist, FrustumIntersection frustum, Shader sh, Occluder occ) {
        drawn = 0;
        occluded = 0;
        drawnTris = 0;
        float md2 = maxDist * maxDist;
        int lastTex = -1;
        glActiveTexture(GL_TEXTURE0);
        for (Part p : parts) {
            float dx = Math.max(Math.max(p.minX - cam.x, 0f), cam.x - p.maxX);
            float dz = Math.max(Math.max(p.minZ - cam.z, 0f), cam.z - p.maxZ);
            if (dx * dx + dz * dz > md2) continue;
            if (!frustum.testAab(p.minX, p.minY, p.minZ, p.maxX, p.maxY, p.maxZ)) continue;
            if (occ != null && hidden(p, cam, occ)) {
                occluded++;
                continue;
            }
            if (p.texture != lastTex) {
                lastTex = p.texture;
                glBindTexture(GL_TEXTURE_2D, p.texture);
                sh.setInt("uHasTex", p.texture != 0 ? 1 : 0);
            }
            if (p.texture == 0) sh.setVec3("uTint", p.r, p.g, p.b);
            else sh.setVec3("uTint", 1f, 1f, 1f);
            glBindVertexArray(p.vao);
            // o plano do terreno fica exatamente em y=0, a mesma altura do piso da cabana: sem este recuo os dois brigam
            // pelo mesmo pixel (z-fighting) e a grama aparece em faixas por cima do piso
            if (p.ground) {
                glEnable(GL_POLYGON_OFFSET_FILL);
                glPolygonOffset(2f, 40f);
            }
            glDrawElements(GL_TRIANGLES, p.count, GL_UNSIGNED_INT, 0L);
            if (p.ground) glDisable(GL_POLYGON_OFFSET_FILL);
            drawn++;
            drawnTris += p.triangles;
        }
        glBindVertexArray(0);
    }

    int drawnCount() {
        return drawn;
    }

    int occludedCount() {
        return occluded;
    }

    long drawnTriangles() {
        return drawnTris;
    }

    int totalCount() {
        return parts.size();
    }

    void dispose() {
        for (Part p : parts) {
            glDeleteBuffers(p.ebo);
            glDeleteVertexArrays(p.vao);
        }
        parts.clear();
        glDeleteBuffers(vbo);
        textures.dispose();
    }
}
