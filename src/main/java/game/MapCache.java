package game;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Cache binário da geometria já processada de um mapa (pasta "cache" ao lado do .obj).
 *
 * Ler e interpretar um .obj de 140 MB leva vários segundos; o cache guarda o resultado (vértices, lotes, chão, paredes)
 * e carrega em uma fração disso. Ele é refeito sozinho quando o .obj muda (tamanho ou data), quando o tamanho dos
 * pedaços muda ou quando {@link #LOADER_REV} sobe. As texturas NÃO ficam no cache: elas são procuradas de novo a
 * cada carga, então colocar uma imagem nova em maps/textures funciona sem apagar nada.
 * Se a pasta não puder ser escrita ou o arquivo estiver estragado, o jogo só volta a ler o .obj normalmente.
 */
final class MapCache {
    /** Suba este número sempre que mudar a lógica de leitura do ObjLoader (invalida os caches antigos). */
    static final int LOADER_REV = 12;

    private static final int MAGIC = 0x53504331;       // "SPC1"
    private static final int END_MARK = 0x454E4421;    // "END!"

    private MapCache() { }

    static Path cacheFile(Path obj) {
        Path abs = obj.toAbsolutePath();
        return DataDir.cacheDir(obj).resolve(abs.getFileName().toString() + ".bin");
    }

    // ------------------------------------------------------------------ leitura

    /** Geometria do cache, ou null se não houver cache válido para este .obj. */
    static ObjLoader.MapData tryLoad(Path obj, float chunkSize) {
        Path f = cacheFile(obj);
        try {
            if (!Files.isRegularFile(f)) return null;
            long objSize = Files.size(obj), objTime = Files.getLastModifiedTime(obj).toMillis();
            try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
                long size = ch.size();
                if (size < 64 || size > Integer.MAX_VALUE - 16) return null;
                MappedByteBuffer mb = ch.map(FileChannel.MapMode.READ_ONLY, 0, size);
                ByteBuffer b = mb.order(ByteOrder.LITTLE_ENDIAN);
                if (b.getInt() != MAGIC || b.getInt() != LOADER_REV) return null;
                if (b.getLong() != objSize || b.getLong() != objTime) return null;
                if (b.getFloat() != chunkSize) return null;
                if (b.getInt(b.limit() - 4) != END_MARK) return null;
                ObjLoader.MapData md = new ObjLoader.MapData();
                md.terrain = b.get() != 0;
                md.legacy = b.get() != 0;
                md.triangleCount = b.getInt();
                md.propCount = b.getInt();
                md.minX = b.getFloat();
                md.minY = b.getFloat();
                md.minZ = b.getFloat();
                md.maxX = b.getFloat();
                md.maxY = b.getFloat();
                md.maxZ = b.getFloat();
                md.mtlName = getString(b);
                int nm = b.getInt();
                md.materialName = new String[nm];
                for (int i = 0; i < nm; i++) md.materialName[i] = getString(b);
                md.materialTexture = new String[nm];                  // preenchido de novo pelo ObjLoader
                md.vertices = getFloats(b);
                md.floorTris = getFloats(b);
                md.floorTris3 = getFloats(b);
                md.wallSegs = getFloats(b);
                md.wallTop = getFloats(b);
                md.wallMinY = getFloats(b);
                md.wallMaxY = getFloats(b);
                md.stoneTris = getFloats(b);
                md.homeTris = getFloats(b);
                int nb = b.getInt();
                for (int i = 0; i < nb; i++) {
                    ObjLoader.Batch bt = new ObjLoader.Batch();
                    bt.material = b.getInt();
                    bt.cls = b.getInt();
                    bt.minX = b.getFloat();
                    bt.minY = b.getFloat();
                    bt.minZ = b.getFloat();
                    bt.maxX = b.getFloat();
                    bt.maxY = b.getFloat();
                    bt.maxZ = b.getFloat();
                    bt.indices = getInts(b);
                    md.batches.add(bt);
                }
                if (b.getInt() != END_MARK || b.position() != b.limit()) return null;     // arquivo cortado ou de outra versão
                return md;
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Cache do mapa ignorado (" + f.getFileName() + "): " + e);
            return null;
        }
    }

    // ------------------------------------------------------------------ escrita

    /** Grava o cache. Falhar aqui não atrapalha nada: o mapa já foi lido do .obj. */
    static void save(Path obj, float chunkSize, ObjLoader.MapData md) {
        Path f = cacheFile(obj);
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        try {
            Files.createDirectories(f.getParent());
            long total = 4 + 4 + 8 + 8 + 4 + 2 + 4 + 4 + 24 + str(md.mtlName) + 4;
            for (String s : md.materialName) total += str(s);
            total += floats(md.vertices) + floats(md.floorTris) + floats(md.floorTris3) + floats(md.wallSegs)
                + floats(md.wallTop) + floats(md.wallMinY) + floats(md.wallMaxY) + floats(md.stoneTris) + floats(md.homeTris) + 4;
            for (ObjLoader.Batch bt : md.batches) total += 4 + 4 + 24 + 4 + 4L * bt.indices.length;
            total += 4;
            if (total > Integer.MAX_VALUE - 16) return;
            ByteBuffer b = ByteBuffer.allocateDirect((int) total).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(MAGIC).putInt(LOADER_REV);
            b.putLong(Files.size(obj)).putLong(Files.getLastModifiedTime(obj).toMillis());
            b.putFloat(chunkSize);
            b.put((byte) (md.terrain ? 1 : 0)).put((byte) (md.legacy ? 1 : 0));
            b.putInt(md.triangleCount).putInt(md.propCount);
            b.putFloat(md.minX).putFloat(md.minY).putFloat(md.minZ).putFloat(md.maxX).putFloat(md.maxY).putFloat(md.maxZ);
            putString(b, md.mtlName);
            b.putInt(md.materialName.length);
            for (String s : md.materialName) putString(b, s);
            putFloats(b, md.vertices);
            putFloats(b, md.floorTris);
            putFloats(b, md.floorTris3);
            putFloats(b, md.wallSegs);
            putFloats(b, md.wallTop);
            putFloats(b, md.wallMinY);
            putFloats(b, md.wallMaxY);
            putFloats(b, md.stoneTris);
            putFloats(b, md.homeTris);
            b.putInt(md.batches.size());
            for (ObjLoader.Batch bt : md.batches) {
                b.putInt(bt.material).putInt(bt.cls);
                b.putFloat(bt.minX).putFloat(bt.minY).putFloat(bt.minZ).putFloat(bt.maxX).putFloat(bt.maxY).putFloat(bt.maxZ);
                b.putInt(bt.indices.length);
                IntBuffer ib = b.asIntBuffer();
                ib.put(bt.indices);
                b.position(b.position() + 4 * bt.indices.length);
            }
            b.putInt(END_MARK);
            b.flip();
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
                while (b.hasRemaining()) ch.write(b);
            }
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Não consegui gravar o cache do mapa (" + f + "): " + e);
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) { }
        }
    }

    // ------------------------------------------------------------------ utilitários

    private static long str(String s) {
        return 4 + (s == null ? 0 : s.getBytes(StandardCharsets.UTF_8).length);
    }

    private static long floats(float[] a) {
        return 4L + 4L * a.length;
    }

    private static void putString(ByteBuffer b, String s) {
        if (s == null) {
            b.putInt(-1);
            return;
        }
        byte[] d = s.getBytes(StandardCharsets.UTF_8);
        b.putInt(d.length);
        b.put(d);
    }

    private static String getString(ByteBuffer b) {
        int n = b.getInt();
        if (n < 0) return null;
        byte[] d = new byte[n];
        b.get(d);
        return new String(d, StandardCharsets.UTF_8);
    }

    private static void putFloats(ByteBuffer b, float[] a) {
        b.putInt(a.length);
        FloatBuffer fb = b.asFloatBuffer();
        fb.put(a);
        b.position(b.position() + 4 * a.length);
    }

    private static float[] getFloats(ByteBuffer b) {
        int n = b.getInt();
        float[] a = new float[n];
        b.asFloatBuffer().get(a);
        b.position(b.position() + 4 * n);
        return a;
    }

    private static int[] getInts(ByteBuffer b) {
        int n = b.getInt();
        int[] a = new int[n];
        b.asIntBuffer().get(a);
        b.position(b.position() + 4 * n);
        return a;
    }
}
