package game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

/**
 * Onde o jogo grava o que muda durante o uso: saves, configurações e cache dos mapas.
 * <p>
 * Instalado (por exemplo em "C:\Program Files"), o programa não pode escrever na própria pasta; por isso tudo vai para a pasta
 * de dados do usuário: {@code %APPDATA%\The Angels Curse} no Windows, {@code ~/Library/Application Support/The Angels Curse} no
 * macOS e {@code ~/.local/share/The Angels Curse} no Linux.
 * <p>
 * Modo portátil: se existir um arquivo {@code portable.txt} ao lado do jogo (ou a propriedade {@code -Dangel.portable=true}),
 * tudo fica na pasta do jogo, como antes. Os arquivos de leitura (maps, Sounds, ui...) continuam sempre ao lado do jogo.
 */
final class DataDir {
    private static Path root;

    private DataDir() { }

    static boolean portable() {
        return Boolean.getBoolean("angel.portable") || Files.exists(Paths.get("portable.txt"));
    }

    /** Pasta raiz dos dados graváveis (criada se não existir). */
    static synchronized Path root() {
        if (root == null) {
            Path r;
            if (portable()) {
                r = Paths.get("");
            } else {
                String os = System.getProperty("os.name", "").toLowerCase();
                String home = System.getProperty("user.home", ".");
                if (os.contains("win")) {
                    String ad = System.getenv("APPDATA");
                    r = Paths.get(ad != null && !ad.isBlank() ? ad : home + "\\AppData\\Roaming").resolve("The Angels Curse");
                } else if (os.contains("mac")) {
                    r = Paths.get(home, "Library", "Application Support", "The Angels Curse");
                } else {
                    String xdg = System.getenv("XDG_DATA_HOME");
                    r = (xdg != null && !xdg.isBlank() ? Paths.get(xdg) : Paths.get(home, ".local", "share")).resolve("The Angels Curse");
                }
            }
            try {
                if (!r.toString().isEmpty()) Files.createDirectories(r);
            } catch (IOException e) {
                System.err.println("Não consegui criar a pasta de dados " + r + ": " + e + " — usando a pasta do jogo.");
                r = Paths.get("");
            }
            root = r;
            migrate();
        }
        return root;
    }

    static Path saves() {
        return root().resolve("saves");
    }

    static Path settings() {
        return root().resolve("settings.txt");
    }

    /** Pasta do cache de um mapa (no modo portátil, ao lado do .obj como antes). */
    static Path cacheDir(Path obj) {
        if (portable()) return obj.toAbsolutePath().getParent().resolve("cache");
        return root().resolve("cache");
    }

    /** Primeira execução na pasta de dados: traz os saves e as configurações que estavam na pasta do jogo (versões antigas). */
    private static void migrate() {
        if (root.toString().isEmpty()) return;
        try {
            Path oldSaves = Paths.get("saves");
            Path newSaves = root.resolve("saves");
            if (Files.isDirectory(oldSaves) && !Files.exists(newSaves)) {
                Files.createDirectories(newSaves);
                try (Stream<Path> s = Files.list(oldSaves)) {
                    for (Path p : (Iterable<Path>) s::iterator) {
                        if (Files.isRegularFile(p)) Files.copy(p, newSaves.resolve(p.getFileName().toString()), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                System.out.println("Saves antigos copiados para " + newSaves);
            }
            Path oldSet = Paths.get("settings.txt");
            if (Files.isRegularFile(oldSet) && !Files.exists(root.resolve("settings.txt"))) {
                Files.copy(oldSet, root.resolve("settings.txt"));
            }
        } catch (IOException e) {
            System.err.println("Não consegui copiar os saves antigos: " + e);
        }
    }
}
