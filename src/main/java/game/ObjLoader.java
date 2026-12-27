package game;

import java.io.IOException;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Lê um .obj do Blender (Y para cima, unidades em METROS) com materiais e texturas.
 *
 * Os objetos são classificados pelo NOME que têm no Blender:
 *  - "Floor", "Chao", "Piso"    -> chão: define onde dá para andar;
 *  - "Walls", "Parede"          -> paredes: bloqueiam (a base das faces verticais vira colisão);
 *  - "Top", "Teto", "Ceiling"   -> teto: só desenhado;
 *  - qualquer outro nome        -> objeto (vaso, cadeira, estante...): vira uma caixa de colisão
 *                                  (retângulo mínimo da sua base) e é desenhado normalmente.
 *  - "Background", "Terreno", "Terrain", "Ground", "Ponte", "Bridge" -> MODO TERRENO (mapas ao ar livre com
 *    rampas e degraus): as faces que apontam para cima viram chão COM ALTURA e as faces em pé viram
 *    paredes que só bloqueiam na faixa de altura em que existem (corrimão bloqueia, pilar embaixo do deck não).
 * Se o arquivo não tiver nenhum objeto chamado Floor/Chao/Piso, usa a regra antiga:
 * faces em y=0 apontando para cima são o chão e faces verticais são paredes.
 *
 * O arquivo é lido direto da memória mapeada (sem criar milhões de Strings), então mapas
 * grandes (100 MB+) carregam em poucos segundos.
 */
public final class ObjLoader {

    public static final int CLS_FLOOR = 0, CLS_WALL = 1, CLS_CEIL = 2, CLS_PROP = 3;

    /** Triângulos de um mesmo material dentro de um mesmo pedaço (chunk) do mapa. */
    public static final class Batch {
        public int material;          // índice em MapData.materialTexture
        public int cls;               // CLS_*
        public int[] indices;         // índices em MapData.vertices
        public float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        public float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
    }

    public static final class MapData {
        /** Vértices únicos: x y z u v (5 floats). */
        public float[] vertices;
        public final List<Batch> batches = new ArrayList<>();
        /** Para cada material: caminho do arquivo de textura (null = não achou / sem textura). */
        public String[] materialTexture = new String[0];
        public String[] materialName = new String[0];
        /** Cor difusa (Kd) de cada material do .mtl; usada quando o material não tem textura. null = sem Kd. */
        public float[][] materialKd = new float[0][];
        /** Nome do arquivo .mtl citado no .obj (null se não houver). */
        public String mtlName;
        /** Texturas citadas no .mtl mas que não foram encontradas (para avisar o jogador). */
        public final Set<String> missingTextures = new java.util.TreeSet<>();
        /** Triângulos do chão no plano XZ: x1 z1 x2 z2 x3 z3. */
        public float[] floorTris = new float[0];
        /** Segmentos de colisão no plano XZ: x1 z1 x2 z2. */
        public float[] wallSegs = new float[0];
        /** Altura do topo do objeto de cada segmento (paredes: muito alto). Objetos baixos não bloqueiam a visão. */
        public float[] wallTop = new float[0];
        /** Altura de base e de topo de cada segmento de colisão (mapas planos: -1000..1000, sempre vale). */
        public float[] wallMinY = new float[0];
        public float[] wallMaxY = new float[0];
        /** Modo terreno: triângulos (x y z, 3 vértices) do chão de objetos "Stone"/"Pedra"/"Concreto"/"Tile": define o som dos passos. */
        public float[] stoneTris = new float[0];
        /** Idem para o piso de construções entráveis (cabanas, templos...): passos em concreto fora da Zona 5. */
        public float[] homeTris = new float[0];
        /** Modo terreno: triângulos do chão com altura (x y z, 3 vértices = 9 floats). floorTris continua com o 2D. */
        public float[] floorTris3 = new float[0];
        public boolean terrain;
        public int triangleCount;
        public int propCount;
        public boolean legacy;
        public float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        public float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
    }

    // cores usadas quando uma textura não é encontrada
    private static final float[][] CLS_COLOR = {
        {0.32f, 0.30f, 0.26f}, {0.50f, 0.50f, 0.52f}, {0.40f, 0.40f, 0.42f}, {0.45f, 0.38f, 0.30f}
    };

    static float[] fallbackColor(int cls) {
        return CLS_COLOR[cls];
    }

    // ------------------------------------------------------------------

    private static final class FloatList {
        float[] a = new float[256];
        int n;

        void add(float v) {
            if (n == a.length) a = Arrays.copyOf(a, n * 2);
            a[n++] = v;
        }

        float[] toArray() {
            return Arrays.copyOf(a, n);
        }
    }

    private static final class IntList {
        int[] a = new int[256];
        int n;

        void add(int v) {
            if (n == a.length) a = Arrays.copyOf(a, n * 2);
            a[n++] = v;
        }
    }

    /** Tabela hash long -> int (aberta, sem objetos) para juntar vértices iguais. */
    private static final class LongIntMap {
        long[] keys;
        int[] vals;
        int mask, size;

        LongIntMap(int cap) {
            int c = 1024;
            while (c < cap * 2) c <<= 1;
            keys = new long[c];
            vals = new int[c];
            Arrays.fill(keys, -1L);
            mask = c - 1;
        }

        private static int hash(long k) {
            k *= 0x9E3779B97F4A7C15L;
            return (int) (k ^ (k >>> 32));
        }

