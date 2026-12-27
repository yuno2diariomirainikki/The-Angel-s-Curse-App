package game;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Roteiro de diálogos de uma fase, lido de um arquivo de texto (UTF-8) da pasta "dialogues".
 *
 * Formato:
 *   # comentário
 *   [inicio]                      <- evento: início da fase. Outros: [pagina 1], [pagina 2]..., [fim]
 *   @imagem Amanda 1              <- imagem de fundo (nome do arquivo sem extensão); vale até a próxima @imagem
 *   Amanda: Texto da fala.        <- "Quem fala: texto"
 *   Narrador: *Texto em itálico.* <- os asteriscos são tirados; o narrador usa uma cor mais suave
 */
final class DialogueScript {

    static final class Line {
        final String speaker;
        final String text;
        final String image;   // nome da imagem (sem extensão) ou null

        Line(String speaker, String text, String image) {
            this.speaker = speaker;
            this.text = text;
            this.image = image;
            this.role = role(speaker);
        }

        /** Papel do falante, igual em qualquer idioma: amanda, sara (inclui ???), narrator, entity, mother ou other. */
        final String role;

        boolean narrator() {
            return role.equals("narrator");
        }
    }

    /** Reconhece o falante pelo nome em português, inglês, espanhol ou japonês. */
    static String role(String speaker) {
        String n = speaker.trim().toLowerCase(Locale.ROOT);
        switch (n) {
            case "amanda", "アマンダ": return "amanda";
            case "sara", "サラ", "???", "？？？": return "sara";             // "???" é a Sara, ainda sem nome
            case "narrador", "narradora", "narrator", "ナレーター", "ナレーション": return "narrator";
            case "entidade", "entity", "entidad", "エンティティ", "存在": return "entity";
            case "mãe", "mae", "mother", "madre", "mamá", "母", "お母さん": return "mother";
            default: return "other";
        }
    }

    private final Map<String, List<Line>> events = new HashMap<>();

    boolean has(String event) {
        List<Line> l = events.get(norm(event));
        return l != null && !l.isEmpty();
    }

    List<Line> get(String event) {
        return events.get(norm(event));
    }

    int eventCount() {
        return events.size();
    }

    static String norm(String s) {
        return s.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    // ------------------------------------------------------------------

    /** Procura dialogues/<id>.<idioma>.txt, depois dialogues/<id>.pt.txt e dialogues/<id>.txt. Null se não houver. */
    static DialogueScript find(Path dir, String id, String lang) {
        for (String name : new String[] {id + "." + lang + ".txt", id + ".pt.txt", id + ".txt"}) {
            Path p = dir.resolve(name);
            if (Files.isRegularFile(p)) {
                try {
                    return parse(Files.readAllLines(p, StandardCharsets.UTF_8));
                } catch (IOException | RuntimeException e) {
                    System.err.println("Não consegui ler o roteiro " + p + ": " + e);
                }
            }
        }
        return null;
    }

    static DialogueScript parse(List<String> lines) {
        DialogueScript sc = new DialogueScript();
        List<Line> cur = null;
        String image = null;
        int n = 0;
        for (String raw : lines) {
            n++;
            String t = raw.strip();
            if (n == 1 && t.startsWith("﻿")) t = t.substring(1).strip();   // BOM do Bloco de Notas
            if (t.isEmpty() || t.startsWith("#")) continue;
            if (t.startsWith("[") && t.endsWith("]")) {
                String ev = norm(t.substring(1, t.length() - 1));
                cur = sc.events.computeIfAbsent(ev, k -> new ArrayList<>());
                image = null;   // cada evento começa sem imagem até a primeira @imagem
                continue;
            }
            if (t.toLowerCase(Locale.ROOT).startsWith("@imagem") || t.toLowerCase(Locale.ROOT).startsWith("@image")) {
                image = t.substring(t.indexOf(' ') + 1).strip();
                if (t.indexOf(' ') < 0) image = null;
                continue;
            }
            int c = t.indexOf(':');
            if (c <= 0 || c > 24 || cur == null) {
                System.err.println("Roteiro, linha " + n + " ignorada (use 'Quem: texto' dentro de um [evento]): " + raw);
                continue;
            }
            String who = t.substring(0, c).strip();
            String text = t.substring(c + 1).strip();
            // asteriscos de narração (*texto*) são só marcação
            while (text.startsWith("*")) text = text.substring(1).stripLeading();
            while (text.endsWith("*")) text = text.substring(0, text.length() - 1).stripTrailing();
            if (text.isEmpty()) continue;
            cur.add(new Line(who, text, image));
        }
        return sc;
    }

    // ------------------------------------------------------------------
    // Imagens: procuradas pelo NOME (sem extensão) dentro de dialogues/ e subpastas
    // ------------------------------------------------------------------

    static Map<String, Path> indexImages(Path dir) {
        Map<String, Path> map = new HashMap<>();
        if (!Files.isDirectory(dir)) return map;
        try (Stream<Path> s = Files.walk(dir, 4)) {
            s.filter(Files::isRegularFile).forEach(p -> {
                String fn = p.getFileName().toString();
                String low = fn.toLowerCase(Locale.ROOT);
                if (low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".bmp")) {
                    String base = fn.substring(0, fn.lastIndexOf('.'));
                    map.putIfAbsent(norm(base), p);
                }
            });
        } catch (IOException | RuntimeException e) {
            // pasta ilegível: sem imagens
        }
        return map;
    }
}
