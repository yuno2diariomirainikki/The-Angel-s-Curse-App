package game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * O Selo (totem): modelo estático lido de models/Toten.obj. É centrado em X/Z, com a base em y=0 e altura 1.
 * Desenhado com o shader do mapa (posição + uv, textura de cor).
 */
final class SealModel {
    final Mesh mesh;

    private SealModel(Mesh mesh) {
        this.mesh = mesh;
    }

    static SealModel load(Path obj) throws IOException {
        List<float[]> v = new ArrayList<>();
        List<float[]> vt = new ArrayList<>();
        List<int[]> tri = new ArrayList<>();           // 3 pares (v, vt) por triângulo
        for (String line : Files.readAllLines(obj)) {
            if (line.startsWith("v ")) {
                String[] p = line.trim().split("\\s+");
                v.add(new float[] {Float.parseFloat(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3])});
            } else if (line.startsWith("vt ")) {
                String[] p = line.trim().split("\\s+");
                vt.add(new float[] {Float.parseFloat(p[1]), Float.parseFloat(p[2])});
            } else if (line.startsWith("f ")) {
                String[] p = line.trim().split("\\s+");
                int n = p.length - 1;
                int[] vi = new int[n], ti = new int[n];
                for (int i = 0; i < n; i++) {
                    String[] c = p[i + 1].split("/");
                    int a = Integer.parseInt(c[0]);
                    vi[i] = a > 0 ? a - 1 : v.size() + a;
                    if (c.length > 1 && !c[1].isEmpty()) {
                        int b = Integer.parseInt(c[1]);
                        ti[i] = b > 0 ? b - 1 : vt.size() + b;
                    } else {
                        ti[i] = -1;
                    }
                }
                for (int i = 1; i < n - 1; i++) tri.add(new int[] {vi[0], ti[0], vi[i], ti[i], vi[i + 1], ti[i + 1]});
            }
        }
        if (v.isEmpty() || tri.isEmpty()) throw new IOException("Modelo vazio: " + obj);
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (float[] p : v) {
            minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]);
            minY = Math.min(minY, p[1]); maxY = Math.max(maxY, p[1]);
            minZ = Math.min(minZ, p[2]); maxZ = Math.max(maxZ, p[2]);
        }
        float h = Math.max(1e-4f, maxY - minY), cx = (minX + maxX) / 2f, cz = (minZ + maxZ) / 2f;
        float[] data = new float[tri.size() * 3 * 5];
        int o = 0;
        for (int[] t : tri) {
            for (int k = 0; k < 3; k++) {
                float[] p = v.get(t[k * 2]);
                data[o++] = (p[0] - cx) / h;
                data[o++] = (p[1] - minY) / h;
                data[o++] = (p[2] - cz) / h;
                int ti = t[k * 2 + 1];
                data[o++] = ti >= 0 ? vt.get(ti)[0] : 0f;
                data[o++] = ti >= 0 ? vt.get(ti)[1] : 0f;
            }
        }
        return new SealModel(new Mesh(data));
    }
}
