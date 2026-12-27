package game;

/**
 * Grade uniforme no plano XZ para achar rápido só os itens (triângulos do chão,
 * segmentos de parede) que estão perto de um ponto. Mantém a colisão rápida
 * mesmo quando o mapa crescer.
 */
final class SpatialGrid {
    private static final int[] EMPTY = new int[0];

    private final float minX, minZ, cell;
    private final int nx, nz;
    private final int[][] cells;
    private final int[] stamp;
    private int curStamp = 0;
    private final int count;

    /** bboxes: minX, minZ, maxX, maxZ para cada item. */
    SpatialGrid(float[] bboxes, float cell) {
        this.cell = cell;
        count = bboxes.length / 4;
        float mnx = Float.MAX_VALUE, mnz = Float.MAX_VALUE, mxx = -Float.MAX_VALUE, mxz = -Float.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            mnx = Math.min(mnx, bboxes[i * 4]);
            mnz = Math.min(mnz, bboxes[i * 4 + 1]);
            mxx = Math.max(mxx, bboxes[i * 4 + 2]);
            mxz = Math.max(mxz, bboxes[i * 4 + 3]);
        }
        if (count == 0) {
            mnx = mnz = 0;
            mxx = mxz = 1;
        }
        minX = mnx;
        minZ = mnz;
        nx = (int) Math.floor((mxx - mnx) / cell) + 1;
        nz = (int) Math.floor((mxz - mnz) / cell) + 1;

        int[] counts = new int[nx * nz];
        for (int i = 0; i < count; i++) {
            int x0 = cx(bboxes[i * 4]), z0 = cz(bboxes[i * 4 + 1]);
            int x1 = cx(bboxes[i * 4 + 2]), z1 = cz(bboxes[i * 4 + 3]);
            for (int zz = z0; zz <= z1; zz++) {
                for (int xx = x0; xx <= x1; xx++) counts[zz * nx + xx]++;
            }
        }
        cells = new int[nx * nz][];
        for (int i = 0; i < cells.length; i++) cells[i] = counts[i] == 0 ? EMPTY : new int[counts[i]];
        int[] fill = new int[nx * nz];
        for (int i = 0; i < count; i++) {
            int x0 = cx(bboxes[i * 4]), z0 = cz(bboxes[i * 4 + 1]);
            int x1 = cx(bboxes[i * 4 + 2]), z1 = cz(bboxes[i * 4 + 3]);
            for (int zz = z0; zz <= z1; zz++) {
                for (int xx = x0; xx <= x1; xx++) {
                    int c = zz * nx + xx;
                    cells[c][fill[c]++] = i;
                }
            }
        }
        stamp = new int[Math.max(count, 1)];
    }

    private int cx(float x) {
        int i = (int) Math.floor((x - minX) / cell);
        return Math.max(0, Math.min(nx - 1, i));
    }

    private int cz(float z) {
        int i = (int) Math.floor((z - minZ) / cell);
        return Math.max(0, Math.min(nz - 1, i));
    }

    /** Itens da célula que contém o ponto (vazio se fora da grade). */
    int[] at(float x, float z) {
        if (x < minX || z < minZ) return EMPTY;
        int ix = (int) Math.floor((x - minX) / cell);
        int iz = (int) Math.floor((z - minZ) / cell);
        if (ix >= nx || iz >= nz) return EMPTY;
        return cells[iz * nx + ix];
    }

    /** Preenche out com os itens (sem repetição) que podem tocar a caixa; retorna a quantidade. */
    int query(float x0, float z0, float x1, float z1, int[] out) {
        curStamp++;
        int n = 0;
        int ix0 = cx(x0), ix1 = cx(x1), iz0 = cz(z0), iz1 = cz(z1);
        for (int zz = iz0; zz <= iz1; zz++) {
            for (int xx = ix0; xx <= ix1; xx++) {
                for (int item : cells[zz * nx + xx]) {
                    if (stamp[item] != curStamp) {
                        stamp[item] = curStamp;
                        out[n++] = item;
                    }
                }
            }
        }
        return n;
    }

    int itemCount() {
        return count;
    }
}
