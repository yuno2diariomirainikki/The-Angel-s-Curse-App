package game;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import javax.imageio.ImageIO;

/**
 * Um jogo salvo: guarda onde a jogadora está e o que já aconteceu na fase. Cada slot vira dois arquivos
 * na pasta "saves": slotNN.sav (texto, formato chave=valor) e slotNN.png (miniatura da tela).
 */
final class SaveGame {
    static final int SLOTS = 10;
    static final int VERSION = 1;
    static final int THUMB_W = 320, THUMB_H = 180;
    static Path dir() {
        return DataDir.saves();
    }

    int level;
    float playTime;                    // segundos jogados
    long savedAt;                      // data do save (ms desde 1970)
    float health, stamina;
    boolean flashOn = true;
    float px, pz, feetY, yaw, pitch;
    int collected, totalPages, firstPageIdx = -1;
    boolean pagesUnlocked, latePending;
    boolean hasLighter, scarecrowBurned;        // isqueiro pego / espantalho já queimado (Zona 3)
    final List<float[]> pages = new ArrayList<>();      // páginas que ainda faltam coletar
    final Set<String> seen = new LinkedHashSet<>();     // diálogos já tocados

    static Path file(int slot) {
        return dir().resolve(String.format("slot%02d.sav", slot + 1));
    }

    static Path thumbFile(int slot) {
        return dir().resolve(String.format("slot%02d.png", slot + 1));
    }

    static boolean exists(int slot) {
        return Files.isRegularFile(file(slot));
    }

    void write(int slot, BufferedImage thumb) throws IOException {
        Files.createDirectories(dir());
        Properties p = new Properties();
        p.setProperty("version", String.valueOf(VERSION));
        p.setProperty("level", String.valueOf(level));
        p.setProperty("playTime", String.valueOf(playTime));
        p.setProperty("savedAt", String.valueOf(savedAt));
        p.setProperty("health", String.valueOf(health));
        p.setProperty("stamina", String.valueOf(stamina));
        p.setProperty("flashOn", String.valueOf(flashOn));
        p.setProperty("px", String.valueOf(px));
        p.setProperty("pz", String.valueOf(pz));
        p.setProperty("feetY", String.valueOf(feetY));
        p.setProperty("yaw", String.valueOf(yaw));
        p.setProperty("pitch", String.valueOf(pitch));
        p.setProperty("collected", String.valueOf(collected));
        p.setProperty("totalPages", String.valueOf(totalPages));
        p.setProperty("firstPageIdx", String.valueOf(firstPageIdx));
        p.setProperty("pagesUnlocked", String.valueOf(pagesUnlocked));
        p.setProperty("latePending", String.valueOf(latePending));
        p.setProperty("hasLighter", String.valueOf(hasLighter));
        p.setProperty("scarecrowBurned", String.valueOf(scarecrowBurned));
        StringBuilder sb = new StringBuilder();
        for (float[] pg : pages) {
            if (sb.length() > 0) sb.append(';');
            sb.append(pg[0]).append(',').append(pg[1]);
        }
        p.setProperty("pages", sb.toString());
        p.setProperty("seen", String.join(";", seen));

        // grava num arquivo temporário e troca no fim: um save nunca fica pela metade
        Path tmp = dir().resolve("slot" + (slot + 1) + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "Slender Proto - jogo salvo");
        }
        if (thumb != null) {
            Path tmpPng = dir().resolve("slot" + (slot + 1) + ".png.tmp");
            try (OutputStream out = Files.newOutputStream(tmpPng)) {
                ImageIO.write(thumb, "png", out);
            }
            Files.move(tmpPng, thumbFile(slot), StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.deleteIfExists(thumbFile(slot));
        }
        Files.move(tmp, file(slot), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Lê um slot. Devolve null se não existe ou está corrompido. */
    static SaveGame read(int slot) {
        if (!exists(slot)) return null;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file(slot))) {
            p.load(in);
            SaveGame s = new SaveGame();
            s.level = Integer.parseInt(p.getProperty("level"));
            s.playTime = Float.parseFloat(p.getProperty("playTime", "0"));
            s.savedAt = Long.parseLong(p.getProperty("savedAt", "0"));
            s.health = Float.parseFloat(p.getProperty("health"));
            s.stamina = Float.parseFloat(p.getProperty("stamina"));
            s.flashOn = Boolean.parseBoolean(p.getProperty("flashOn", "true"));
            s.px = Float.parseFloat(p.getProperty("px"));
            s.pz = Float.parseFloat(p.getProperty("pz"));
            s.feetY = Float.parseFloat(p.getProperty("feetY", "0"));
            s.yaw = Float.parseFloat(p.getProperty("yaw"));
            s.pitch = Float.parseFloat(p.getProperty("pitch", "0"));
            s.collected = Integer.parseInt(p.getProperty("collected"));
            s.totalPages = Integer.parseInt(p.getProperty("totalPages"));
            s.firstPageIdx = Integer.parseInt(p.getProperty("firstPageIdx", "-1"));
            s.pagesUnlocked = Boolean.parseBoolean(p.getProperty("pagesUnlocked"));
            s.latePending = Boolean.parseBoolean(p.getProperty("latePending"));
            s.hasLighter = Boolean.parseBoolean(p.getProperty("hasLighter", "false"));
            s.scarecrowBurned = Boolean.parseBoolean(p.getProperty("scarecrowBurned", "false"));
            String pg = p.getProperty("pages", "");
            if (!pg.isEmpty()) {
                for (String item : pg.split(";")) {
                    String[] xy = item.split(",");
                    s.pages.add(new float[] {Float.parseFloat(xy[0]), Float.parseFloat(xy[1])});
                }
            }
            String seen = p.getProperty("seen", "");
            if (!seen.isEmpty()) for (String e : seen.split(";")) s.seen.add(e);
            if (s.level < 0 || Float.isNaN(s.px) || Float.isNaN(s.pz)) return null;
            return s;
        } catch (IOException | RuntimeException e) {
            System.err.println("Save do slot " + (slot + 1) + " ilegível: " + e);
            return null;
        }
    }