        /** Devolve o valor já guardado para a chave, ou -1 depois de guardar "value". */
        int getOrPut(long key, int value) {
            int i = hash(key) & mask;
            while (true) {
                long k = keys[i];
                if (k == key) return vals[i];
                if (k == -1L) {
                    keys[i] = key;
                    vals[i] = value;
                    if (++size * 2 > keys.length) grow();
                    return -1;
                }
                i = (i + 1) & mask;
            }
        }

        private void grow() {
            long[] ok = keys;
            int[] ov = vals;
            keys = new long[ok.length * 2];
            vals = new int[ok.length * 2];
            Arrays.fill(keys, -1L);
            mask = keys.length - 1;
            for (int j = 0; j < ok.length; j++) {
                if (ok[j] == -1L) continue;
                int i = hash(ok[j]) & mask;
                while (keys[i] != -1L) i = (i + 1) & mask;
                keys[i] = ok[j];
                vals[i] = ov[j];
            }
        }
    }

    private static final class ObjInfo {
        final String name;
        final int cls;
        final boolean ground;                   // modo terreno: chão com altura
        boolean home;                           // piso de construção entrável
        boolean stone;                          // chão de pedra/concreto (som dos passos)
        boolean road;                           // estrada: achata a altura para ficar rente ao chão
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        final FloatList xz = new FloatList();   // pontos da base (só para objetos)

        ObjInfo(String name, int cls) {
            this(name, cls, false);
        }

        ObjInfo(String name, int cls, boolean ground) {
            this.name = name;
            this.cls = cls;
            this.ground = ground;
        }
    }

    /** Objetos do modo terreno: o chão com altura (e a ponte, que também é caminhável). */
    /**
     * Estradas: o leito do asfalto fica em ~0,24 m e as calçadas em ~0,5 m acima do chão. A altura é achatada em torno do leito
     * (leito 0,24 -> 0,06 m; calçada 0,5 -> ~0,18 m): o asfalto fica logo acima do chão (aparece) e os degraus são pequenos.
     */
    static final float ROAD_BED_SRC = 0.24f, ROAD_BED_NEW = 0.06f, ROAD_SQUASH = 0.45f;