    static BufferedImage readThumb(int slot) {
        try {
            Path f = thumbFile(slot);
            if (!Files.isRegularFile(f)) return null;
            return ImageIO.read(f.toFile());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static void delete(int slot) {
        try {
            Files.deleteIfExists(file(slot));
            Files.deleteIfExists(thumbFile(slot));
        } catch (IOException e) {
            System.err.println("Não consegui apagar o slot " + (slot + 1) + ": " + e);
        }
    }

    /** Reduz uma captura de tela (RGBA, linhas de baixo para cima como no OpenGL) a uma miniatura 16:9. */
    static BufferedImage makeThumb(byte[] rgba, int w, int h) {
        BufferedImage out = new BufferedImage(THUMB_W, THUMB_H, BufferedImage.TYPE_INT_RGB);
        // recorte 16:9 centralizado
        float srcW = w, srcH = h;
        if (w * 9f > h * 16f) srcW = h * 16f / 9f;
        else srcH = w * 9f / 16f;
        float x0 = (w - srcW) / 2f, y0 = (h - srcH) / 2f;
        float bw = srcW / THUMB_W, bh = srcH / THUMB_H;
        int sx = Math.max(1, Math.min(4, Math.round(bw))), sy = Math.max(1, Math.min(4, Math.round(bh)));
        for (int ty = 0; ty < THUMB_H; ty++) {
            for (int tx = 0; tx < THUMB_W; tx++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int j = 0; j < sy; j++) {
                    for (int i = 0; i < sx; i++) {
                        int px = (int) (x0 + (tx + (i + 0.5f) / sx) * bw);
                        int pyTop = (int) (y0 + (ty + (j + 0.5f) / sy) * bh);
                        px = Math.max(0, Math.min(w - 1, px));
                        int py = Math.max(0, Math.min(h - 1, h - 1 - pyTop));     // o OpenGL entrega de baixo para cima
                        int o = (py * w + px) * 4;
                        r += rgba[o] & 0xFF;
                        g += rgba[o + 1] & 0xFF;
                        b += rgba[o + 2] & 0xFF;
                        n++;
                    }
                }
                out.setRGB(tx, ty, ((r / n) << 16) | ((g / n) << 8) | (b / n));
            }
        }
        return out;
    }

    /** "H:MM:SS" */
    static String formatTime(float seconds) {
        long s = Math.max(0L, (long) seconds);
        return String.format("%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }
}