    private static boolean isGroundName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("background") || n.contains("terreno") || n.contains("terrain")
            || n.contains("ground") || n.contains("ponte") || n.contains("bridge")
            || n.equals("plane") || n.startsWith("plane.") || n.startsWith("plane_") || n.startsWith("plano")
            || n.startsWith("road") || n.startsWith("street") || n.startsWith("rua") || n.startsWith("estrada");
    }

    /**
     * Modo terreno: objetos que se pode ENTRAR (cabana, container, casa...). Em vez de virar uma caixa maciça,
     * a malha de verdade vira colisão: o piso por dentro é chão com altura, as paredes bloqueiam só onde existem
     * (portas e vãos ficam livres) e os degraus baixos são subidos. Para outros objetos entrarem nessa lista,
     * basta o nome deles conter uma destas palavras no Blender.
     */
    static boolean isEnterableName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("cabana") || n.contains("cabin") || n.contains("container") || n.contains("casa")
            || n.contains("house") || n.contains("galpao") || n.contains("galpão") || n.contains("shed")
            || n.contains("predio") || n.contains("prédio") || n.contains("building") || n.contains("interior");
    }

    /**
     * Montanhas e rochas do cenário (em modo terreno): só parede, nunca chão. O chão é o objeto "Plane"; a montanha
     * é um anel que o cerca, então uma caixa de colisão em volta dela fecharia o mapa inteiro, e tratá-la como
     * chão deixaria a jogadora subir nela e as páginas nascerem nas encostas.
     */
    static boolean isMountainName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("mountain") || n.contains("montain") || n.contains("montanha") || n.contains("rocha") || n.startsWith("rock");
    }

    private static int classify(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.contains("floor") || n.contains("chao") || n.contains("chão") || n.contains("piso")) return CLS_FLOOR;
        if (n.contains("wall") || n.contains("parede")) return CLS_WALL;
        if (n.startsWith("top") || n.contains("ceil") || n.contains("teto") || n.contains("roof")) return CLS_CEIL;
        return CLS_PROP;
    }

    // ------------------------------------------------------------------
    // Leitura rápida dos bytes
    // ------------------------------------------------------------------

    private static final class Scanner {
        final MappedByteBuffer b;
        final int len;
        int pos;

        Scanner(MappedByteBuffer b, int len) {
            this.b = b;
            this.len = len;
        }

        /** Fim da linha que começa em "from" (posição do \n ou \r, ou o fim do arquivo). */
        int lineEnd(int from) {
            int i = from;
            while (i < len) {
                byte c = b.get(i);
                if (c == '\n' || c == '\r') return i;
                i++;
            }
            return len;
        }

        void skipSpaces(int end) {
            while (pos < end && (b.get(pos) == ' ' || b.get(pos) == '\t')) pos++;
        }

        boolean atEnd(int end) {
            return pos >= end;
        }

        int readInt() {
            boolean neg = false;
            if (b.get(pos) == '-') {
                neg = true;
                pos++;
            } else if (b.get(pos) == '+') pos++;
            int v = 0;
            while (pos < len) {
                int c = b.get(pos);
                if (c < '0' || c > '9') break;
                v = v * 10 + (c - '0');
                pos++;
            }
            return neg ? -v : v;
        }

        float readFloat() {
            boolean neg = false;
            if (b.get(pos) == '-') {
                neg = true;
                pos++;
            } else if (b.get(pos) == '+') pos++;
            double v = 0;
            while (pos < len) {
                int c = b.get(pos);
                if (c < '0' || c > '9') break;
                v = v * 10 + (c - '0');
                pos++;
            }
            if (pos < len && b.get(pos) == '.') {
                pos++;
                double f = 0.1;
                while (pos < len) {
                    int c = b.get(pos);
                    if (c < '0' || c > '9') break;
                    v += (c - '0') * f;
                    f *= 0.1;
                    pos++;
                }
            }
            if (pos < len && (b.get(pos) == 'e' || b.get(pos) == 'E')) {
                pos++;
                int e = readInt();
                v *= Math.pow(10, e);
            }
            return (float) (neg ? -v : v);
        }

        String restOfLine(int end) {
            skipSpaces(end);
            int s = pos;
            int e = end;
            while (e > s && (b.get(e - 1) == ' ' || b.get(e - 1) == '\t')) e--;
            byte[] tmp = new byte[e - s];
            for (int i = 0; i < tmp.length; i++) tmp[i] = b.get(s + i);
            return new String(tmp, StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------

    /**
     * Lê o mapa. Usa o cache binário (pasta "cache" ao lado do .obj) quando ele está em dia; senão lê o .obj e grava o cache
     * para as próximas vezes. As texturas são sempre procuradas de novo.
     */
    /** Quem quiser acompanhar a leitura (0..1) coloca aqui; é chamado na mesma thread que chama {@link #load}. */
    public static java.util.function.DoubleConsumer progress;

    public static MapData load(Path path, float chunkSize) throws IOException {
        Path dir = path.toAbsolutePath().getParent();
        long t0 = System.nanoTime();
        MapData cached = MapCache.tryLoad(path, chunkSize);
        if (cached != null) {
            resolveTextures(dir, cached);
            System.out.printf("Mapa lido do cache em %d ms.%n", (System.nanoTime() - t0) / 1_000_000L);
            return cached;
        }
        MapData md;
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size > Integer.MAX_VALUE - 16) throw new IOException("Arquivo .obj grande demais (mais de 2 GB).");
            MappedByteBuffer buf = ch.map(FileChannel.MapMode.READ_ONLY, 0, size);
            md = parse(buf, (int) size, dir, chunkSize);
        }
        long t1 = System.nanoTime();
        MapCache.save(path, chunkSize, md);
        System.out.printf("Mapa lido do .obj em %d ms (cache gravado em %d ms; nas próximas vezes a leitura é bem mais rápida).%n",
            (t1 - t0) / 1_000_000L, (System.nanoTime() - t1) / 1_000_000L);
        return md;
    }

    /** Procura de novo as texturas do .mtl (usado quando a geometria vem do cache). */
    private static void resolveTextures(Path dir, MapData md) throws IOException {
        Map<String, String> byName = new HashMap<>();
        Map<String, float[]> kdByName = new HashMap<>();
        if (md.mtlName != null) {
            Path mtl = dir.resolve(md.mtlName);
            if (Files.exists(mtl)) {
                Map<String, Path> imageIndex = indexImages(dir);
                String cur = null;
                for (String line : Files.readAllLines(mtl, StandardCharsets.UTF_8)) {
                    String t = line.trim();
                    if (t.startsWith("newmtl")) {
                        cur = t.substring(6).trim();
                    } else if (cur != null && t.startsWith("Kd ")) {
                        float[] kd = parseKd(t);
                        if (kd != null) kdByName.put(cur, kd);
                    } else if (cur != null && t.startsWith("map_Kd")) {
                        String base = t.substring(6).trim().replace('\\', '/');
                        base = base.substring(base.lastIndexOf('/') + 1);
                        Path found = imageIndex.get(base.toLowerCase(Locale.ROOT));
                        if (found != null) byName.put(cur, found.toString());
                        else md.missingTextures.add(base);
                    }
                }
            } else {
                System.err.println("Arquivo de materiais não encontrado: " + mtl);
            }
        }
        md.materialKd = new float[md.materialName.length][];
        for (int i = 0; i < md.materialName.length; i++) {
            md.materialTexture[i] = byName.get(md.materialName[i]);
            md.materialKd[i] = kdByName.get(md.materialName[i]);
        }
    }

    /** "Kd r g b" -> {r, g, b} (null se a linha estiver mal formada). */
    private static float[] parseKd(String line) {
        String[] p = line.trim().split("\\s+");
        if (p.length < 4) return null;
        try {
            return new float[] {Float.parseFloat(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static MapData parse(MappedByteBuffer b, int len, Path dir, float chunkSize) throws IOException {
        Scanner sc = new Scanner(b, len);

        // ---- 1ª passada rápida: o arquivo tem objetos de chão? (senão usa a regra antiga) ----
        boolean hasFloorObject = false, hasGroundObject = false;
        int estV = 0, estVt = 0;
        {
            int i = 0;
            while (i < len) {
                int c0 = b.get(i);
                if (i + 1 < len) {
                    int c1 = b.get(i + 1);
                    if (c0 == 'o' && c1 == ' ') {
                        int e = sc.lineEnd(i);
                        sc.pos = i + 2;
                        String nm = sc.restOfLine(e);
                        if (isGroundName(nm)) hasGroundObject = true;
                        else if (classify(nm) == CLS_FLOOR) hasFloorObject = true;
                    } else if (c0 == 'v' && c1 == ' ') estV++;
                    else if (c0 == 'v' && c1 == 't') estVt++;
                }
                // próxima linha
                while (i < len && b.get(i) != '\n') i++;
                i++;
            }
        }
        final boolean terrain = hasGroundObject;
        final boolean legacy = !hasFloorObject && !terrain;

        // ---- materiais (arquivo .mtl) ----
        String mtlName = null;
        {
            int i = 0;
            while (i < len) {
                if (i + 6 < len && b.get(i) == 'm' && b.get(i + 1) == 't' && b.get(i + 2) == 'l' && b.get(i + 3) == 'l'
                    && b.get(i + 4) == 'i' && b.get(i + 5) == 'b') {
                    int e = sc.lineEnd(i);
                    sc.pos = i + 6;
                    mtlName = sc.restOfLine(e);
                    break;
                }
                if (b.get(i) == 'v' && i + 1 < len && b.get(i + 1) == ' ') break; // o mtllib vem antes dos vértices
                while (i < len && b.get(i) != '\n') i++;
                i++;
            }
        }
        Map<String, Integer> matIndex = new HashMap<>();
        List<String> matNames = new ArrayList<>();
        List<String> matTex = new ArrayList<>();
        List<float[]> matKd = new ArrayList<>();
        MapData md = new MapData();
        md.mtlName = mtlName;
        Map<String, Path> imageIndex = indexImages(dir);
        if (mtlName != null) {
            Path mtl = dir.resolve(mtlName);
            if (Files.exists(mtl)) {
                String cur = null;
                for (String line : Files.readAllLines(mtl, StandardCharsets.UTF_8)) {
                    String t = line.trim();
                    if (t.startsWith("newmtl")) {
                        cur = t.substring(6).trim();
                        matIndex.put(cur, matNames.size());
                        matNames.add(cur);
                        matTex.add(null);
                        matKd.add(null);
                    } else if (cur != null && t.startsWith("Kd ")) {
                        matKd.set(matNames.size() - 1, parseKd(t));
                    } else if (cur != null && t.startsWith("map_Kd")) {
                        String f = t.substring(6).trim();
                        String base = f.replace('\\', '/');
                        base = base.substring(base.lastIndexOf('/') + 1);
                        Path found = imageIndex.get(base.toLowerCase(Locale.ROOT));
                        if (found != null) matTex.set(matNames.size() - 1, found.toString());
                        else md.missingTextures.add(base);
                    }
                }
            } else {
                System.err.println("Arquivo de materiais não encontrado: " + mtl);
            }
        }
        final int noMaterial;
        matNames.add("(sem material)");
        matTex.add(null);
        matKd.add(null);
        noMaterial = matNames.size() - 1;

        // ---- 2ª passada: geometria ----
        float[] vx = new float[Math.max(estV, 16) * 3];
        float[] vt = new float[Math.max(estVt, 16) * 2];
        int nv = 0, nvt = 0;
        int[] lastObjSeen = new int[Math.max(estV, 16)];   // para não repetir pontos da base do mesmo objeto
        Arrays.fill(lastObjSeen, -1);

        LongIntMap uniq = new LongIntMap(Math.max(estV, 1024));
        FloatList verts = new FloatList();
        verts.a = new float[Math.max(estV, 256) * 5];
        int uniqueCount = 0;

        Map<Long, IntList> batchIdx = new HashMap<>();
        Map<Long, Batch> batchObj = new HashMap<>();

        List<ObjInfo> objs = new ArrayList<>();
        ObjInfo cur = new ObjInfo("(sem nome)", legacy ? CLS_WALL : CLS_PROP);
        FloatList floor3 = new FloatList();
        FloatList stone = new FloatList();
        FloatList home = new FloatList();
        FloatList wallMinY = new FloatList();
        FloatList wallMaxY = new FloatList();
        objs.add(cur);
        int curObj = 0;
        int curMat = noMaterial;

        FloatList floor = new FloatList();
        FloatList walls = new FloatList();
        FloatList wallTop = new FloatList();
        Set<Long> wallKeys = new HashSet<>();

        int[] fv = new int[64], fvt = new int[64];
        int[] fu = new int[64];
        int triCount = 0;
        long lastBk = -1;
        IntList lastIl = null;
        Batch lastBt = null;

        int i = 0;
        int nextReport = 0;
        while (i < len) {
            if (progress != null && i >= nextReport) {          // avisa a tela de carregamento (a cada ~2% do arquivo)
                progress.accept((double) i / len);
                nextReport = i + len / 50 + 1;
            }
            int end = sc.lineEnd(i);
            int next = end;
            while (next < len && (b.get(next) == '\n' || b.get(next) == '\r')) next++;
            if (end - i >= 2) {
                int c0 = b.get(i), c1 = b.get(i + 1);
                if (c0 == 'v' && c1 == ' ') {
                    sc.pos = i + 2;
                    sc.skipSpaces(end);
                    float x = sc.readFloat();
                    sc.skipSpaces(end);
                    float y = sc.readFloat();
                    sc.skipSpaces(end);
                    float z = sc.readFloat();
                    if (cur != null && cur.road) y = ROAD_BED_NEW + (y - ROAD_BED_SRC) * ROAD_SQUASH;
                    if (nv * 3 + 3 > vx.length) vx = Arrays.copyOf(vx, vx.length * 2);
                    if (nv >= lastObjSeen.length) {
                        int old = lastObjSeen.length;
                        lastObjSeen = Arrays.copyOf(lastObjSeen, old * 2);
                        Arrays.fill(lastObjSeen, old, lastObjSeen.length, -1);
                    }
                    vx[nv * 3] = x;
                    vx[nv * 3 + 1] = y;
                    vx[nv * 3 + 2] = z;
                    nv++;
                    md.minX = Math.min(md.minX, x);
                    md.maxX = Math.max(md.maxX, x);
                    md.minY = Math.min(md.minY, y);
                    md.maxY = Math.max(md.maxY, y);
                    md.minZ = Math.min(md.minZ, z);
                    md.maxZ = Math.max(md.maxZ, z);
                } else if (c0 == 'v' && c1 == 't') {
                    sc.pos = i + 3;
                    sc.skipSpaces(end);
                    float u = sc.readFloat();
                    sc.skipSpaces(end);
                    float v = sc.readFloat();
                    if (nvt * 2 + 2 > vt.length) vt = Arrays.copyOf(vt, vt.length * 2);
                    vt[nvt * 2] = u;
                    vt[nvt * 2 + 1] = v;
                    nvt++;
                } else if (c0 == 'f' && c1 == ' ') {
                    sc.pos = i + 2;
                    int n = 0;
                    while (true) {
                        sc.skipSpaces(end);
                        if (sc.atEnd(end)) break;
                        int vi = sc.readInt();
                        int ti = 0;
                        if (sc.pos < end && b.get(sc.pos) == '/') {
                            sc.pos++;
                            if (sc.pos < end && b.get(sc.pos) != '/' && b.get(sc.pos) != ' ') ti = sc.readInt();
                            if (sc.pos < end && b.get(sc.pos) == '/') { // v/vt/vn
                                sc.pos++;
                                if (sc.pos < end && b.get(sc.pos) != ' ') sc.readInt();
                            }
                        }
                        if (n == fv.length) {
                            fv = Arrays.copyOf(fv, n * 2);
                            fvt = Arrays.copyOf(fvt, n * 2);
                            fu = Arrays.copyOf(fu, n * 2);
                        }
                        fv[n] = vi < 0 ? nv + vi : vi - 1;
                        fvt[n] = ti == 0 ? -1 : (ti < 0 ? nvt + ti : ti - 1);
                        n++;
                    }
                    if (n >= 3) {
                        // unifica vértices (posição + uv)
                        for (int k = 0; k < n; k++) {
                            long key = ((long) fv[k] << 32) | (fvt[k] & 0xffffffffL);
                            int id = uniq.getOrPut(key, uniqueCount);
                            if (id < 0) {
                                id = uniqueCount++;
                                verts.add(vx[fv[k] * 3]);
                                verts.add(vx[fv[k] * 3 + 1]);
                                verts.add(vx[fv[k] * 3 + 2]);
                                if (fvt[k] >= 0) {
                                    verts.add(vt[fvt[k] * 2]);
                                    verts.add(1f - vt[fvt[k] * 2 + 1]);   // OBJ: v para cima; imagem: y para baixo
                                } else {
                                    verts.add(0f);
                                    verts.add(0f);
                                }
                            }
                            fu[k] = id;
                        }

                        // altura mínima/máxima da face e classificação
                        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                        for (int k = 0; k < n; k++) {
                            float y = vx[fv[k] * 3 + 1];
                            minY = Math.min(minY, y);
                            maxY = Math.max(maxY, y);
                        }
                        float ax = vx[fv[0] * 3], az = vx[fv[0] * 3 + 2];
                        float bx = vx[fv[1] * 3] - ax, bz = vx[fv[1] * 3 + 2] - az;
                        float cx = vx[fv[2] * 3] - ax, cz = vx[fv[2] * 3 + 2] - az;
                        float normalY = bz * cx - bx * cz;
                        boolean allLow = maxY < 0.01f && minY > -0.01f;

                        int cls = cur.cls;
                        boolean draw = true;
                        boolean groundFace = terrain && (cur.ground || cur.cls == CLS_FLOOR);
                        if (groundFace) {
                            addTerrainFace(vx, fv, n, minY, maxY, cur.name.toLowerCase().startsWith("background"), floor, floor3, walls, wallTop, wallMinY, wallMaxY, wallKeys);
                            if (cur.stone || cur.home) {
                                FloatList dst = cur.stone ? stone : home;
                                for (int k = 1; k < n - 1; k++) {
                                    int[] t3 = {fv[0], fv[k], fv[k + 1]};
                                    for (int vi : t3) {
                                        dst.add(vx[vi * 3]);
                                        dst.add(vx[vi * 3 + 1]);          // altura: telhado e corrimão não contam como piso
                                        dst.add(vx[vi * 3 + 2]);
                                    }
                                }
                            }
                        } else if (legacy) {
                            if (allLow && normalY > 0f) cls = CLS_FLOOR;
                            else if (allLow) draw = false;              // fundo das paredes, invisível
                            else cls = CLS_WALL;
                        }

                        if (!groundFace && cls == CLS_FLOOR && !allLow) cls = CLS_WALL; // objeto "Floor" com faces em pé (mapa antigo): trata como parede

                        if (groundFace) {
                            // já tratado acima (chão com altura / paredes com faixa de altura)
                        } else if (cls == CLS_FLOOR) {
                            for (int k = 1; k < n - 1; k++) {
                                floor.add(vx[fv[0] * 3]);
                                floor.add(vx[fv[0] * 3 + 2]);
                                floor.add(vx[fv[k] * 3]);
                                floor.add(vx[fv[k] * 3 + 2]);
                                floor.add(vx[fv[k + 1] * 3]);
                                floor.add(vx[fv[k + 1] * 3 + 2]);
                            }
                        } else if (cls == CLS_WALL && minY < 0.01f && maxY > 0.5f) {
                            addWallSegment(vx, fv, n, walls, wallTop, wallKeys, maxY);
                            wallMinY.add(-1000f);
                            wallMaxY.add(1000f);
                        } else if (cls == CLS_PROP) {
                            cur.minY = Math.min(cur.minY, minY);
                            cur.maxY = Math.max(cur.maxY, maxY);
                            for (int k = 0; k < n; k++) {
                                int vi2 = fv[k];
                                if (lastObjSeen[vi2] != curObj) {
                                    lastObjSeen[vi2] = curObj;
                                    cur.xz.add(vx[vi2 * 3]);
                                    cur.xz.add(vx[vi2 * 3 + 2]);
                                }
                            }
                        }

                        if (draw) {
                            for (int k = 1; k < n - 1; k++) {
                                int ia = fu[0], ib = fu[k], ic = fu[k + 1];
                                float gx = (vx[fv[0] * 3] + vx[fv[k] * 3] + vx[fv[k + 1] * 3]) / 3f;
                                float gz = (vx[fv[0] * 3 + 2] + vx[fv[k] * 3 + 2] + vx[fv[k + 1] * 3 + 2]) / 3f;
                                int cxi = (int) Math.floor(gx / chunkSize);
                                int czi = (int) Math.floor(gz / chunkSize);
                                long bk = ((long) (cxi + 20000) << 40) | ((long) (czi + 20000) << 20) | ((long) curMat << 2) | cls;
                                if (bk != lastBk || lastIl == null) {
                                    lastBk = bk;
                                    lastIl = batchIdx.get(bk);
                                    if (lastIl == null) {
                                        lastIl = new IntList();
                                        batchIdx.put(bk, lastIl);
                                        lastBt = new Batch();
                                        lastBt.material = curMat;
                                        lastBt.cls = cls;
                                        batchObj.put(bk, lastBt);
                                    } else {
                                        lastBt = batchObj.get(bk);
                                    }
                                }
                                lastIl.add(ia);
                                lastIl.add(ib);
                                lastIl.add(ic);
                                int[] corner = {fv[0], fv[k], fv[k + 1]};
                                for (int vi2 : corner) {
                                    float x = vx[vi2 * 3], y = vx[vi2 * 3 + 1], z = vx[vi2 * 3 + 2];
                                    if (x < lastBt.minX) lastBt.minX = x;
                                    if (x > lastBt.maxX) lastBt.maxX = x;
                                    if (y < lastBt.minY) lastBt.minY = y;
                                    if (y > lastBt.maxY) lastBt.maxY = y;
                                    if (z < lastBt.minZ) lastBt.minZ = z;
                                    if (z > lastBt.maxZ) lastBt.maxZ = z;
                                }
                                triCount++;
                            }
                        }
                    }
                } else if (c0 == 'o' && c1 == ' ') {
                    sc.pos = i + 2;
                    String name = sc.restOfLine(end);
                    if (terrain && isGroundName(name)) {
                        String ln = name.toLowerCase(Locale.ROOT);
                        // só afeta a cor usada quando falta textura: chão marrom, ponte cinza
                        cur = new ObjInfo(name, ln.contains("ponte") || ln.contains("bridge") ? CLS_WALL : CLS_FLOOR, true);
                        if (ln.contains("stone") || ln.contains("pedra") || ln.contains("concret") || ln.contains("tile")
                            || ln.contains("estrada") || ln.contains("road") || ln.contains("street") || ln.startsWith("rua")
                            || ln.contains("ponte") || ln.contains("bridge")) cur.stone = true;   // som de passos em concreto
                        if (ln.startsWith("estrada") || ln.startsWith("road")) cur.road = true;   // estrada: leito e calçadas altos demais, achata para ficar rente ao chão
                    } else if (terrain && isMountainName(name)) {
                        cur = new ObjInfo(name, CLS_WALL);              // só parede: segue a malha, sem piso e sem caixa
                    } else if (terrain && isEnterableName(name)) {
                        cur = new ObjInfo(name, CLS_PROP, true);        // colisão pela malha real (dá para entrar)
                        cur.home = true;
                    } else {
                        cur = new ObjInfo(name, legacy ? CLS_WALL : classify(name));
                    }
                    objs.add(cur);
                    curObj = objs.size() - 1;
                } else if (end - i > 7 && c0 == 'u' && c1 == 's' && b.get(i + 2) == 'e' && b.get(i + 3) == 'm') {
                    sc.pos = i + 6;
                    String name = sc.restOfLine(end);
                    Integer mi = matIndex.get(name);
                    curMat = mi == null ? noMaterial : mi;
                }
            }
            i = next;
        }

        // ---- objetos: caixa de colisão pelo retângulo mínimo da base ----
        int props = 0;
        for (ObjInfo o : objs) {
            if (o.cls != CLS_PROP || o.xz.n < 6) continue;
            if (!terrain && o.minY > 1.0f) continue; // suspenso no ar (lustre etc.): não bloqueia o caminho
            float[] rect = minAreaRect(o.xz.a, o.xz.n / 2);
            if (rect == null) continue;
            for (int k = 0; k < 4; k++) {
                walls.add(rect[k * 2]);
                walls.add(rect[k * 2 + 1]);
                walls.add(rect[((k + 1) % 4) * 2]);
                walls.add(rect[((k + 1) % 4) * 2 + 1]);
                if (terrain) {
                    // em terreno com desníveis: bloqueia só na faixa de altura do objeto; "altura" para a visão = tamanho dele
                    wallTop.add(o.maxY - o.minY);
                    wallMinY.add(o.minY);
                    wallMaxY.add(o.maxY);
                } else {
                    wallTop.add(o.maxY);
                    wallMinY.add(-1000f);
                    wallMaxY.add(1000f);
                }
            }
            props++;
        }

        // ---- resultado ----
        md.legacy = legacy;
        md.propCount = props;
        md.triangleCount = triCount;
        md.vertices = verts.toArray();
        md.materialName = matNames.toArray(new String[0]);
        md.materialTexture = matTex.toArray(new String[0]);
        md.materialKd = matKd.toArray(new float[0][]);
        for (Map.Entry<Long, IntList> e : batchIdx.entrySet()) {
            Batch bt = batchObj.get(e.getKey());
            IntList il = e.getValue();
            bt.indices = Arrays.copyOf(il.a, il.n);
            md.batches.add(bt);
        }
        md.floorTris = floor.toArray();
        md.floorTris3 = floor3.toArray();
        md.stoneTris = stone.toArray();
        md.homeTris = home.toArray();
        md.terrain = terrain;
        md.wallSegs = walls.toArray();
        md.wallTop = wallTop.toArray();
        md.wallMinY = wallMinY.toArray();
        md.wallMaxY = wallMaxY.toArray();
        return md;
    }

    /**
     * Modo terreno: face apontando para cima (inclinação até 60°) vira chão com altura; face em pé vira uma parede
     * que só bloqueia entre a altura mais baixa e a mais alta dela; face virada para baixo não conta.
     */
    private static void addTerrainFace(float[] vx, int[] fv, int n, float minY, float maxY, boolean twoSided,
                                       FloatList floor, FloatList floor3, FloatList walls, FloatList wallTop,
                                       FloatList wallMinY, FloatList wallMaxY, Set<Long> keys) {
        // normal (produto vetorial) da face, em 3D
        float ax = vx[fv[0] * 3], ay = vx[fv[0] * 3 + 1], az = vx[fv[0] * 3 + 2];
        float nx = 0f, ny = 0f, nz = 0f;
        for (int k = 1; k < n - 1; k++) {                       // soma das normais do leque: robusto a faces tortas
            float bx = vx[fv[k] * 3] - ax, by = vx[fv[k] * 3 + 1] - ay, bz = vx[fv[k] * 3 + 2] - az;
            float cx = vx[fv[k + 1] * 3] - ax, cy = vx[fv[k + 1] * 3 + 1] - ay, cz = vx[fv[k + 1] * 3 + 2] - az;
            nx += by * cz - bz * cy;
            ny += bz * cx - bx * cz;
            nz += bx * cy - by * cx;
        }
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-9f) return;                                // face sem área
        float cosUp = ny / len;
        if (twoSided && cosUp < -0.5f) cosUp = -cosUp;          // fundo de mapa (Background*): faces com a ordem dos vértices invertida também são chão
        if (cosUp > 0.5f) {
            for (int k = 1; k < n - 1; k++) {
                int[] t = {fv[0], fv[k], fv[k + 1]};
                for (int vi : t) {
                    floor.add(vx[vi * 3]);
                    floor.add(vx[vi * 3 + 2]);
                    floor3.add(vx[vi * 3]);
                    floor3.add(vx[vi * 3 + 1]);
                    floor3.add(vx[vi * 3 + 2]);
                }
            }
        } else if (cosUp >= -0.5f && maxY - minY > 0.05f) {
            // parede: os dois pontos mais baixos de XZ diferentes formam a base do segmento
            int p0 = -1, p1 = -1;
            for (int k = 0; k < n; k++) {
                int idx = fv[k];
                if (p0 < 0 || vx[idx * 3 + 1] < vx[p0 * 3 + 1]) p0 = idx;
            }
            for (int k = 0; k < n; k++) {
                int idx = fv[k];
                if (Math.abs(vx[idx * 3] - vx[p0 * 3]) < 1e-4f && Math.abs(vx[idx * 3 + 2] - vx[p0 * 3 + 2]) < 1e-4f) continue;
                if (p1 < 0 || vx[idx * 3 + 1] < vx[p1 * 3 + 1]) p1 = idx;
            }
            if (p1 < 0) return;
            long k1 = ((long) Math.round(vx[p0 * 3] * 1000) << 32) ^ (Math.round(vx[p0 * 3 + 2] * 1000) & 0xffffffffL);
            long k2 = ((long) Math.round(vx[p1 * 3] * 1000) << 32) ^ (Math.round(vx[p1 * 3 + 2] * 1000) & 0xffffffffL);
            long key = (Math.min(k1, k2) * 1000003L + Math.max(k1, k2)) * 31L + Math.round(minY * 20f) * 7919L + Math.round(maxY * 20f);
            if (!keys.add(key)) return;
            walls.add(vx[p0 * 3]);
            walls.add(vx[p0 * 3 + 2]);
            walls.add(vx[p1 * 3]);
            walls.add(vx[p1 * 3 + 2]);
            wallTop.add(maxY - minY);
            wallMinY.add(minY);
            wallMaxY.add(maxY);
        }
    }

    private static void addWallSegment(float[] vx, int[] fv, int n, FloatList walls, FloatList wallTop,
                                       Set<Long> keys, float top) {
        int p0 = -1, p1 = -1;
        for (int k = 0; k < n; k++) {
            int idx = fv[k];
            if (vx[idx * 3 + 1] >= 0.01f) continue;
            if (p0 < 0) {
                p0 = idx;
            } else if (p1 < 0 && (Math.abs(vx[idx * 3] - vx[p0 * 3]) > 1e-4f || Math.abs(vx[idx * 3 + 2] - vx[p0 * 3 + 2]) > 1e-4f)) {
                p1 = idx;
            }
        }
        if (p0 < 0 || p1 < 0) return;
        long k1 = ((long) Math.round(vx[p0 * 3] * 1000) << 32) ^ (Math.round(vx[p0 * 3 + 2] * 1000) & 0xffffffffL);
        long k2 = ((long) Math.round(vx[p1 * 3] * 1000) << 32) ^ (Math.round(vx[p1 * 3 + 2] * 1000) & 0xffffffffL);
        long key = Math.min(k1, k2) * 1000003L + Math.max(k1, k2);
        if (!keys.add(key)) return;
        walls.add(vx[p0 * 3]);
        walls.add(vx[p0 * 3 + 2]);
        walls.add(vx[p1 * 3]);
        walls.add(vx[p1 * 3 + 2]);
        wallTop.add(1000f);
    }

    // ------------------------------------------------------------------
    // Retângulo de área mínima (para a caixa de colisão dos objetos)
    // ------------------------------------------------------------------

    /** Devolve 4 cantos x,z (8 floats) do menor retângulo (qualquer rotação) que cobre os pontos, ou null. */
    static float[] minAreaRect(float[] xz, int count) {
        // pontos em milímetros, sem repetidos, ordenados
        long[] keys = new long[count];
        for (int i = 0; i < count; i++) {
            long xi = Math.round(xz[i * 2] * 1000.0);
            long zi = Math.round(xz[i * 2 + 1] * 1000.0) + (1L << 30);
            keys[i] = (xi << 32) | zi;
        }
        Arrays.sort(keys);
        int m = 0;
        for (int i = 0; i < count; i++) if (i == 0 || keys[i] != keys[i - 1]) keys[m++] = keys[i];
        if (m < 3) return null;
        double[] px = new double[m], pz = new double[m];
        for (int i = 0; i < m; i++) {
            px[i] = (keys[i] >> 32) / 1000.0;
            pz[i] = ((keys[i] & 0xffffffffL) - (1L << 30)) / 1000.0;
        }
        // envoltória convexa (monotone chain)
        int[] hull = new int[m * 2];
        int h = 0;
        for (int i = 0; i < m; i++) {
            while (h >= 2 && cross(px, pz, hull[h - 2], hull[h - 1], i) <= 0) h--;
            hull[h++] = i;
        }
        for (int i = m - 2, t = h + 1; i >= 0; i--) {
            while (h >= t && cross(px, pz, hull[h - 2], hull[h - 1], i) <= 0) h--;
            hull[h++] = i;
        }
        h--; // o último ponto repete o primeiro
        if (h < 3) return null;

        double bestArea = Double.MAX_VALUE;
        double[] best = null;
        for (int e = 0; e < h; e++) {
            int a = hull[e], c = hull[(e + 1) % h];
            double dx = px[c] - px[a], dz = pz[c] - pz[a];
            double l = Math.hypot(dx, dz);
            if (l < 1e-9) continue;
            dx /= l;
            dz /= l;
            double minU = Double.MAX_VALUE, maxU = -Double.MAX_VALUE, minV = Double.MAX_VALUE, maxV = -Double.MAX_VALUE;
            for (int k = 0; k < h; k++) {
                double rx = px[hull[k]] - px[a], rz = pz[hull[k]] - pz[a];
                double u = rx * dx + rz * dz;
                double v = -rx * dz + rz * dx;
                minU = Math.min(minU, u);
                maxU = Math.max(maxU, u);
                minV = Math.min(minV, v);
                maxV = Math.max(maxV, v);
            }
            double area = (maxU - minU) * (maxV - minV);
            if (area < bestArea) {
                bestArea = area;
                best = new double[] {px[a], pz[a], dx, dz, minU, maxU, minV, maxV};
            }
        }
        if (best == null || bestArea < 1e-6) return null;
        double ox = best[0], oz = best[1], dx = best[2], dz = best[3];
        double[][] uv = {{best[4], best[6]}, {best[5], best[6]}, {best[5], best[7]}, {best[4], best[7]}};
        float[] r = new float[8];
        for (int k = 0; k < 4; k++) {
            double u = uv[k][0], v = uv[k][1];
            r[k * 2] = (float) (ox + u * dx - v * dz);
            r[k * 2 + 1] = (float) (oz + u * dz + v * dx);
        }
        return r;
    }

    private static double cross(double[] px, double[] pz, int o, int a, int b) {
        return (px[a] - px[o]) * (pz[b] - pz[o]) - (pz[a] - pz[o]) * (px[b] - px[o]);
    }

    // ------------------------------------------------------------------
    // Texturas: procura pelo NOME do arquivo (o .mtl guarda o caminho do computador de quem exportou)
    // ------------------------------------------------------------------

    private static Map<String, Path> indexImages(Path dir) {
        Map<String, Path> map = new HashMap<>();
        List<Path> roots = new ArrayList<>();
        roots.add(dir);
        Path cwdMaps = java.nio.file.Paths.get("maps").toAbsolutePath();
        if (!cwdMaps.equals(dir)) roots.add(cwdMaps);
        roots.add(java.nio.file.Paths.get("textures").toAbsolutePath());
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> s = Files.walk(root, 6)) {
                s.filter(Files::isRegularFile).forEach(p -> {
                    String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".bmp")) {
                        map.putIfAbsent(n, p);
                    }
                });
            } catch (IOException | RuntimeException e) {
                // pasta ilegível: ignora
            }
        }
        return map;
    }
}
