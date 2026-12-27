package game;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;

public final class Game {

    // ------------------------------------------------------------------
    // FASES: para adicionar mais, é só colocar o .obj em "maps/" e uma linha aqui.
    // ------------------------------------------------------------------
    static final class Level {
        final String name, path, dialogue;   // dialogue = nome do roteiro em dialogues/ (ex.: "zone1")
        final int pages;
        final float encX, encZ;              // onde a Sara encontra a jogadora (NaN = sem lugar marcado)
        boolean monsterFromStart;            // a Sara já pode aparecer sem nenhuma página coletada (fases difíceis)
        boolean night;                       // céu noturno com estrelas e névoa mais escura
        float pageX = Float.NaN, pageZ = Float.NaN;       // uma das páginas iniciais fica neste ponto (ou no ponto livre mais perto)
        float lateX = Float.NaN, lateZ = Float.NaN;   // ponto fixo da última página (opcional, com lastPageLate)
        boolean lastPageLate;                // a última página só surge depois de coletar as outras, em campo aberto e plano
        boolean finalScene;                  // ao coletar a última página a Sara surge à frente da jogadora e o diálogo final toca
        float lighterX = Float.NaN, lighterZ = Float.NaN;       // onde está o isqueiro (NaN = a fase não tem)
        float scarecrowX = Float.NaN, scarecrowZ = Float.NaN;   // espantalho que guarda a última página (NaN = não tem)
        final List<float[]> avoidPages = new ArrayList<>();   // retângulos (x0, z0, x1, z1) onde NÃO se sorteiam páginas
        float[] lockPoly;                    // polígono (x,z,x,z...) onde só se anda no chão elevado (>= lockMinY)
        float lockMinY;
        float[] lockExcept;                  // retângulo (x0,z0,x1,z1) dentro do polígono onde o bloqueio não vale (escada)
        final List<float[]> solids = new ArrayList<>();   // caixas sólidas extras: 4 cantos (x,z) + altura
        final List<float[]> carves = new ArrayList<>();   // retângulos (x0, z0, x1, z1) onde a colisão das paredes é ignorada

        Level(String name, String path, int pages, String dialogue) {
            this(name, path, pages, dialogue, Float.NaN, Float.NaN);
        }

        Level(String name, String path, int pages, String dialogue, float encX, float encZ) {
            this.name = name;
            this.path = path;
            this.pages = pages;
            this.dialogue = dialogue;
            this.encX = encX;
            this.encZ = encZ;
        }

        boolean hasEncounter() {
            return !Float.isNaN(encX) && !Float.isNaN(encZ);
        }

        /** A Sara aparece desde o começo da fase (e as páginas já ficam todas visíveis). */
        Level hard() {
            monsterFromStart = true;
            return this;
        }

        /** Garante uma caixa de colisão (quadrilátero x1,z1..x4,z4, altura h) mesmo que o mapa não a gere sozinho. */
        Level solid(float x1, float z1, float x2, float z2, float x3, float z3, float x4, float z4, float h) {
            solids.add(new float[] {x1, z1, x2, z2, x3, z3, x4, z4, h});
            return this;
        }

        /**
         * Remove a colisão das paredes dentro de um retângulo do mapa (coordenadas x, z do Blender). Serve para
         * liberar passagem em detalhes do modelo que travam o caminho, como uma folha de porta aberta.
         */
        Level carve(float x0, float z0, float x1, float z1) {
            carves.add(new float[] {Math.min(x0, x1), Math.min(z0, z1), Math.max(x0, x1), Math.max(z0, z1)});
            return this;
        }

        /** Fixa uma das páginas iniciais neste ponto do mapa (usa o ponto livre mais perto dele). */
        Level pageAt(float x, float z) {
            pageX = x;
            pageZ = z;
            return this;
        }

        /** A última página só aparece depois de coletar as outras, num lugar plano e aberto fora das áreas evitadas. */
        Level lastPageLate() {
            lastPageLate = true;
            return this;
        }

        /** A última página surge depois das outras exatamente neste ponto (ou no chão livre mais perto dele). */
        Level lastPageAt(float x, float z) {
            lastPageLate = true;
            lateX = x;
            lateZ = z;
            return this;
        }

        /** Depois da última página, a Sara surge à frente da jogadora e o diálogo [fim] começa (como na cena da 1ª página). */
        Level finalScene() {
            finalScene = true;
            return this;
        }

        /** Páginas sorteadas nunca caem neste retângulo (ex.: o interior da cabana, que tem a sua página fixa). */
        Level avoidPages(float x0, float z0, float x1, float z1) {
            avoidPages.add(new float[] {Math.min(x0, x1), Math.min(z0, z1), Math.max(x0, x1), Math.max(z0, z1)});
            return this;
        }

        /** Dentro do polígono só se anda onde o chão está a lockMinY ou mais (o resto vira "sem chão"). */
        Level lockLow(float minY, float... polyXZ) {
            lockMinY = minY;
            lockPoly = polyXZ;
            return this;
        }

        /** Retângulo onde o bloqueio de lockLow não vale (o pé da escada). */
        Level lockExcept(float x0, float z0, float x1, float z1) {
            lockExcept = new float[] {Math.min(x0, x1), Math.min(z0, z1), Math.max(x0, x1), Math.max(z0, z1)};
            return this;
        }

        /** Um isqueiro no chão neste ponto (ou no ponto livre mais perto): dá o fogo (tecla C). */
        Level lighterAt(float x, float z) {
            lighterX = x;
            lighterZ = z;
            return this;
        }

        /** A última página fica dentro do espantalho em (x, z): só sai se ele for queimado com o isqueiro. */
        Level scarecrow(float x, float z) {
            scarecrowX = x;
            scarecrowZ = z;
            return this;
        }

        boolean hasScarecrow() {
            return !Float.isNaN(scarecrowX) && !Float.isNaN(scarecrowZ);
        }

        /** Céu noturno: estrelas que acendem e apagam, e névoa/fundo mais escuros. */
        Level night() {
            night = true;
            return this;
        }
    }

    static final Level[] LEVELS = {
        // (36, 6) = meio do corredor comprido da direita: a 1ª página fica ali e é lá que a Sara aparece
        new Level("Zona 1", "maps/Zone 1.obj", 5, "zone1", 36f, 6f),
        // mapa ao ar livre com rampas e uma ponte (modo terreno, detectado pelo objeto "Background"); sem ponto de encontro fixo
        // a partir da fase 2 a Sara já pode aparecer sem nenhuma página (a fase 1 é um tutorial mais fácil)
        // 5 páginas: 1 no meio da cabana + 3 sorteadas fora dela; a 5ª só surge depois, em campo aberto e plano, e então a
        // Sara aparece à frente da jogadora para o diálogo final
        new Level("Zona 2", "maps/Zone 2.obj", 5, "zone2").hard().night()
            .carve(-18.70f, -58.20f, -18.15f, -57.00f)       // folha da porta da cabana (fica no meio do vão)
            .pageAt(-21.2f, -58.0f).avoidPages(-26.6f, -63.0f, -15.7f, -53.0f)   // a cabana ocupa x -26,3..-16,0 e z -62,7..-53,2
            .lastPageLate().finalScene(),
        // rua ao ar livre (modo terreno: o chão é o objeto "Plane"); a Sara já pode aparecer desde o começo
        new Level("Zona 3", "maps/Zone 3.obj", 5, "zone3").hard().night()
            .carve(62.3f, -60.0f, 63.7f, -57.1f).carve(62.2f, -61.5f, 63.4f, -59.2f).carve(63.0f, -61.6f, 64.8f, -59.4f)
            .carve(61.2f, -59.0f, 64.4f, -55.9f)             // escada da varanda: corrimões e postes liberados para entrar sem travar
            // dentro da cabana só se anda na varanda e na salinha do isqueiro (chão elevado, y >= 3,5); o salão (chão y 3,0) é inacessível
            .lockLow(3.5f, 58.11f, -59.92f, 59.38f, -64.44f, 62.4f, -68.28f, 65.53f, -67.06f, 68.87f, -65.06f, 70.77f, -63.36f,
                70.33f, -61.51f, 69.39f, -58.78f, 69.12f, -58.11f, 65.43f, -56.12f, 64.12f, -56.07f, 63.12f, -56.24f,
                61.92f, -56.9f, 60.68f, -57.62f, 59.8f, -58.37f)
            .lockExcept(59.8f, -59.0f, 64.6f, -55.0f)
            .lighterAt(64.3f, -60.9f)                         // na salinha logo depois da porta
            .scarecrow(137.8f, -85.9f),                       // a 5ª página está dentro do espantalho
        // estradas e túneis ao ar livre (modo terreno: chão = "Plane" + "Estrada", rebaixada); noite fria
        new Level("Zona 4", "maps/Zone 4.obj", 5, "zone4").hard().night()
            .solid(97.34f, -121.98f, 99.24f, -123.09f, 101.79f, -118.75f, 99.89f, -117.63f, 1.8f),   // Picape (único veículo)
        // cemitério: tumbas, lápides, cercas, árvores e templo (mapa grande, modo terreno)
        new Level("Zona 5", "maps/Zone 5.obj", 5, "zone5").hard().night().lastPageAt(23.0f, -24.7f),
    };

    // modo terreno (mapas ao ar livre com rampas e degraus)
    static final float WALL_STEP_UP = 0.8f;   // maior degrau subido a pé; uma parede só bloqueia se passa dessa altura acima dos pés...
    static final float BODY_HEIGHT = 1.8f;    // ...e começa abaixo da cabeça
    static final float TERR_CELL = 0.25f;     // grade usada para achar o chão alcançável a pé
    static final float TERR_STEP = 0.30f;     // maior degrau subido entre células vizinhas
    static final float TERR_DROP = 0.20f;     // maior queda entre células vizinhas

    // isqueiro e fogo (Zona 3)
    static final float FIRE_RANGE = 6.5f;             // alcance para acender o fogo no chão (m)
    static final float FIRE_COOLDOWN = 25f;           // recarga da habilidade (s)
    static final float FIRE_LIFE = 14f;               // quanto tempo o fogo dura sozinho (s)
    static final float FIRE_LIGHT_RADIUS = 11f;       // alcance da luz do fogo (m)
    static final float SARA_FIRE_SIGHT = 12f;         // a essa distância ela vê o fogo e vai apagá-lo (m)
    static final float SARA_SNUFF_TIME = 4.0f;        // quanto tempo ela passa batendo no fogo (s)
    static final float SARA_FIRE_REACH = 1.7f;        // a que distância do fogo ela para para bater nele (m)
    static final float SCARECROW_BURN_TIME = 4.0f;    // tempo de fogo contínuo para o espantalho soltar a página (s)
    static final float SCARECROW_HIT_R = 1.0f;        // o espantalho conta como alvo a essa distância horizontal (m)

    // ------------------------------------------------------------------
    // AJUSTES (as unidades são METROS: as paredes do mapa têm 4 m de altura)
    // ------------------------------------------------------------------
    static final float SPAWN_X = 0f;          // início do jogador em todas as fases: a origem do mapa
    static final float SPAWN_Z = 0f;
    static final float EYE_HEIGHT = 1.6f;     // altura dos olhos (m)
    static final float RADIUS = 0.35f;        // raio de colisão do jogador (m)
    static final float WALK = 3.8f;           // velocidade andando (m/s)
    static final float SPRINT = 6.5f;         // velocidade correndo (X ou toque duplo)
    static final float MOUSE_SENS = 0.0022f;
    static final float FOV = 70f;
    static final float FLASH_RANGE = 22f;     // alcance da lanterna (m)
    static final float FLASH_INNER_DEG = 11f; // cone interno
    static final float FLASH_OUTER_DEG = 25f; // cone externo
    static final float PICKUP_DIST = 2.0f;    // distância para interagir (Z)

    // névoa (estilo Silent Hill): tudo além de FOG_END some e nem é desenhado
    static final float FOG_START = 5f;
    static final float FOG_END = 20f;
    static final float FAR_PLANE = FOG_END + 8f;
    static final float DRAW_DIST = FOG_END + 4f;     // distância máxima de desenho
    static final float CHUNK_SIZE = 6f;                // tamanho dos pedaços do mapa
    static final float[] FOG_COLOR = {0.026f, 0.030f, 0.038f}; // cor da névoa (linear)
    static final float[] NIGHT_FOG_COLOR = {0.004f, 0.006f, 0.014f}; // fases noturnas (com estrelas): céu quase preto azulado

    // correr com toque duplo nas setas
    static final float DIALOGUE_CPS = 45f;             // letras por segundo na digitação do diálogo
    static final float DIALOGUE_SLIDE = 0.65f;          // duração da imagem entrando da esquerda (s)
    static final float DIALOGUE_EXIT = 0.55f;           // duração da saída: a imagem desliza para a direita e some (s)
    static final float DIALOGUE_LOCK = 0.25f;          // logo ao abrir, ignora o botão por um instante (evita pular sem querer)
    static final float APPEAR_TIME = 1.4f;             // a Sara se forma da fumaça em tanto tempo (s)
    static final float VANISH_TIME = 1.2f;             // ...e se desfaz em fumaça em tanto tempo
    static final float FX_SMOKE_RATE = 30f;            // partículas de fumaça por segundo durante o efeito
    static final float FX_FLY_RATE = 12f;              // borboletas negras por segundo
    static final float ENCOUNTER_MIN_DIST = 2.5f;      // a Sara surge à frente da jogadora, a no mínimo/máximo esta distância (m)
    static final float ENCOUNTER_MAX_DIST = 7.0f;
    static final float ENCOUNTER_WAIT = 8f;            // espera a jogadora olhar ao longo da sala; depois disso surge de qualquer jeito
    static final float ENCOUNTER_SEEN_TIME = 1.6f;     // ela fica parada à vista por esse tempo antes do diálogo
    static final float INTRO_SLOW_TIME = 6f;           // depois do diálogo ela anda devagar por esse tempo (dá para correr)
    static final float INTRO_NO_ATTACK = 2.5f;         // ...e não ataca nos primeiros segundos
    static final float INTRO_SEEN_TIME = 2.5f;         // a Sara precisa ser vista por tanto tempo antes do diálogo da 1ª página
    static final float DOUBLE_TAP_TIME = 0.28f;        // segundos entre os dois toques

    // colisão
    static final float WALL_MARGIN = 0.35f;            // distância mínima das paredes
    static final float FLOOR_TOL = 0.02f;              // fresta máxima tolerada entre pedaços do chão
    static final float TERRAIN_FLOOR_TOL = 0.06f;      // idem no modo terreno (tábuas da ponte têm frestas de 4 a 8 cm)
    static final float MAX_MOVE_STEP = 0.1f;           // o movimento é dividido em passos de no máximo isso (não atravessa nada)
    static final float GRID_CELL = 2f;                 // tamanho das células das grades de colisão
    static final float OCCLUDER_MIN_HEIGHT = 3.5f;     // só paredes assim (ou mais) altas escondem pedaços do mapa no desenho
    static final float LOS_MIN_HEIGHT = 1.3f;          // objetos mais baixos que isso não bloqueiam a visão

    // vida: 10 pontos
    static final float MAX_HEALTH = 10f;
    static final int DAMAGE_MIN = 3;                   // cada golpe do monstro tira de 3 a 5 pontos (de 10)
    static final int DAMAGE_MAX = 5;
    static final float HIT_COOLDOWN = 2.0f;            // pausa mínima entre dois ataques
    static final float HEALTH_REGEN_TIME = 5f;         // parado: recupera 1 ponto a cada 5 s
    static final float LOW_HEALTH = 3f;                // com isso ou menos, as bordas da tela piscam em vermelho

    // ---- monstro ------------------------------------------------------
    static final float MONSTER_HEIGHT = 2.6f;          // altura do modelo (m); o jogador tem ~1,75
    static final float MONSTER_RADIUS = 0.3f;          // raio de colisão do monstro
    static final float MONSTER_BASE_SPEED = 2.6f;      // velocidade ao perseguir (o jogador anda a 3,8)
    static final float MONSTER_SPEED_PER_PAGE = 0.35f; // fica mais rápido a cada página coletada
    static final float MONSTER_MAX_SPEED = 4.9f;       // sempre menor que SPRINT: correndo você escapa
    static final int MONSTER_MIN_PAGES = 1;            // o monstro só aparece depois de coletar esta quantidade de páginas
    static final float SPAWN_MAX_PATH = 30f;          // caminho máximo até o jogador ao surgir
    static final float DESPAWN_GRACE = 8f;             // logo depois de aparecer ele não some (dá tempo de contornar paredes)
    static final float DESPAWN_DIST = 17f;             // além disso ele está na névoa e some
    static final float RESPAWN_MIN = 30f;              // reaparece depois de 30 s...
    static final float RESPAWN_MAX = 90f;              // ...até 1 min 30 s
    static final float FIRST_APPEAR_MIN = 8f;          // primeira aparição depois de começar a fase
    static final float FIRST_APPEAR_MAX = 16f;
    static final float SPAWN_MIN_DIST = 9f;           // onde ele pode surgir (distância do jogador)
    static final float SPAWN_MAX_DIST = 15f;
    static final float ATTACK_RANGE = 1.9f;              // a essa distância ela começa o ataque
    static final float ATTACK_REACH = 2.6f;              // o golpe só acerta se você ainda estiver dentro disso
    static final float ATTACK_HIT_PHASE = 0.42f;       // ponto da animação (0~1) em que o golpe acerta
    static final float ATTACK_FALLBACK_TIME = 1.0f;    // duração do ataque se não houver modelo
    static final float MONSTER_SLOW_TIME = 10f;        // depois de acertar, fica lenta por 10 s...
    static final float MONSTER_SLOW_FACTOR = 0.25f;    // ...a 25% da velocidade
    static final boolean FREEZE_WHEN_SEEN = false;     // true = só anda quando você não está olhando
    // velocidade (unidades/s) em que cada animação "casa" com o passo do modelo
    static final float WALK_CLIP_SPEED = 0.77f * MONSTER_HEIGHT;
    static final float RUN_CLIP_SPEED = 2.36f * MONSTER_HEIGHT;
    static final float NAV_CELL = 0.25f;               // tamanho das células da navegação
    static final float NAV_CLEAR = 0.2f;               // folga mínima das paredes no caminho do monstro
    static final float RUN_ANIM_SPEED = 1.3f * MONSTER_HEIGHT; // acima disso usa a animação de correr

    // estamina
    static final float MAX_STAMINA = 100f;
    static final float STAMINA_DRAIN = 20f;       // por segundo correndo
    static final float STAMINA_REGEN_WALK = 6f;   // por segundo andando (devagar)
    static final float STAMINA_REGEN_IDLE = 22f;  // por segundo parado (rápido)
    static final float EXHAUST_RECOVER = 20f;     // após zerar, só corre de novo com esse valor

    enum State { PLAYING, DEAD, WON, DIALOGUE, CREDITS }

    enum Lang {
        PT("pt", "Português (BR)"), EN("en", "English (US)"), ES("es", "Español"), JA("ja", "日本語");

        final String code, label;

        Lang(String code, String label) {
            this.code = code;
            this.label = label;
        }
    }

    // ------------------------------------------------------------------
    // TEXTOS (PT-BR / EN-US)
    // ------------------------------------------------------------------
    private static final Map<String, String[]> I18N = new HashMap<>();

    private static void tr(String key, String pt, String en) {
        I18N.put(key, new String[] {pt, en, en, en});          // espanhol e japonês entram em tl(); sem tradução, cai no inglês
    }

    /** Espanhol e japonês de um texto já cadastrado com tr(). */
    private static void tl(String key, String es, String ja) {
        String[] v = I18N.get(key);
        if (v == null) throw new IllegalStateException("tl sem tr: " + key);
        v[2] = es;
        v[3] = ja;
    }

    static {
        tr("play", "Jogar", "Play");
        tr("continue", "Continuar", "Resume");
        tr("language", "Idioma", "Language");
        tr("quit", "Sair", "Quit");
        tr("back", "Voltar", "Back");
        tr("pages", "Selos", "Seals");
        tr("flashlight", "Lanterna", "Flashlight");
        tr("on", "LIGADA", "ON");
        tr("off", "DESLIGADA", "OFF");
        tr("pressz", "Pressione Z", "Press Z");
        tr("collect", "Destruir Selo", "Destroy Seal");
        tr("takelighter", "Pegar isqueiro", "Take lighter");
        tr("firewait", "O isqueiro esfria... %d s", "The lighter is cooling down... %d s");
        tr("firenotarget", "Olhe para o chão, bem perto de você, para acender o fogo", "Look at the ground close to you to start a fire");
        tr("scarecrowthought", "(Tem um Selo preso dentro dele, preciso achar alguma forma de danificar essa coisa.)", "(There is a Seal trapped inside it, I need to find some way to damage this thing.)");
        tr("examine", "para interagir", "to interact");
        tr("radar", "SINAL", "SIGNAL");
        tr("cr_script", "Roteiro", "Script");
        tr("cr_art", "Arte", "Art");
        tr("cr_music", "Música", "Music");
        tr("cr_sfx", "Efeitos sonoros", "Sound effects");
        tr("cr_3d", "3D", "3D");
        tr("cr_debug", "Debug e Revisão", "Debug and Review");
        tr("dead_sub", "A escuridão levou você.", "The darkness took you.");
        tr("dead_retry", "reiniciar a fase", "restart the level");
        tr("cr_thanks", "Agradecimentos especiais", "Special thanks");
        tr("cr_you", "Você", "You");
        tr("cr_made", "Feito com amor por Blue Multiverse", "Made with love by Blue Multiverse");
        tr("cr_skip", "Esc: pular", "Esc: skip");
        tr("radaron", "Sinalizador de Selos: ligado", "Seal signal: on");
        tr("radaroff", "Sinalizador de Selos: desligado", "Seal signal: off");
        tr("lighter", "Isqueiro", "Lighter");
        tr("dead", "VOCÊ MORREU", "YOU DIED");
        tr("restart", "Pressione %s para reiniciar", "Press %s to restart");
        tr("won", "FASE COMPLETA!", "LEVEL COMPLETE!");
        tr("next", "Pressione %s para a próxima fase", "Press %s for the next level");
        tr("alldone", "TODAS AS FASES COMPLETAS!", "ALL LEVELS COMPLETE!");
        tr("health", "Vida", "Health");
        tr("regen", "recuperando", "recovering");
        tr("missingtex", "Texturas não encontradas (coloque em maps/textures)", "Textures not found (put them in maps/textures)");
        tr("stamina", "Estamina", "Stamina");
        tr("skip", "%s  Pular", "%s  Skip");
        tr("loading", "Carregando...", "Loading...");
        tr("load", "Carregar", "Load");
        tr("overwriteopt", "Sobrescrever", "Overwrite");
        tr("deleteopt", "Deletar", "Delete");
        tr("savehere", "Z: salvar aqui", "Z: save here");
        tr("empty", "Vazio", "Empty");
        tr("zone", "Zona", "Zone");
        tr("playtime", "Tempo", "Time");
        tr("slot", "Slot", "Slot");
        tr("saved", "Jogo salvo no slot %d", "Game saved in slot %d");
        tr("loaded", "Jogo carregado", "Game loaded");
        tr("cantsave", "Não é possível salvar agora", "Can't save right now");
        tr("nostart", "Comece o jogo para poder salvar", "Start the game to be able to save");
        tr("saveerr", "Não consegui salvar", "Couldn't save");
        tr("badsave", "Save inválido", "Invalid save");
        tr("overwrite", "Sobrescrever o slot %d?", "Overwrite slot %d?");
        tr("deleteq", "Apagar o slot %d?", "Delete slot %d?");
        tr("confirm", "Z: sim     Esc: não", "Z: yes     Esc: no");
        tr("slothint", "Setas: escolher  |  Z: confirmar  |  Esc: voltar",
            "Arrows: choose  |  Z: confirm  |  Esc: back");
        tr("zone1", "Antiga casa da Amanda", "Amanda's Old House");
        tr("zone2", "Bosque dos perdidos", "Forest of the Lost");
        tr("zone3", "Noite fria", "Cold Night");
        tr("zone4", "Ruas desoladas", "Desolate Streets");
        tr("zone5", "Cemitério", "Cemetery");
        tr("hint",
            "Setas/WASD: mover  |  X ou 2x seta: correr  |  Z: interagir  |  F: lanterna  |  Esc: menu",
            "Arrows/WASD: move  |  X or double-tap arrow: run  |  Z: interact  |  F: flashlight  |  Esc: menu");
        // espanhol e japonês
        tr("settings", "Configurações", "Settings");
        tr("controls", "Controles", "Controls");
        tr("ctl_forward", "Andar para frente", "Move forward");
        tr("ctl_back", "Andar para trás", "Move backward");
        tr("ctl_left", "Andar para a esquerda", "Move left");
        tr("ctl_right", "Andar para a direita", "Move right");
        tr("ctl_lookup", "Olhar para cima", "Look up");
        tr("ctl_lookdown", "Olhar para baixo", "Look down");
        tr("ctl_lookleft", "Olhar para a esquerda", "Look left");
        tr("ctl_lookright", "Olhar para a direita", "Look right");
        tr("ctl_interact", "Interagir / Confirmar", "Interact / Confirm");
        tr("ctl_skip", "Pular diálogo", "Skip dialogue");
        tr("ctl_lighter", "Usar o isqueiro", "Use the lighter");
        tr("ctl_flashlight", "Lanterna", "Flashlight");
        tr("ctl_restart", "Reiniciar fase", "Restart level");
        tr("ctl_menu", "Abrir o menu", "Open the menu");
        tr("ctl_waiting", "Aperte a nova tecla para “%s”   (Esc cancela, Backspace limpa)", "Press the new key for “%s”   (Esc cancels, Backspace clears)");
        tr("ctl_mouse", "Mouse: clique esquerdo = Interagir   |   clique direito = Isqueiro", "Mouse: left click = Interact   |   right click = Lighter");
        tr("ctl_reset", "Restaurar padrão", "Restore defaults");
        tr("ctl_hint", "Clique numa tecla (ou ENTER) para trocar  |  Backspace: limpar  |  Esc: voltar", "Click a key (or ENTER) to change  |  Backspace: clear  |  Esc: back");
        tr("ctl_press", "Pressione…", "Press a key…");
        tr("ctl_reserved", "Essa tecla é reservada pelo jogo.", "That key is reserved by the game.");
        tr("ctl_invalid", "Essa tecla não pode ser usada.", "That key can't be used.");
        tr("ctl_moved", "A tecla %s saiu de “%s”.", "Key %s was removed from “%s”.");
        tr("ctl_resetdone", "Controles restaurados.", "Controls restored.");
        tr("key_up", "Seta cima", "Up");
        tr("key_down", "Seta baixo", "Down");
        tr("key_left", "Seta esq.", "Left");
        tr("key_right", "Seta dir.", "Right");
        tr("key_none", "—", "—");
        tr("support", "Suporte", "Support");
        tr("supporttitle", "Apoie o jogo", "Support the game");
        tr("supporttext", "The Angel's Curse é um jogo gratuito. Se você gostou, doações em Bitcoin são muito bem-vindas. Obrigado!",
            "The Angel's Curse is a free game. If you enjoyed it, Bitcoin donations are very welcome. Thank you!");
        tr("scanqr", "Escaneie o QR code com a sua carteira Bitcoin", "Scan the QR code with your Bitcoin wallet");
        tl("settings", "Configuración", "設定");
        tl("controls", "Controles", "操作設定");
        tl("ctl_forward", "Avanzar", "前に進む");
        tl("ctl_back", "Retroceder", "後ろに進む");
        tl("ctl_left", "Moverse a la izquierda", "左に進む");
        tl("ctl_right", "Moverse a la derecha", "右に進む");
        tl("ctl_lookup", "Mirar arriba", "上を向く");
        tl("ctl_lookdown", "Mirar abajo", "下を向く");
        tl("ctl_lookleft", "Mirar a la izquierda", "左を向く");
        tl("ctl_lookright", "Mirar a la derecha", "右を向く");
        tl("ctl_interact", "Interactuar / Confirmar", "調べる / 決定");
        tl("ctl_skip", "Saltar diálogo", "会話をスキップ");
        tl("ctl_lighter", "Usar el mechero", "ライターを使う");
        tl("ctl_flashlight", "Linterna", "懐中電灯");
        tl("ctl_restart", "Reiniciar nivel", "ステージをやり直す");
        tl("ctl_menu", "Abrir el menú", "メニューを開く");
        tl("ctl_waiting", "Pulsa la nueva tecla para “%s”   (Esc cancela, Backspace borra)", "「%s」の新しいキーを押してください   (Esc: キャンセル / Backspace: 消去)");
        tl("ctl_mouse", "Ratón: clic izquierdo = Interactuar   |   clic derecho = Mechero", "マウス: 左クリック = 調べる   |   右クリック = ライター");
        tl("ctl_reset", "Restaurar valores", "初期設定に戻す");
        tl("ctl_hint", "Haz clic en una tecla (o ENTER) para cambiarla  |  Backspace: borrar  |  Esc: volver", "キーをクリック(またはENTER)で変更  |  Backspace: 消去  |  Esc: 戻る");
        tl("ctl_press", "Pulsa…", "キーを押す…");
        tl("ctl_reserved", "Esa tecla está reservada por el juego.", "そのキーはゲームで予約されています。");
        tl("ctl_invalid", "Esa tecla no se puede usar.", "そのキーは使えません。");
        tl("ctl_moved", "La tecla %s se quitó de “%s”.", "キー %s を「%s」から外しました。");
        tl("ctl_resetdone", "Controles restaurados.", "操作設定を初期化しました。");
        tl("key_up", "Flecha arr.", "上矢印");
        tl("key_down", "Flecha abajo", "下矢印");
        tl("key_left", "Flecha izq.", "左矢印");
        tl("key_right", "Flecha der.", "右矢印");
        tl("key_none", "—", "—");
        tl("support", "Apoyo", "サポート");
        tl("supporttitle", "Apoya el juego", "ゲームを応援する");
        tl("supporttext", "The Angel's Curse es un juego gratuito. Si te gustó, las donaciones en Bitcoin son muy bienvenidas. ¡Gracias!",
            "The Angel's Curse は無料のゲームです。気に入っていただけたら、ビットコインでの寄付をいただけると大変嬉しいです。ありがとうございます!");
        tl("scanqr", "Escanea el código QR con tu billetera Bitcoin", "ビットコインウォレットでQRコードを読み取ってください");
        tr("display", "Tela", "Display");
        tl("display", "Pantalla", "画面");
        tr("fullscreen", "Tela cheia", "Fullscreen");
        tl("fullscreen", "Pantalla completa", "フルスクリーン");
        tr("windowed", "Janela", "Windowed");
        tl("windowed", "Ventana", "ウィンドウ");
        tr("brightness", "Brilho", "Brightness");
        tl("brightness", "Brillo", "明るさ");
        tr("sfxvol", "Volume dos efeitos", "Effects volume");
        tl("sfxvol", "Volumen de efectos", "効果音の音量");
        tr("musicvol", "Volume das músicas", "Music volume");
        tl("musicvol", "Volumen de la música", "音楽の音量");
        tr("flicker", "Luz piscando no menu", "Flickering menu light");
        tl("flicker", "Luz parpadeante en el menú", "メニューの明滅");
        tl("play", "Jugar", "プレイ");
        tl("continue", "Continuar", "続ける");
        tl("language", "Idioma", "言語");
        tl("quit", "Salir", "終了");
        tl("back", "Volver", "戻る");
        tl("pages", "Sellos", "封印");
        tl("flashlight", "Linterna", "懐中電灯");
        tl("on", "ENCENDIDA", "オン");
        tl("off", "APAGADA", "オフ");
        tl("pressz", "Pulsa Z", "Zを押す");
        tl("collect", "Destruir sello", "封印を壊す");
        tl("takelighter", "Coger el mechero", "ライターを拾う");
        tl("firewait", "El mechero se está enfriando... %d s", "ライターが冷めるまで... %d秒");
        tl("firenotarget", "Mira al suelo, muy cerca de ti, para encender el fuego", "足元の近くの地面を見て、火をつけよう");
        tl("scarecrowthought", "(Hay un Sello atrapado dentro de él, tengo que encontrar la forma de dañar esta cosa.)", "(この中に封印が閉じ込められている。これを傷つける方法を見つけないと。)");
        tl("examine", "para interactuar", "で調べる");
        tl("radar", "SEÑAL", "シグナル");
        tl("cr_script", "Guion", "脚本");
        tl("cr_art", "Arte", "アート");
        tl("cr_music", "Música", "音楽");
        tl("cr_sfx", "Efectos de sonido", "効果音");
        tl("cr_3d", "3D", "3D");
        tl("cr_debug", "Depuración y revisión", "デバッグ・レビュー");
        tl("dead_sub", "La oscuridad te llevó.", "闇に飲み込まれた…");
        tl("dead_retry", "reiniciar la fase", "ステージをやり直す");
        tl("cr_thanks", "Agradecimientos especiales", "スペシャルサンクス");
        tl("cr_you", "Tú", "あなた");
        tl("cr_made", "Hecho con amor por Blue Multiverse", "Blue Multiverse が愛を込めて制作");
        tl("cr_skip", "Esc: saltar", "Esc: スキップ");
        tl("radaron", "Señal de Sellos: activada", "封印シグナル: オン");
        tl("radaroff", "Señal de Sellos: desactivada", "封印シグナル: オフ");
        tl("lighter", "Mechero", "ライター");
        tl("dead", "HAS MUERTO", "あなたは死んだ");
        tl("restart", "Pulsa %s para reiniciar", "%sで最初からやり直す");
        tl("won", "¡NIVEL COMPLETADO!", "ステージクリア！");
        tl("next", "Pulsa %s para el siguiente nivel", "%sで次のステージへ");
        tl("alldone", "¡TODOS LOS NIVELES COMPLETADOS!", "全ステージクリア！");
        tl("health", "Vida", "体力");
        tl("regen", "recuperando", "回復中");
        tl("missingtex", "Texturas no encontradas (ponlas en maps/textures)", "テクスチャが見つかりません (maps/textures に置いてください)");
        tl("stamina", "Resistencia", "スタミナ");
        tl("skip", "%s  Saltar", "%s  スキップ");
        tl("loading", "Cargando...", "読み込み中...");
        tl("load", "Cargar", "ロード");
        tl("overwriteopt", "Sobrescribir", "上書き");
        tl("deleteopt", "Borrar", "削除");
        tl("savehere", "Z: guardar aquí", "Z: ここに保存");
        tl("empty", "Vacío", "空き");
        tl("zone", "Zona", "ゾーン");
        tl("playtime", "Tiempo", "プレイ時間");
        tl("slot", "Ranura", "スロット");
        tl("saved", "Partida guardada en la ranura %d", "スロット%dに保存しました");
        tl("loaded", "Partida cargada", "ロードしました");
        tl("cantsave", "No se puede guardar ahora", "今は保存できません");
        tl("nostart", "Empieza la partida para poder guardar", "保存するにはゲームを始めてください");
        tl("saveerr", "No se pudo guardar", "保存できませんでした");
        tl("badsave", "Partida no válida", "セーブデータが無効です");
        tl("overwrite", "¿Sobrescribir la ranura %d?", "スロット%dに上書きしますか？");
        tl("deleteq", "¿Borrar la ranura %d?", "スロット%dを削除しますか？");
        tl("confirm", "Z: sí     Esc: no", "Z: はい     Esc: いいえ");
        tl("slothint", "Flechas: elegir  |  Z: confirmar  |  Esc: volver", "矢印: 選択  |  Z: 決定  |  Esc: 戻る");
        tl("zone1", "Antigua casa de Amanda", "アマンダの旧家");
        tl("zone2", "Bosque de los perdidos", "迷い人の森");
        tl("zone3", "Noche fría", "冷たい夜");
        tl("zone4", "Calles desoladas", "荒れ果てた通り");
        tl("zone5", "Cementerio", "墓地");
        tl("hint", "Flechas/WASD: mover  |  X o doble toque en una flecha: correr  |  Z: interactuar  |  F: linterna  |  Esc: menú", "矢印/WASD: 移動  |  X または矢印を2回押す: 走る  |  Z: 調べる  |  F: 懐中電灯  |  Esc: メニュー");
    }

    private Lang lang = Lang.PT;

    private static String jaFamily;                            // fonte com kana/kanji achada no sistema (ou null)

    private void setLang(Lang l) {
        lang = l;
        applyFont();
        loadScript();
        saveSettings();
    }

    // ---- Configurações (menu) ----
    private float brightness = 1f;                             // 0,5 a 1,5 (100% = normal)
    private float sfxVol = 1f, musicVol = 1f;                  // 0 a 1
    private boolean flicker = true;                            // efeito de luz falhando no menu

    private void saveSettings() {
        try {
            java.nio.file.Files.writeString(DataDir.settings(),
                "lang=" + lang.code + "\nfullscreen=" + (fullscreen ? 1 : 0) + "\nbrightness=" + Math.round(brightness * 100)
                + "\nsfx=" + Math.round(sfxVol * 100) + "\nmusic=" + Math.round(musicVol * 100) + "\nflicker=" + (flicker ? 1 : 0) + "\n"
                + controls.serialize());
        } catch (java.io.IOException | RuntimeException e) {
            // sem permissão de escrita: as opções só não são lembradas
        }
    }

    /** Opções guardadas da última vez (settings.txt). */
    private void loadSettings() {
        boolean wantFullscreen = true;
        try {
            for (String ln : java.nio.file.Files.readAllLines(DataDir.settings())) {
                int eq = ln.indexOf('=');
                if (eq < 0) continue;
                String k = ln.substring(0, eq).trim(), v = ln.substring(eq + 1).trim();
                try {
                    switch (k) {
                        case "lang" -> { for (Lang l : Lang.values()) if (l.code.equals(v)) lang = l; }
                        case "fullscreen" -> wantFullscreen = !v.equals("0");
                        case "brightness" -> brightness = Math.max(0.5f, Math.min(1.5f, Integer.parseInt(v) / 100f));
                        case "sfx" -> sfxVol = Math.max(0f, Math.min(1f, Integer.parseInt(v) / 100f));
                        case "music" -> musicVol = Math.max(0f, Math.min(1f, Integer.parseInt(v) / 100f));
                        case "flicker" -> flicker = !v.equals("0");
                        default -> controls.parse(k, v);
                    }
                } catch (NumberFormatException e) {
                    // valor estragado: fica o padrão
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            // primeira vez: tudo no padrão (português, tela cheia)
        }
        sfx.setMaster(sfxVol);
        music.setMaster(musicVol);
        applyFont();
        if (!wantFullscreen) setFullscreen(false);
    }

    /** Japonês precisa de uma fonte com kana e kanji; os demais idiomas usam a fonte padrão. */
    private void applyFont() {
        if (ui == null) return;
        if (lang != Lang.JA) {
            ui.setFontFamily(java.awt.Font.SANS_SERIF);
            return;
        }
        if (jaFamily == null) {
            java.util.Set<String> have = new java.util.HashSet<>(java.util.Arrays.asList(
                java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            jaFamily = "";
            for (String f : new String[] {"Yu Gothic UI", "Yu Gothic", "Meiryo UI", "Meiryo", "MS UI Gothic", "MS Gothic",
                "Hiragino Kaku Gothic ProN", "Hiragino Sans", "Noto Sans CJK JP", "Noto Sans JP", "TakaoPGothic", "IPAexGothic", "IPAGothic"}) {
                if (have.contains(f)) {
                    jaFamily = f;
                    break;
                }
            }
        }
        ui.setFontFamily(jaFamily.isEmpty() ? java.awt.Font.SANS_SERIF : jaFamily);     // SansSerif lógica ainda tem fallback CJK
    }

    private String t(String key) {
        String[] v = I18N.get(key);
        return v == null ? key : v[lang.ordinal()];
    }

    // ------------------------------------------------------------------

    private long window;
    private int width = 1280, height = 720;

    private Shader shader;
    private Ui ui;
    private ChunkedMesh mapMesh;
    private ObjLoader.MapData loadedMd;                      // dados do mapa que está na placa de vídeo (para reiniciar a fase sem reler)
    private int loadedIndex = -1;
    private boolean occlusionOn = false;                      // F4: corte experimental do que está atrás de paredes (desligado: fazia paredes aparecerem do nada)
    private Mesh cube;

    // mapa
    private float[] floorTris = new float[0];
    private float[] cumArea = new float[0];
    private float[] floorEdge = new float[0];   // comprimento das 3 arestas de cada triângulo do chão
    private float[] wallSegs = new float[0];
    private float[] wallMinY = new float[0];    // faixa de altura em que cada segmento de parede bloqueia
    private float[] wallMaxY = new float[0];
    private boolean terrain;                    // mapa ao ar livre com rampas/degraus (chão com altura)
    private float[] floorY = new float[0];      // altura dos 3 vértices de cada triângulo do chão (modo terreno)
    private float floorTol = FLOOR_TOL;       // tolerância de frestas do chão da fase atual
    private float feetY;                        // altura do chão sob a jogadora
    private float[] wallTop = new float[0];     // altura do objeto de cada segmento
    private String missingTextures = "";        // texturas citadas no mapa e não encontradas
    private SpatialGrid floorGrid;
    private SpatialGrid wallGrid;
    private int[] wallBuf = new int[1];

    // corrida com toque duplo
    private int lastTapKey = -1;
    private double lastTapTime = 0;
    private int tapRunKey = -1;

    // depuração (F3)
    private boolean showDebug = false;
    private int fps = 0, fpsFrames = 0;
    private float fpsTimer = 0f;

    // jogador
    private float px, py, pz;
    private float yaw, pitch;
    private float bobTime;
    private boolean flashOn = true;
    private float health = MAX_HEALTH;
    private float stamina = MAX_STAMINA;
    private boolean exhausted = false;
    private float hitCooldown = 0f;
    private float hurtFlash = 0f;
    private float regenTimer = 0f;           // segundos parado desde a última recuperação / dano

    // entrada
    private double lastMx, lastMy;
    private boolean firstMouse = true;
    private float mouseDX, mouseDY;
    private final Controls controls = new Controls();            // teclas personalizáveis (tela Controles)
    static final String VERSION = "V_0.0.1";
    static final float LOOK_KEY_SPEED = 1.8f, LOOK_KEY_SPEED_YAW = 2.4f;   // rad/s ao olhar com as teclas Look ... (girar para os lados é um pouco mais rápido)
    private int ctlRow, ctlSlot;                                 // célula escolhida na tela Controles (linha 0-15 = ações; 16 = restaurar; 17 = voltar)
    private boolean ctlCapture;                                  // esperando o jogador apertar a nova tecla
    private double curX, curY;                                   // cursor do mouse em pixels da janela de desenho
    private int dragRow = -1;                                    // barra de volume/brilho sendo arrastada com o mouse
    private boolean settingsDirty;
    private final java.util.ArrayList<float[]> hits = new java.util.ArrayList<>();   // áreas clicáveis do quadro atual: {x, y, w, h, id, barX, barW}

    // menu
    // ---- diálogos ----
    private DialogueScript script;                           // roteiro da fase atual (null = sem diálogos)
    private Map<String, Path> dlgImages = new HashMap<>();   // nome da imagem -> arquivo
    private final TextureLib dlgTextures = new TextureLib();
    private final Set<String> seenEvents = new HashSet<>();  // eventos já tocados ("0:inicio")
    private String pendingEvent;                             // evento a tocar assim que o jogo estiver livre
    private List<DialogueScript.Line> dlgLines;              // diálogo em andamento (null = nenhum)
    private String dlgEvent;
    private int dlgIndex;
    private float dlgChars;                                  // letras já reveladas da fala atual
    private float dlgLock, dlgIntro, dlgFade = 1f;
    private float dlgOut;                                    // 0 = diálogo normal; 0..1 = animação de saída em andamento
    private String dlgImgCur, dlgImgPrev;
    private int dlgWrapIdx = -1, dlgWrapSize, dlgTextSize = 20;
    private float dlgWrapW;
    private List<String> dlgWrap = new ArrayList<>();
    private Stars stars;                                    // estrelas do céu (fases noturnas)
    private Particles fx;                                    // fumaça negra e borboletas
    private FireFx fireFx;                                   // chamas do isqueiro
    private SealModel sealModel;                             // o Selo (totem) que fica no lugar das páginas
    private boolean radarOn = true;                          // sinal passivo: sempre ligado
    private float radarT;                                    // tempo até o próximo apito
    private float radarFlash;                                // clarão do indicador no apito
    private float radarDist = Float.MAX_VALUE;               // distância ao Selo mais perto (m)
    static final float RADAR_RANGE = 48f;                    // começa a apitar a esta distância
    private SealGlow sealGlow;                               // brilho vermelho dos Selos
    private int sealTex;
    private final List<float[]> sealGlows = new ArrayList<>();
    static final float SEAL_SIZE = 0.95f;                    // altura do Selo (m)
    private final java.util.List<FireFx.Fire> fires = new ArrayList<>();
    private boolean hasLighter;                              // pegou o isqueiro?
    private float[] lighterItem;                             // {x, z} do isqueiro caído no chão (null = já pego ou a fase não tem)
    private float fireCooldown;                              // s até poder acender de novo
    private float scarecrowBurnT;                            // s de fogo contínuo no espantalho
    private boolean scarecrowBurned;                         // a página do espantalho já saiu
    private float[] scarecrowPos;                            // {x, z, y} do espantalho (null = a fase não tem)
    private FireFx.Fire saraFire;                            // o fogo que a Sara está indo apagar / apagando
    private float saraFireStuckT;                            // s tentando chegar ao fogo sem conseguir
    private boolean saraSnuffing;                            // batendo no fogo agora (animação de ataque)
    private String hudMsg = "";
    private float hudMsgT;
    private float monsterFade = 1f;                          // 0 = invisível, 1 = inteira (aparecendo)
    private float vanishT;                                   // > 0: ela está se desfazendo em fumaça (já escondida para a lógica)
    private float fxSmokeAcc, fxFlyAcc;
    private boolean encounterPending;                        // esperando a jogadora olhar ao longo da sala para a Sara surgir
    private boolean encounterSpawned;                        // a Sara surgiu no encontro marcado (fica parada até o diálogo)
    private float encounterT, monsterNoAttackT;
    private boolean finalScene;                              // cena final: a Sara surge à frente da jogadora depois da última página
    private boolean latePending;                             // falta surgir a última página (fases com lastPageLate)
    private boolean monsterIntro;                            // a Sara está surgindo para o diálogo da 1ª página
    private float monsterIntroT, monsterSeenT;

    private boolean inMenu = true;
    private boolean gameStarted = false;
    private int menuPage = 0; // 0 = principal, 1 = idioma, 2 = slots de save (aba "Carregar"), 3 = configurações
    private int menuSel = 0;
    private static final int MENU_ITEMS = 5;                 // Jogar/Continuar, Carregar, Configurações, Suporte, Sair
    private float playTime;                                  // segundos de jogo (aparece nos saves)
    private boolean captureThumb;                            // pedir a captura da tela para a miniatura do save
    private BufferedImage menuThumb;                         // última captura da tela do jogo (feita ao abrir o menu)
    private final SaveGame[] slots = new SaveGame[SaveGame.SLOTS];
    private final int[] slotTex = new int[SaveGame.SLOTS];   // textura da miniatura de cada slot (0 = sem)
    private int slotSel;
    private int confirmAction;                               // 0 = nada, 2 = confirmar que vai apagar o slot
    private boolean slotMenu;                                // caixa de ações do slot ocupado (Carregar / Sobrescrever / Deletar)
    private int slotMenuSel;
    private String menuMsg = "";
    private float menuMsgT;

    // jogo
    private int levelIndex = 0;
    private State state = State.PLAYING;
    private final List<float[]> pages = new ArrayList<>();
    private float[] firstPage;                               // a única página visível até o diálogo com a Sara
    private boolean pagesUnlocked;                           // as outras páginas já apareceram?
    private int collected = 0;
    private int totalPages = 0;
    // monstro
    private MonsterModel monsterModel;       // null = não achou o modelo (usa caixas)
    private float[] boneMats = new float[0];
    private boolean monsterActive = false;   // false = escondido (esperando reaparecer)
    private float monsterTimer = 0f;         // segundos até reaparecer
    private float mx, mz;                    // posição
    private float monsterYaw = 0f;           // direção para onde está virado
    private float monsterSpeed = 0f;         // velocidade atual (move a animação)
    private float stuckTimer = 0f;
    private float monsterSlowTimer = 0f;     // > 0: ainda lenta por ter acertado o jogador
    private boolean monsterAttacking = false;
    private float monsterAge = 0f;          // segundos desde que apareceu (nos primeiros segundos não some na névoa)
    private float attackT = 0f;              // segundos desde o início do ataque
    private boolean attackHitDone = false;
    private boolean monsterVisible;
    private float monsterDist = 999f;
    // animação
    private int animCur = MonsterModel.IDLE, animPrev = MonsterModel.IDLE;
    private float animCurPhase = 0f, animPrevPhase = 0f, animFade = 1f;

    // navegação do monstro (grade sobre o chão do mapa)
    private float navMinX, navMinZ;
    private int navCols, navRows;
    private boolean[] navOk = new boolean[0];
    private int[] navDist = new int[0];      // passos até o jogador (-1 = inalcançável)
    private int[] navQueue = new int[0];
    private byte[] navEdge = new byte[0];    // bit k = dá para ir desta célula à vizinha k em linha reta
    private float navTimer = 0f;
    private static final int[] NAV_DC = {-1, 0, 1, -1, 1, -1, 0, 1};
    private static final int[] NAV_DR = {-1, -1, -1, 0, 0, 1, 1, 1};
    private static final int NAV_LOOKAHEAD = 16;   // quantas células à frente ele olha para "cortar caminho"

    private final Random rnd = new Random();
    private float time;

    // ---- efeitos sonoros (Sounds/SFX) ----
    private static final String[] SFX_NAMES = {"Run_Tiles", "Walk_Tiles", "Run_Grass", "Walk_Grass", "Signal", "Sara_Hit",
        "Amanda_Damage", "Destroy_Seal", "Distant_Voice", "Distant_Voice_2", "Distant_Voice_3", "Text_Type", "Text_Type_2", "Text_Type_3", "Image_Slide", "Menu_Move"};
    private static final String[] VOICES = {"Distant_Voice", "Distant_Voice_2", "Distant_Voice_3"};
    private static final float SFX_STEP_VOL = 0.8f, SFX_VOICE_VOL = 0.55f;
    private static final float FIRE_HURT_EVERY = 0.8f;         // o fogo queima 1 ponto a cada 0,8 s encostado nele
    // ---- músicas (Sounds/Themes): em looping, cruzando em fade ao trocar de fase ----
    private static final String[] THEMES = {"Amanda's house", "Forest of the lost", "Cold night", "Desolate streets", "Cemetery"};
    private static final String MENU_THEME = "Menu", CREDITS_THEME = "credits";
    private static final float MUSIC_VOL = 0.6f;
    private final Music music = new Music(Paths.get("Sounds", "Themes"), MUSIC_VOL);

    /** Qual música deve tocar agora: menu inicial, créditos ou a da fase em que a jogadora está (também depois de um Carregar). */
    private String desiredMusic() {
        if (inMenu && !gameStarted) return MENU_THEME;
        if (state == State.CREDITS) return CREDITS_THEME;
        return THEMES[Math.max(0, Math.min(levelIndex, THEMES.length - 1))];
    }

    private void updateMusic() {
        music.play(desiredMusic());
        music.update();
    }

    private Sfx sfx = new Sfx(Paths.get("Sounds", "SFX"));     // recriado em init() com a lista de arquivos
    private float[] homeTris = new float[0];                   // piso de cabanas/templos (concreto nas Zonas 2 a 4)
    private float[] stoneTris = new float[0];                  // triângulos de chão "Stone" (Zona 5): passos em concreto
    private float voiceT = 30f;                                // contagem para o próximo sussurro
    private int lastVoice = -1;
    private float fireHurtT;
    private boolean radarSoundArmed = true;                    // o apito do sinal toca 1 vez por aproximação
    private float typeSfxT;                                    // intervalo entre os "tec" do texto
    private int typeVariant;

    // ------------------------------------------------------------------

    public void run() {
        init();
        loop();
        sfx.close();
        music.close();
        glfwTerminate();
    }

    private boolean fullscreen;
    private int winX = 100, winY = 100, winW = 1280, winH = 720;      // posição e tamanho da janela, para voltar do F11

    /** Alterna entre tela cheia (monitor principal) e janela. */
    private void setFullscreen(boolean on) {
        if (on == fullscreen) return;
        long monitor = glfwGetPrimaryMonitor();
        org.lwjgl.glfw.GLFWVidMode vm = monitor != 0 ? glfwGetVideoMode(monitor) : null;
        if (on) {
            if (vm == null) return;
            int[] x = new int[1], y = new int[1], w = new int[1], h = new int[1];
            glfwGetWindowPos(window, x, y);
            glfwGetWindowSize(window, w, h);
            winX = x[0];
            winY = y[0];
            winW = Math.max(w[0], 640);
            winH = Math.max(h[0], 360);
            glfwSetWindowMonitor(window, monitor, 0, 0, vm.width(), vm.height(), vm.refreshRate());
        } else {
            glfwSetWindowMonitor(window, 0, winX, winY, winW, winH, GLFW_DONT_CARE);
        }
        fullscreen = on;
        glfwSwapInterval(1);
        saveSettings();
    }

    private void init() {
        sfx = new Sfx(Paths.get("Sounds", "SFX"), SFX_NAMES);
        GLFWErrorCallback.createPrint(System.err).set();
        if (!glfwInit()) throw new IllegalStateException("Não foi possível iniciar o GLFW");

        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        glfwWindowHint(GLFW_SAMPLES, 4);

        // por padrão: tela cheia no monitor principal (sem barra de título). F11 alterna com a janela.
        long monitor = glfwGetPrimaryMonitor();
        org.lwjgl.glfw.GLFWVidMode vm = monitor != 0 ? glfwGetVideoMode(monitor) : null;
        if (vm != null) {
            glfwWindowHint(GLFW_REFRESH_RATE, vm.refreshRate());
            fullscreen = true;
            width = vm.width();
            height = vm.height();
            window = glfwCreateWindow(width, height, "The Angel's Curse", monitor, 0);
            if (window == 0) {                                  // não deu: tenta em janela
                fullscreen = false;
                width = 1280;
                height = 720;
                window = glfwCreateWindow(width, height, "The Angel's Curse", 0, 0);
            }
        } else {
            window = glfwCreateWindow(width, height, "The Angel's Curse", 0, 0);
        }
        if (window == 0) throw new IllegalStateException("Não foi possível criar a janela");

        glfwMakeContextCurrent(window);
        glfwSwapInterval(1);
        GL.createCapabilities();

        glfwSetFramebufferSizeCallback(window, (w, fw, fh) -> {
            width = Math.max(fw, 1);
            height = Math.max(fh, 1);
            glViewport(0, 0, width, height);
        });
        glfwSetCursorPosCallback(window, (w, x, y) -> {
            int[] ww = new int[1], wh = new int[1];
            glfwGetWindowSize(window, ww, wh);
            curX = x * width / Math.max(1, ww[0]);                 // coordenadas da janela -> pixels do desenho (telas de alta densidade)
            curY = y * height / Math.max(1, wh[0]);
            if (inMenu) menuMouseMove();
            if (firstMouse) {
                lastMx = x;
                lastMy = y;
                firstMouse = false;
            }
            mouseDX += (float) (x - lastMx);
            mouseDY += (float) (y - lastMy);
            lastMx = x;
            lastMy = y;
        });
        glfwSetKeyCallback(window, (w, key, sc, action, mods) -> {
            if (action != GLFW_PRESS) return;
            if (key == GLFW_KEY_F11) {
                setFullscreen(!fullscreen);
                return;
            }
            if (inMenu) menuKey(key);
            else if (state == State.DIALOGUE) dialogueKey(key);
            else if (state == State.CREDITS) creditsKey(key);
            else gameKey(key);
        });
        glfwSetMouseButtonCallback(window, (w, button, action, mods) -> {
            if (action == GLFW_RELEASE && button == GLFW_MOUSE_BUTTON_LEFT) {
                dragRow = -1;
                if (settingsDirty) {
                    settingsDirty = false;
                    saveSettings();
                }
                return;
            }
            if (action != GLFW_PRESS) return;
            if (inMenu) menuMouseDown(button);
            else if (button == GLFW_MOUSE_BUTTON_LEFT) gameClick();
            else if (button == GLFW_MOUSE_BUTTON_RIGHT) tryFire();                      // clique direito = isqueiro (como a tecla C)
        });

        int[] fw = new int[1], fh = new int[1];
        glfwGetFramebufferSize(window, fw, fh);
        width = Math.max(fw[0], 1);
        height = Math.max(fh[0], 1);
        glViewport(0, 0, width, height);

        glEnable(GL_DEPTH_TEST);
        glEnable(GL_MULTISAMPLE);

        shader = new Shader(VERT, FRAG);
        ui = new Ui();
        loadSettings();
        cube = Mesh.cube();
        fx = new Particles();
        fireFx = new FireFx();
        stars = new Stars();
        sealGlow = new SealGlow();
        try {
            sealModel = SealModel.load(Paths.get("models/Toten.obj"));
            sealTex = dlgTextures.get("models/Toten_basecolor.jpg");
        } catch (IOException | RuntimeException e) {
            System.err.println("Não consegui carregar o modelo do Selo (models/Toten.obj): " + e + " — usando papéis no lugar.");
            sealModel = null;
        }

        try {
            monsterModel = MonsterModel.load(Paths.get("models/monster.bin"), Paths.get("models/monster_base.jpg"));
            boneMats = new float[monsterModel.boneArraySize()];
        } catch (IOException | RuntimeException e) {
            System.err.println("Não consegui carregar o modelo do monstro (pasta 'models'): " + e);
            System.err.println("O jogo vai usar caixas no lugar do monstro.");
            monsterModel = null;
        }

        loadLevel(0);

        openMenu(); // o jogo começa no menu
    }

    // ------------------------------------------------------------------
    // Menu
    // ------------------------------------------------------------------

    private void openMenu() {
        tapRunKey = -1;
        lastTapKey = -1;
        if (!inMenu && gameStarted) {              // vindo do jogo: guarda a tela de agora para a miniatura de um save
            captureThumb = true;
            menuThumb = null;
        }
        inMenu = true;
        menuPage = 0;
        menuSel = 0;
        glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_NORMAL);
    }

    private void resume() {
        inMenu = false;
        gameStarted = true;
        glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
        if (glfwRawMouseMotionSupported()) glfwSetInputMode(window, GLFW_RAW_MOUSE_MOTION, GLFW_TRUE);
        firstMouse = true;
        mouseDX = 0;
        mouseDY = 0;
    }

    private static final int SETTINGS_ITEMS = 8;             // Idioma, Tela, Brilho, SFX, Músicas, Piscar, Controles, Voltar

    private void menuKey(int key) {
        if (menuPage == 2) {
            slotKey(key);
            return;
        }
        final int n = menuPage == 0 ? MENU_ITEMS : menuPage == 3 ? SETTINGS_ITEMS : menuPage == 4 ? 1 : Lang.values().length + 1;
        if (menuPage == 5) {
            ctlKey(key);
            return;
        }
        switch (key) {
            case GLFW_KEY_UP, GLFW_KEY_W -> menuSel = (menuSel + n - 1) % n;
            case GLFW_KEY_DOWN, GLFW_KEY_S -> menuSel = (menuSel + 1) % n;
            case GLFW_KEY_LEFT, GLFW_KEY_A -> { if (menuPage == 3) adjustSetting(-1); }
            case GLFW_KEY_RIGHT, GLFW_KEY_D -> { if (menuPage == 3) adjustSetting(1); }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER, GLFW_KEY_SPACE, GLFW_KEY_Z -> menuActivate();
            case GLFW_KEY_ESCAPE -> {
                if (menuPage == 1) {
                    menuPage = 3;
                    menuSel = 0;
                } else if (menuPage == 3) {
                    menuPage = 0;
                    menuSel = 2;
                } else if (menuPage == 4) {
                    menuPage = 0;
                    menuSel = 3;
                } else if (gameStarted) {
                    resume();
                }
            }
            default -> { }
        }
    }

    /** Setas esquerda/direita na tela de Configurações. */
    private void adjustSetting(int dir) {
        switch (menuSel) {
            case 1 -> setFullscreen(!fullscreen);
            case 2 -> brightness = Math.max(0.5f, Math.min(1.5f, Math.round((brightness + dir * 0.1f) * 10f) / 10f));
            case 3 -> {
                sfxVol = Math.max(0f, Math.min(1f, Math.round((sfxVol + dir * 0.1f) * 10f) / 10f));
                sfx.setMaster(sfxVol);
                sfx.play("Destroy_Seal", 0.5f);                       // dá para ouvir o volume escolhido
            }
            case 4 -> {
                musicVol = Math.max(0f, Math.min(1f, Math.round((musicVol + dir * 0.1f) * 10f) / 10f));
                music.setMaster(musicVol);
            }
            case 5 -> flicker = !flicker;
            default -> { return; }
        }
        saveSettings();
    }

    private void menuActivate() {
        if (menuPage == 0) {
            switch (menuSel) {
                case 0 -> resume();
                case 1 -> openSlots();
                case 2 -> {
                    menuPage = 3;
                    menuSel = 0;
                }
                case 3 -> {
                    menuPage = 4;
                    menuSel = 0;
                }
                default -> glfwSetWindowShouldClose(window, true);
            }
        } else if (menuPage == 4) {
            menuPage = 0;
            menuSel = 3;
        } else if (menuPage == 3) {
            switch (menuSel) {
                case 0 -> {
                    menuPage = 1;
                    menuSel = lang.ordinal();
                }
                case 1, 5 -> adjustSetting(1);
                case 6 -> {
                    menuPage = 5;                                   // Controles
                    ctlRow = 0;
                    ctlSlot = 0;
                    ctlCapture = false;
                }
                case 7 -> {
                    menuPage = 0;
                    menuSel = 2;
                }
                default -> { }
            }
        } else {
            if (menuSel < Lang.values().length) {
                setLang(Lang.values()[menuSel]);
            } else {
                menuPage = 3;
                menuSel = 0;
            }
        }
    }

    // ------------------------------------------------------------------
    // Slots de save (aba única "Carregar", 10 slots estilo RPG Maker)
    // ------------------------------------------------------------------

    private void showMenuMsg(String m) {
        menuMsg = m;
        menuMsgT = 2.6f;
    }

    /** Dá para salvar agora? Não durante cenas com a Sara, diálogos, morte ou fim de fase. */
    private boolean canSave() {
        return gameStarted && state == State.PLAYING && pendingEvent == null
            && !monsterIntro && !encounterPending && !finalScene;
    }

    /** Mensagem do motivo de não poder salvar (ou null se pode). */
    private String saveBlockedReason() {
        if (!gameStarted) return t("nostart");
        if (!canSave()) return t("cantsave");
        return null;
    }

    private String zoneName(int idx) {
        return idx >= 0 && idx < 5 ? t("zone" + (idx + 1)) : t("zone") + " " + (idx + 1);
    }

    private void openSlots() {
        refreshSlots();
        menuPage = 2;
        confirmAction = 0;
        slotMenu = false;
        menuMsgT = 0f;
    }

    /** Lê os 10 slots do disco e prepara as texturas das miniaturas. */
    private void refreshSlots() {
        for (int i = 0; i < SaveGame.SLOTS; i++) refreshSlot(i);
    }

    private void refreshSlot(int i) {
        if (slotTex[i] != 0) {
            glDeleteTextures(slotTex[i]);
            slotTex[i] = 0;
        }
        slots[i] = SaveGame.read(i);
        if (slots[i] != null) {
            BufferedImage im = SaveGame.readThumb(i);
            if (im != null) {
                try {
                    slotTex[i] = dlgTextures.fromImage(im);
                } catch (RuntimeException e) {
                    slotTex[i] = 0;
                }
            }
        }
    }

    private boolean isConfirmKey(int key) {
        return key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER || key == GLFW_KEY_SPACE || controls.is(Controls.Action.INTERACT, key);
    }

    private void slotKey(int key) {
        if (confirmAction != 0) {                       // "Apagar o slot N?"
            if (isConfirmKey(key)) {
                SaveGame.delete(slotSel);
                refreshSlot(slotSel);
                confirmAction = 0;
                slotMenu = false;
            } else if (key == GLFW_KEY_ESCAPE || key == GLFW_KEY_X || key == GLFW_KEY_N) {
                confirmAction = 0;
            }
            return;
        }
        if (slotMenu) {                                 // caixa de ações do slot ocupado
            switch (key) {
                case GLFW_KEY_UP -> slotMenuSel = (slotMenuSel + 2) % 3;
                case GLFW_KEY_DOWN -> slotMenuSel = (slotMenuSel + 1) % 3;
                case GLFW_KEY_ESCAPE, GLFW_KEY_X -> slotMenu = false;
                default -> {
                    if (isConfirmKey(key)) slotAction(slotMenuSel);
                }
            }
            return;
        }
        switch (key) {
            case GLFW_KEY_UP -> slotSel = (slotSel + SaveGame.SLOTS - 2) % SaveGame.SLOTS;
            case GLFW_KEY_DOWN -> slotSel = (slotSel + 2) % SaveGame.SLOTS;
            case GLFW_KEY_LEFT, GLFW_KEY_RIGHT -> slotSel ^= 1;
            case GLFW_KEY_ESCAPE -> {
                menuPage = 0;
                menuSel = 1;
            }
            default -> {
                if (isConfirmKey(key)) slotActivate();
            }
        }
    }

    /** Z num slot: vazio salva ali; ocupado abre as opções Carregar / Sobrescrever / Deletar. */
    private void slotActivate() {
        if (slots[slotSel] == null) {
            String why = saveBlockedReason();
            if (why != null) showMenuMsg(why);
            else doSave(slotSel);
        } else {
            slotMenu = true;
            slotMenuSel = 0;
        }
    }

    private void slotAction(int action) {
        switch (action) {
            case 0 -> doLoad(slotSel);
            case 1 -> {
                String why = saveBlockedReason();
                if (why != null) {
                    showMenuMsg(why);
                    slotMenu = false;
                } else {
                    doSave(slotSel);
                    slotMenu = false;
                }
            }
            default -> confirmAction = 2;
        }
    }

    private SaveGame buildSave() {
        SaveGame sg = new SaveGame();
        sg.level = levelIndex;
        sg.playTime = playTime;
        sg.savedAt = System.currentTimeMillis();
        sg.health = health;
        sg.stamina = stamina;
        sg.flashOn = flashOn;
        sg.px = px;
        sg.pz = pz;
        sg.feetY = feetY;
        sg.yaw = yaw;
        sg.pitch = pitch;
        sg.collected = collected;
        sg.totalPages = totalPages;
        sg.pagesUnlocked = pagesUnlocked;
        sg.latePending = latePending;
        sg.hasLighter = hasLighter;
        sg.scarecrowBurned = scarecrowBurned;
        for (float[] pg : pages) sg.pages.add(new float[] {pg[0], pg[1]});
        sg.firstPageIdx = firstPage == null ? -1 : pages.indexOf(firstPage);
        sg.seen.addAll(seenEvents);
        return sg;
    }

    private void doSave(int slot) {
        try {
            buildSave().write(slot, menuThumb);
            refreshSlot(slot);
            showMenuMsg(String.format(t("saved"), slot + 1));
        } catch (IOException | RuntimeException e) {
            System.err.println("Erro ao salvar: " + e);
            showMenuMsg(t("saveerr"));
        }
    }

    private void doLoad(int slot) {
        SaveGame sg = slots[slot];
        if (sg == null || sg.level >= LEVELS.length) {
            showMenuMsg(t("badsave"));
            return;
        }
        applySave(sg);
        resume();
    }

    /** Volta ao ponto salvo: abre a fase, devolve páginas, vida, posição e diálogos já vistos. */
    private void applySave(SaveGame sg) {
        seenEvents.clear();
        seenEvents.addAll(sg.seen);
        hasLighter = sg.hasLighter;                              // o save decide (loadLevel só mantém o isqueiro entre fases)
        loadLevel(sg.level);
        pages.clear();
        pages.addAll(sg.pages);
        collected = sg.collected;
        totalPages = sg.totalPages;
        pagesUnlocked = sg.pagesUnlocked;
        latePending = sg.latePending;
        hasLighter = sg.hasLighter;
        if (hasLighter) lighterItem = null;
        scarecrowBurned = sg.scarecrowBurned;
        firstPage = sg.firstPageIdx >= 0 && sg.firstPageIdx < pages.size() ? pages.get(sg.firstPageIdx) : null;
        health = Math.max(1f, Math.min(MAX_HEALTH, sg.health));
        stamina = Math.max(0f, Math.min(MAX_STAMINA, sg.stamina));
        exhausted = false;
        flashOn = sg.flashOn;
        if (walkable(sg.px, sg.pz, RADIUS * 0.5f)) {       // se o mapa mudou e o ponto não é mais chão, fica no início da fase
            px = sg.px;
            pz = sg.pz;
            feetY = terrain ? groundYOr(px, pz, sg.feetY) : 0f;
            py = feetY + EYE_HEIGHT;
            yaw = sg.yaw;
            pitch = sg.pitch;
        }
        pendingEvent = null;                                // a abertura da fase já foi vista
        monsterActive = false;
        monsterTimer = randomRange(FIRST_APPEAR_MIN, FIRST_APPEAR_MAX);   // a Sara volta a aparecer depois de alguns segundos
        playTime = sg.playTime;
        showMenuMsg(t("loaded"));
    }

    // ------------------------------------------------------------------
    // Teclas do jogo (eventos únicos)
    // ------------------------------------------------------------------

    private void gameKey(int key) {
        // toque duplo rápido numa tecla de movimento = correr enquanto ela ficar pressionada
        if (controls.isMoveKey(key)) {
            double now = glfwGetTime();
            if (key == lastTapKey && now - lastTapTime <= DOUBLE_TAP_TIME) {
                tapRunKey = key;
                lastTapKey = -1; // exige um novo par de toques da próxima vez
            } else {
                lastTapKey = key;
                lastTapTime = now;
            }
        }
        if (key == GLFW_KEY_ESCAPE || controls.is(Controls.Action.MENU, key)) {
            openMenu();
            return;
        }
        if (key == GLFW_KEY_F3) showDebug = !showDebug;
        else if (key == GLFW_KEY_F4) occlusionOn = !occlusionOn;
        if (controls.is(Controls.Action.FLASHLIGHT, key)) flashOn = !flashOn;
        if (controls.is(Controls.Action.RESTART, key)) requestRestart();
        if (controls.is(Controls.Action.LIGHTER, key)) tryFire();
        if (isConfirmKey(key)) {
            if (state == State.WON && levelIndex + 1 < LEVELS.length) loadLevel(levelIndex + 1);
            else if (state == State.PLAYING && controls.is(Controls.Action.INTERACT, key)) tryInteract();
        }
    }

    /** Clique esquerdo no jogo (fora do menu): avança o diálogo, interage, reinicia ou vai para a próxima fase. */
    private void gameClick() {
        if (state == State.DIALOGUE) advanceDialogue();
        else if (state == State.PLAYING) tryInteract();
        else if (state == State.DEAD) requestRestart();
        else if (state == State.WON && levelIndex + 1 < LEVELS.length) loadLevel(levelIndex + 1);
    }

    // ------------------------------------------------------------------
    // Carregamento de fase
    // ------------------------------------------------------------------

    private long loadingLastDraw;

    /** Tela de "Carregando..." com uma barra branca (frac de 0 a 1). O carregamento trava a janela; assim ela não parece congelada. */
    private void showLoading(String levelName, float frac) {
        if (ui == null || window == 0L) return;
        long now = System.nanoTime();
        if (frac < 1f && now - loadingLastDraw < 30_000_000L) return;     // no máximo ~30 quadros por segundo
        loadingLastDraw = now;
        frac = Math.max(0f, Math.min(1f, frac));
        glViewport(0, 0, width, height);
        glClearColor(0.02f, 0.02f, 0.03f, 1f);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        ui.begin(width, height);
        float sc = height / 1080f;
        ui.text(t("loading"), (int) (44 * sc), width / 2f, height / 2f - 60 * sc, 0.92f, 0.92f, 0.95f, 1f, Ui.CENTER);
        float bw = Math.min(width * 0.5f, 720f * sc), bh = 10 * sc;
        float bx = (width - bw) / 2f, by = height / 2f + 10 * sc;
        ui.rect(bx - 3 * sc, by - 3 * sc, bw + 6 * sc, bh + 6 * sc, 1f, 1f, 1f, 0.35f);      // moldura
        ui.rect(bx, by, bw, bh, 0.04f, 0.04f, 0.05f, 1f);
        ui.rect(bx, by, bw * frac, bh, 1f, 1f, 1f, 1f);                                         // preenchimento branco
        ui.end();
        glfwSwapBuffers(window);
    }

    private void showLoading(String levelName) {
        showLoading(levelName, 0f);
    }

    /** Direção do olhar ao começar cada fase: {yaw, pitch} em graus (o mesmo que aparece em "Olhar" no F3). */
    private static final float[][] START_LOOK = {{90f, -2f}, {0f, -4f}, {32f, -4f}, {33f, -1f}, {-1f, 4f}};

    private double deadAt;                       // instante da morte (anima a tela de game over)
    private boolean restartRequested;            // R / clique na tela de morte: o recarregamento roda no laço principal, não dentro do callback do teclado

    /** Só se reinicia a fase morrendo (e depois de um instante, para um toque seguido não pular a tela). */
    private void requestRestart() {
        if (state == State.DEAD && glfwGetTime() - deadAt > 0.7) restartRequested = true;
    }

    /** Reinício depois da morte: a fase volta ao estado de quando abriu pela primeira vez (diálogos, isqueiro, selos, monstro, efeitos). */
    private void restartLevel() {
        int idx = levelIndex;
        String prefix = idx + ":";
        seenEvents.removeIf(k -> k.startsWith(prefix));             // os diálogos desta fase tocam de novo
        if (!Float.isNaN(LEVELS[idx].lighterX)) hasLighter = false;   // o isqueiro pego nesta fase volta ao chão
        sfx.setLoop(null, 0f);
        try {
            loadLevel(idx);
        } catch (RuntimeException e) {
            e.printStackTrace();
            state = State.PLAYING;
            throw e;
        }
        if (pendingEvent != null) {                                  // a abertura da fase começa já neste quadro
            String ev = pendingEvent;
            pendingEvent = null;
            triggerEvent(ev);
        }
        glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
    }

    private void loadLevel(int idx) {
        long tStart = System.nanoTime();
        levelIndex = idx;
        Level lv = LEVELS[idx];
        lockLow = lv;

        // reiniciar a mesma fase (tecla R, morte): o mapa e a malha na placa de vídeo já estão prontos, não precisa ler de novo
        boolean reuse = loadedMd != null && loadedIndex == idx && mapMesh != null;
        ObjLoader.MapData md;
        if (reuse) {
            md = loadedMd;
        } else {
            showLoading(lv.name, 0f);
            ObjLoader.progress = p -> showLoading(lv.name, (float) (p * 0.60));
            try {
                md = ObjLoader.load(Paths.get(lv.path), CHUNK_SIZE);
            } catch (IOException e) {
                throw new RuntimeException("Não consegui ler o mapa '" + lv.path
                    + "'. Coloque o .obj na pasta 'maps' na raiz do projeto.", e);
            }
        }
        ObjLoader.progress = null;
        long tRead = System.nanoTime();
        if (!reuse) showLoading(lv.name, 0.62f);
        if (!reuse) {
            if (mapMesh != null) mapMesh.dispose();
            loadedMd = null;
            // (as partículas são criadas uma vez só no init; apagar o buffer aqui deixava o jogo escrevendo num id reaproveitado pelo mapa)
            mapMesh = new ChunkedMesh(md);
            loadedMd = md;
            loadedIndex = idx;
        }
        long tGpu = System.nanoTime();
        if (!reuse) showLoading(lv.name, 0.78f);
        floorTris = md.floorTris;
        stoneTris = md.stoneTris;
        tilesX = Float.NaN;
        homeTris = md.homeTris;
        wallSegs = md.wallSegs;
        wallTop = md.wallTop;
        wallMinY = md.wallMinY;
        wallMaxY = md.wallMaxY;
        applyCarves(lv);
        applySolids(lv);
        terrain = md.terrain;
        floorTol = terrain ? TERRAIN_FLOOR_TOL : FLOOR_TOL;
        floorY = new float[0];
        if (terrain) {
            floorY = new float[md.floorTris3.length / 3];
            for (int i = 0; i < floorY.length; i++) floorY[i] = md.floorTris3[i * 3 + 1];
        }
        if (floorTris.length < 6) throw new IllegalStateException("O mapa não tem chão (objeto 'Floor' ou faces em y=0 apontando para cima).");
        System.out.printf("Mapa '%s': %d triângulos, %d vértices, %d lotes de desenho, %d objetos com colisão, %d segmentos de colisão%s%n",
            lv.name, md.triangleCount, md.vertices.length / 5, md.batches.size(), md.propCount, wallSegs.length / 4,
            md.terrain ? " (modo terreno: chão com altura)" : md.legacy ? " (modo antigo: sem objetos Floor/Walls)" : "");
        missingTextures = String.join(", ", md.missingTextures);
        if (!missingTextures.isEmpty()) System.err.println("Texturas não encontradas (coloque em maps/textures): " + missingTextures);

        // grades espaciais para colisão rápida
        rebuildFloorGrid();
        if (terrain) filterTerrain();
        int ws = wallSegs.length / 4;
        float[] wb = new float[Math.max(ws, 1) * 4];
        for (int i = 0; i < ws; i++) {
            int o = i * 4;
            wb[o] = Math.min(wallSegs[o], wallSegs[o + 2]) - 0.01f;
            wb[o + 1] = Math.min(wallSegs[o + 1], wallSegs[o + 3]) - 0.01f;
            wb[o + 2] = Math.max(wallSegs[o], wallSegs[o + 2]) + 0.01f;
            wb[o + 3] = Math.max(wallSegs[o + 1], wallSegs[o + 3]) + 0.01f;
        }
        wallGrid = new SpatialGrid(ws == 0 ? new float[0] : wb, GRID_CELL);
        wallBuf = new int[Math.max(ws, 1)];

        if (!reuse) showLoading(lv.name, 0.86f);
        float[] s = spawnPoint();
        px = s[0];
        pz = s[1];
        feetY = terrain ? groundYOr(px, pz, 0f) : 0f;
        py = feetY + EYE_HEIGHT;
        float[] look = START_LOOK[Math.min(idx, START_LOOK.length - 1)];       // para onde a Amanda olha ao começar a fase
        yaw = (float) Math.toRadians(look[0]);
        pitch = (float) Math.toRadians(look[1]);
        flashOn = true;
        bobTime = 0;
        health = MAX_HEALTH;
        stamina = MAX_STAMINA;
        exhausted = false;
        hitCooldown = 0;
        hurtFlash = 0;
        regenTimer = 0;
        tapRunKey = -1;
        lastTapKey = -1;

        long tPhys = System.nanoTime();
        // malha de navegação e quais pontos dá para alcançar a pé a partir do início (nada de página em sala fechada)
        if (!reuse) showLoading(lv.name, 0.92f);
        buildNav();
        computeFlow();
        long tNav = System.nanoTime();
        if (!reuse) showLoading(lv.name, 1f);

        // páginas
        pages.clear();
        collected = 0;
        totalPages = lv.pages;
        int firstRandom = 0;
        latePending = false;
        finalScene = false;
        if (lv.hasEncounter() && totalPages > 0) {
            float[] ep = findEncounterPage(lv.encX, lv.encZ);
            if (ep != null) {
                pages.add(ep);
                firstRandom = 1;
            } else {
                System.err.println("Aviso: o ponto do encontro (" + lv.encX + ", " + lv.encZ + ") não tem chão livre; página 1 sorteada.");
            }
        }
        if (firstRandom == 0 && !Float.isNaN(lv.pageX) && totalPages > 0) {
            float[] fp = findPageSpot(lv.pageX, lv.pageZ);
            if (fp != null) {
                pages.add(fp);
                firstRandom = 1;
            } else {
                System.err.println("Aviso: o ponto da página fixa (" + lv.pageX + ", " + lv.pageZ + ") não tem chão livre alcançável; página sorteada.");
            }
        }
        latePending = lv.lastPageLate && totalPages > 1;
        boolean scarecrowPage = lv.hasScarecrow() && totalPages > 1;
        int initialPages = totalPages - (latePending ? 1 : 0) - (scarecrowPage ? 1 : 0);   // a atrasada e a do espantalho não ficam soltas no mapa
        for (int i = firstRandom; i < initialPages; i++) {
            for (int tries = 0; tries < 800; tries++) {
                float[] p = randomFloorPoint();
                if (!walkable(p[0], p[1], 0.6f) || nearWall(p[0], p[1], 0.9f)) continue;
                if (inAvoidRect(lv, p[0], p[1], 0f)) continue;
                int pni = navIndex(p[0], p[1]);
                if (pni < 0 || navDist[pni] < 0) continue;                    // inalcançável (ilha, sala fechada)
                if (dist(p[0], p[1], px, pz) < 7f) continue;
                boolean tooClose = false;
                for (float[] q : pages) {
                    if (dist(p[0], p[1], q[0], q[1]) < 6f) {
                        tooClose = true;
                        break;
                    }
                }
                if (tooClose) continue;
                pages.add(p);
                break;
            }
        }
        totalPages = pages.size() + (latePending ? 1 : 0) + (scarecrowPage ? 1 : 0);
        firstPage = pages.isEmpty() ? null : pages.get(0);

        // isqueiro e espantalho (se a fase tiver)
        fires.clear();
        fireCooldown = 0f;
        fireHurtT = 0f;
        voiceT = randomRange(15f, 40f);
        if (idx == 0) hasLighter = false;                       // o isqueiro, depois de pego, vai com a Amanda até o fim do jogo
        lighterItem = null;
        scarecrowBurnT = 0f;
        scarecrowBurned = false;
        scarecrowPos = null;
        saraFire = null;
        saraSnuffing = false;
        saraFireStuckT = 0f;
        hudMsgT = 0f;
        if (!Float.isNaN(lv.lighterX) && !hasLighter) {
            float[] lp = findLighterSpot(lv.lighterX, lv.lighterZ);
            if (lp == null) {
                lp = findPageSpot(lv.lighterX, lv.lighterZ, 25f);      // o mapa mudou: pega o ponto livre alcançável mais perto
                if (lp != null) System.err.println("Aviso: o ponto do isqueiro (" + lv.lighterX + ", " + lv.lighterZ
                    + ") não tem chão livre alcançável; ele foi colocado em (" + lp[0] + ", " + lp[1] + "). Ajuste .lighterAt(...) da fase.");
            }
            if (lp != null) lighterItem = lp;
            else System.err.println("Aviso: o ponto do isqueiro (" + lv.lighterX + ", " + lv.lighterZ + ") não tem chão livre alcançável.");
        }
        if (scarecrowPage) scarecrowPos = new float[] {lv.scarecrowX, lv.scarecrowZ, groundYOr(lv.scarecrowX, lv.scarecrowZ, 0f)};
        pagesUnlocked = lv.monsterFromStart;           // fases difíceis: todas as páginas já aparecem (sem a cena da 1ª página)

        // monstro: começa escondido e aparece depois de alguns segundos
        monsterActive = false;
        monsterTimer = randomRange(FIRST_APPEAR_MIN, FIRST_APPEAR_MAX); // só conta depois da primeira página
        monsterSlowTimer = 0f;
        monsterAttacking = false;
        attackT = 0f;
        monsterVisible = false;
        monsterDist = 999f;
        monsterSpeed = 0f;
        stuckTimer = 0f;
        navTimer = 0f;
        animCur = animPrev = MonsterModel.IDLE;
        animCurPhase = animPrevPhase = 0f;
        animFade = 1f;
        state = State.PLAYING;

        // diálogos: o de início toca assim que o jogo ficar livre (só na primeira vez que a fase abre)
        dlgLines = null;
        monsterFade = 1f;
        vanishT = 0f;
        if (fx != null) fx.clear();
        monsterIntro = false;
        encounterPending = false;
        encounterSpawned = false;
        encounterT = 0f;
        monsterNoAttackT = 0f;
        monsterIntroT = monsterSeenT = 0f;
        dlgOut = 0f;
        dlgFade = 1f;
        dlgImgCur = dlgImgPrev = null;
        dlgWrapIdx = -1;
        monsterAge = 0f;
        attackHitDone = false;
        radarT = 0f;
        radarFlash = 0f;
        radarDist = Float.MAX_VALUE;
        fxSmokeAcc = fxFlyAcc = 0f;
        mouseDX = mouseDY = 0f;
        restartRequested = false;
        sfx.setLoop(null, 0f);
        loadScript();
        pendingEvent = "inicio";
        System.out.printf("Fase '%s' pronta em %d ms (mapa %d%s, placa de vídeo %d, colisão %d, navegação %d, resto %d).%n", lv.name,
            (System.nanoTime() - tStart) / 1_000_000L, (tRead - tStart) / 1_000_000L, reuse ? " [reaproveitado]" : "",
            (tGpu - tRead) / 1_000_000L, (tPhys - tGpu) / 1_000_000L, (tNav - tPhys) / 1_000_000L, (System.nanoTime() - tNav) / 1_000_000L);
    }

    private float randomRange(float a, float b) {
        return a + rnd.nextFloat() * (b - a);
    }

    /**
     * Onde o jogador começa: SEMPRE no ponto (0, 0) do mapa. Posicione o mapa no Blender para que a
     * origem seja o lugar de partida. Se (0, 0) não estiver sobre o chão, avisa no console e usa o
     * primeiro ponto livre do chão no lugar.
     */
    private float[] spawnPoint() {
        if (walkable(SPAWN_X, SPAWN_Z, RADIUS)) return new float[] {SPAWN_X, SPAWN_Z};
        System.err.println("AVISO: o ponto (" + SPAWN_X + ", " + SPAWN_Z + ") não está sobre o chão do mapa '"
            + LEVELS[levelIndex].name + "'. Mova o mapa no Blender para a origem cair no chão. Usando outro ponto.");
        int nt = floorTris.length / 6;
        float[] best = null;
        for (int clear = 0; clear < 3 && best == null; clear++) {
            float margin = new float[] {1.2f, 0.8f, RADIUS + 0.1f}[clear];
            for (int i = 0; i < nt; i++) {
                int o = i * 6;
                float cx = (floorTris[o] + floorTris[o + 2] + floorTris[o + 4]) / 3f;
                float cz = (floorTris[o + 1] + floorTris[o + 3] + floorTris[o + 5]) / 3f;
                if (walkable(cx, cz, RADIUS) && !nearWall(cx, cz, margin)) {
                    best = new float[] {cx, cz};
                    break;
                }
            }
        }
        if (best == null) best = new float[] {
            (floorTris[0] + floorTris[2] + floorTris[4]) / 3f,
            (floorTris[1] + floorTris[3] + floorTris[5]) / 3f
        };
        return best;
    }

    // ------------------------------------------------------------------
    // Geometria / colisão (usa o chão do mapa como área caminhável)
    // ------------------------------------------------------------------

    /** Acrescenta as caixas sólidas da fase (ex.: a Picape da fase 4), além das que o carregador do mapa já criou. */
    private void applySolids(Level lv) {
        if (lv.solids.isEmpty()) return;
        int add = lv.solids.size() * 4, n = wallSegs.length / 4;
        float[] ns = java.util.Arrays.copyOf(wallSegs, (n + add) * 4), nt = java.util.Arrays.copyOf(wallTop, n + add);
        float[] n0 = java.util.Arrays.copyOf(wallMinY, n + add), n1 = java.util.Arrays.copyOf(wallMaxY, n + add);
        int k = n;
        for (float[] q : lv.solids) {
            for (int e = 0; e < 4; e++, k++) {
                ns[k * 4] = q[e * 2];
                ns[k * 4 + 1] = q[e * 2 + 1];
                ns[k * 4 + 2] = q[((e + 1) % 4) * 2];
                ns[k * 4 + 3] = q[((e + 1) % 4) * 2 + 1];
                nt[k] = q[8];
                n0[k] = -1f;
                n1[k] = q[8];
            }
        }
        wallSegs = ns; wallTop = nt; wallMinY = n0; wallMaxY = n1;
        System.out.println("Caixas sólidas extras de '" + lv.name + "': " + lv.solids.size());
    }

    /** Tira a colisão das paredes cujo meio cai dentro de algum retângulo "carve" da fase. */
    private void applyCarves(Level lv) {
        if (lv.carves.isEmpty()) return;
        int n = wallSegs.length / 4, keep = 0;
        boolean[] drop = new boolean[n];
        for (int i = 0; i < n; i++) {
            float mx = (wallSegs[i * 4] + wallSegs[i * 4 + 2]) * 0.5f, mz = (wallSegs[i * 4 + 1] + wallSegs[i * 4 + 3]) * 0.5f;
            for (float[] r : lv.carves) {
                if (mx >= r[0] && mx <= r[2] && mz >= r[1] && mz <= r[3]) {
                    drop[i] = true;
                    break;
                }
            }
            if (!drop[i]) keep++;
        }
        float[] ns = new float[keep * 4], nt = new float[keep], n0 = new float[keep], n1 = new float[keep];
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (drop[i]) continue;
            System.arraycopy(wallSegs, i * 4, ns, k * 4, 4);
            nt[k] = wallTop[i];
            n0[k] = wallMinY[i];
            n1[k] = wallMaxY[i];
            k++;
        }
        System.out.println("Colisão liberada em " + lv.carves.size() + " área(s) de '" + lv.name + "': " + (n - keep) + " segmentos removidos.");
        wallSegs = ns;
        wallTop = nt;
        wallMinY = n0;
        wallMaxY = n1;
    }

    /** (Re)monta as grades de busca e a tabela de áreas a partir de floorTris. */
    private void rebuildFloorGrid() {
        int ft = floorTris.length / 6;
        float[] fb = new float[ft * 4];
        floorEdge = new float[ft * 3];
        final float pad = floorTol + 0.02f;
        for (int i = 0; i < ft; i++) {
            int o = i * 6;
            fb[i * 4] = Math.min(floorTris[o], Math.min(floorTris[o + 2], floorTris[o + 4])) - pad;
            fb[i * 4 + 1] = Math.min(floorTris[o + 1], Math.min(floorTris[o + 3], floorTris[o + 5])) - pad;
            fb[i * 4 + 2] = Math.max(floorTris[o], Math.max(floorTris[o + 2], floorTris[o + 4])) + pad;
            fb[i * 4 + 3] = Math.max(floorTris[o + 1], Math.max(floorTris[o + 3], floorTris[o + 5])) + pad;
            floorEdge[i * 3] = dist(floorTris[o], floorTris[o + 1], floorTris[o + 2], floorTris[o + 3]);
            floorEdge[i * 3 + 1] = dist(floorTris[o + 2], floorTris[o + 3], floorTris[o + 4], floorTris[o + 5]);
            floorEdge[i * 3 + 2] = dist(floorTris[o + 4], floorTris[o + 5], floorTris[o], floorTris[o + 1]);
        }
        floorGrid = new SpatialGrid(fb, GRID_CELL);
        cumArea = new float[ft];
        float acc = 0;
        for (int i = 0; i < ft; i++) {
            int o = i * 6;
            acc += Math.abs((floorTris[o + 2] - floorTris[o]) * (floorTris[o + 5] - floorTris[o + 1])
                - (floorTris[o + 4] - floorTris[o]) * (floorTris[o + 3] - floorTris[o + 1])) * 0.5f;
            cumArea[i] = acc;
        }
    }

    /** O triângulo i do chão cobre o ponto? Tolera frestas de até floorTol entre pedaços do chão. */
    private boolean triContains(int i, float x, float z) {
        int o = i * 6;
        float ax = floorTris[o], az = floorTris[o + 1];
        float bx = floorTris[o + 2], bz = floorTris[o + 3];
        float cx = floorTris[o + 4], cz = floorTris[o + 5];
        float d1 = (x - bx) * (az - bz) - (ax - bx) * (z - bz); // aresta A-B
        float d2 = (x - cx) * (bz - cz) - (bx - cx) * (z - cz); // aresta B-C
        float d3 = (x - ax) * (cz - az) - (cx - ax) * (z - az); // aresta C-A
        float s = (d1 + d2 + d3) >= 0f ? 1f : -1f;              // sentido do triângulo
        return s * d1 >= -floorTol * floorEdge[i * 3]
            && s * d2 >= -floorTol * floorEdge[i * 3 + 1]
            && s * d3 >= -floorTol * floorEdge[i * 3 + 2];
    }

    /** Altura do plano do triângulo i no ponto (x, z) (modo terreno). */
    private float triHeight(int i, float x, float z) {
        int o = i * 6;
        float ax = floorTris[o], az = floorTris[o + 1];
        float bx = floorTris[o + 2], bz = floorTris[o + 3];
        float cx = floorTris[o + 4], cz = floorTris[o + 5];
        float det = (bz - cz) * (ax - cx) + (cx - bx) * (az - cz);
        if (Math.abs(det) < 1e-9f) return (floorY[i * 3] + floorY[i * 3 + 1] + floorY[i * 3 + 2]) / 3f;
        float l1 = ((bz - cz) * (x - cx) + (cx - bx) * (z - cz)) / det;
        float l2 = ((cz - az) * (x - cx) + (ax - cx) * (z - cz)) / det;
        float l3 = 1f - l1 - l2;
        l1 = Math.max(0f, Math.min(1f, l1));              // ponto na folga da tolerância: usa a borda
        l2 = Math.max(0f, Math.min(1f, l2));
        l3 = Math.max(0f, Math.min(1f, l3));
        float sum = l1 + l2 + l3;
        return (l1 * floorY[i * 3] + l2 * floorY[i * 3 + 1] + l3 * floorY[i * 3 + 2]) / sum;
    }

    /**
     * Modo terreno: altura do chão em (x, z) = o plano mais alto, entre os triângulos que cobrem o ponto, que
     * não passa de maxY. NaN se não há chão ali.
     */
    private float groundAt(float x, float z, float maxY) {
        float best = Float.NaN;
        for (int i : floorGrid.at(x, z)) {
            if (!triContains(i, x, z)) continue;
            float y = triHeight(i, x, z);
            if (y <= maxY && (Float.isNaN(best) || y > best)) best = y;
        }
        return best;
    }

    /** Altura do chão em (x, z), ou def se não há chão ali. Mapas planos: sempre 0. */
    private float groundYOr(float x, float z, float def) {
        if (!terrain) return 0f;
        float g = groundAt(x, z, Float.MAX_VALUE);
        return Float.isNaN(g) ? def : g;
    }

    /** A parede s bloqueia quem está com os pés na altura fy? (mapas planos: sempre.) */
    private boolean segActive(int s, float fy) {
        return !terrain || (wallMaxY[s] > fy + WALL_STEP_UP && wallMinY[s] < fy + BODY_HEIGHT);
    }

    /**
     * Modo terreno: descobre por onde se pode andar. Parte do ponto de início e espalha pelo chão enquanto o
     * degrau entre células vizinhas é pequeno; depois descarta os triângulos que ficaram de fora
     * (topo de corrimão, vigas sob a ponte, ilhas inalcançáveis).
     */
    private void filterTerrain() {
        int total = floorTris.length / 6;
        float minX = Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i + 1 < floorTris.length; i += 2) {
            minX = Math.min(minX, floorTris[i]);
            maxX = Math.max(maxX, floorTris[i]);
            minZ = Math.min(minZ, floorTris[i + 1]);
            maxZ = Math.max(maxZ, floorTris[i + 1]);
        }
        int cols = (int) Math.ceil((maxX - minX) / TERR_CELL) + 2, rows = (int) Math.ceil((maxZ - minZ) / TERR_CELL) + 2;
        float[] h = new float[cols * rows];
        java.util.Arrays.fill(h, Float.NaN);
        int[] queue = new int[cols * rows];
        int qh = 0, qt = 0;

        float sx = SPAWN_X, sz = SPAWN_Z;
        float g0 = groundAt(sx, sz, 3f);
        if (Float.isNaN(g0)) {                                  // (0, 0) fora do chão: começa no 1º triângulo
            sx = (floorTris[0] + floorTris[2] + floorTris[4]) / 3f;
            sz = (floorTris[1] + floorTris[3] + floorTris[5]) / 3f;
            g0 = groundAt(sx, sz, Float.MAX_VALUE);
        }
        int sc = (int) ((sx - minX) / TERR_CELL), sr = (int) ((sz - minZ) / TERR_CELL);
        h[sr * cols + sc] = g0;
        queue[qt++] = sr * cols + sc;
        while (qh < qt) {
            int c = queue[qh++];
            int cc = c % cols, cr = c / cols;
            float cur = h[c];
            for (int dr = -1; dr <= 1; dr++) {
                for (int dc = -1; dc <= 1; dc++) {
                    if (dr == 0 && dc == 0) continue;
                    int nc = cc + dc, nr = cr + dr;
                    if (nc < 0 || nr < 0 || nc >= cols || nr >= rows) continue;
                    int ni = nr * cols + nc;
                    if (!Float.isNaN(h[ni])) continue;
                    float g = groundAt(minX + (nc + 0.5f) * TERR_CELL, minZ + (nr + 0.5f) * TERR_CELL, cur + TERR_STEP);
                    if (Float.isNaN(g) || g < cur - TERR_DROP) continue;
                    h[ni] = g;
                    queue[qt++] = ni;
                }
            }
        }

        float[] keepT = new float[floorTris.length];
        float[] keepY = new float[floorY.length];
        int kept = 0;
        for (int i = 0; i < total; i++) {
            int o = i * 6;
            float ax = floorTris[o], az = floorTris[o + 1], bx = floorTris[o + 2], bz = floorTris[o + 3];
            float cx = floorTris[o + 4], cz = floorTris[o + 5];
            float ya = floorY[i * 3], yb = floorY[i * 3 + 1], yc = floorY[i * 3 + 2];
            float gx = (ax + bx + cx) / 3f, gz = (az + bz + cz) / 3f, gy = (ya + yb + yc) / 3f;
            float[][] samples = {
                {gx, gz, gy},
                {(gx + ax) / 2f, (gz + az) / 2f, (gy + ya) / 2f},
                {(gx + bx) / 2f, (gz + bz) / 2f, (gy + yb) / 2f},
                {(gx + cx) / 2f, (gz + cz) / 2f, (gy + yc) / 2f}
            };
            boolean ok = false;
            for (float[] sp : samples) {
                int c = (int) ((sp[0] - minX) / TERR_CELL), r = (int) ((sp[1] - minZ) / TERR_CELL);
                if (c < 0 || r < 0 || c >= cols || r >= rows) continue;
                float hh = h[r * cols + c];
                if (!Float.isNaN(hh) && Math.abs(hh - sp[2]) < 0.35f) {
                    ok = true;
                    break;
                }
            }
            if (!ok) continue;
            System.arraycopy(floorTris, o, keepT, kept * 6, 6);
            System.arraycopy(floorY, i * 3, keepY, kept * 3, 3);
            kept++;
        }
        System.out.printf("Terreno: %d de %d triângulos do chão são alcançáveis a pé (o resto é corrimão, viga, etc.).%n", kept, total);
        if (kept == 0) throw new IllegalStateException("Terreno sem nenhum chão alcançável a partir do ponto (0, 0).");
        floorTris = java.util.Arrays.copyOf(keepT, kept * 6);
        floorY = java.util.Arrays.copyOf(keepY, kept * 3);
        rebuildFloorGrid();
    }

    /**
     * O ponto está sobre o chão? Tolera frestas de até FLOOR_TOL entre pedaços do chão
     * (comum em mapas feitos à mão: duas placas que não encostam por centésimos de unidade).
     */
    private Level lockLow;                                   // fase atual (para o bloqueio "lockLow")

    /** O ponto cai na área bloqueada (salão da cabana: dentro do polígono, com chão baixo)? */
    private boolean inLockedArea(float x, float z) {
        Level lv = lockLow;
        if (lv == null || lv.lockPoly == null) return false;
        float[] e = lv.lockExcept;
        if (e != null && x >= e[0] && x <= e[2] && z >= e[1] && z <= e[3]) return false;
        float[] p = lv.lockPoly;
        boolean in = false;
        for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
            if ((p[i + 1] > z) != (p[j + 1] > z) && x < (p[j] - p[i]) * (z - p[i + 1]) / (p[j + 1] - p[i + 1]) + p[i]) in = !in;
        }
        if (!in) return false;
        float g = groundAt(x, z, Float.MAX_VALUE);
        return Float.isNaN(g) || g < lv.lockMinY;
    }

    private boolean inFloor(float x, float z) {
        for (int i : floorGrid.at(x, z)) {
            if (triContains(i, x, z)) return !inLockedArea(x, z);
        }
        return false;
    }

    private boolean walkable(float x, float z, float r) {
        if (!inFloor(x, z)) return false;
        if (r <= 0) return true;
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4.0;
            if (!inFloor(x + r * (float) Math.cos(a), z + r * (float) Math.sin(a))) return false;
        }
        return true;
    }

    // --- paredes -------------------------------------------------------

    /** Distância do ponto ao segmento de parede i. */
    private float distToWall(int i, float x, float z) {
        int o = i * 4;
        float ax = wallSegs[o], az = wallSegs[o + 1];
        float abx = wallSegs[o + 2] - ax, abz = wallSegs[o + 3] - az;
        float len2 = abx * abx + abz * abz;
        float t = len2 > 1e-9f ? ((x - ax) * abx + (z - az) * abz) / len2 : 0f;
        t = Math.max(0f, Math.min(1f, t));
        float dx = x - (ax + abx * t), dz = z - (az + abz * t);
        return (float) Math.sqrt(dx * dx + dz * dz);
    }

    /** Texto do F3: o que está segurando a jogadora (parede mais perto, chão logo à frente). */
    private String collisionDebug() {
        float best = 99f; int bi = -1;
        float fy = terrain ? feetY : 0f;
        for (int i = 0; i < wallSegs.length / 4; i++) {
            if (!segActive(i, fy)) continue;
            float d = distToWall(i, px, pz);
            if (d < best) { best = d; bi = i; }
        }
        float fxp = px + (float) Math.sin(yaw) * 1.0f, fzp = pz - (float) Math.cos(yaw) * 1.0f;
        float gAhead = groundYOr(fxp, fzp, Float.NaN);
        String ahead = Float.isNaN(gAhead) ? "SEM CHÃO" : String.format(java.util.Locale.ROOT, "chão y %.2f", gAhead);
        String wall = bi < 0 ? "nenhuma" : String.format(java.util.Locale.ROOT, "%.2f m (altura %.1f a %.1f)", best, wallMinY[bi], wallMaxY[bi]);
        return "Parede mais perto: " + wall + "   À frente (1 m): " + ahead;
    }

    /** Há alguma parede a menos de r do ponto? */
    private boolean nearWall(float x, float z, float r) {
        if (wallSegs.length == 0) return false;
        float fy = terrain ? groundYOr(x, z, 0f) : 0f;
        int n = wallGrid.query(x - r, z - r, x + r, z + r, wallBuf);
        for (int k = 0; k < n; k++) {
            if (!segActive(wallBuf[k], fy)) continue;
            if (distToWall(wallBuf[k], x, z) < r) return true;
        }
        return false;
    }

    /** Empurra a posição p ({x, z}) para fora de qualquer parede mais perto que r. */
    private void pushOutOfWalls(float[] p, float r) {
        pushOutOfWalls(p, r, Float.NaN, Float.NaN);
    }

    /**
     * Igual à de cima, mas com a posição anterior (rx, rz): o lado de fora de cada parede é o lado onde a jogadora estava.
     * Assim um passo que cruza a parede (começou colada nela, na quina de uma caixa) volta para fora em vez de ser empurrado
     * para dentro, e objetos sólidos como a Picape nunca deixam entrar.
     */
    private void pushOutOfWalls(float[] p, float r, float rx, float rz) {
        if (wallSegs.length == 0) return;
        boolean hasRef = !Float.isNaN(rx);
        float fy = terrain ? groundYOr(p[0], p[1], 0f) : 0f;
        for (int iter = 0; iter < 4; iter++) {
            int n = wallGrid.query(p[0] - r, p[1] - r, p[0] + r, p[1] + r, wallBuf);
            boolean any = false;
            for (int k = 0; k < n; k++) {
                if (!segActive(wallBuf[k], fy)) continue;
                int o = wallBuf[k] * 4;
                float ax = wallSegs[o], az = wallSegs[o + 1];
                float abx = wallSegs[o + 2] - ax, abz = wallSegs[o + 3] - az;
                float len2 = abx * abx + abz * abz;
                float t = len2 > 1e-9f ? ((p[0] - ax) * abx + (p[1] - az) * abz) / len2 : 0f;
                if (hasRef && t > 0f && t < 1f) {
                    float l = (float) Math.sqrt(len2);
                    float ux = -abz / l, uz = abx / l;                         // normal unitária da parede
                    float sref = (rx - ax) * ux + (rz - az) * uz;              // de que lado a jogadora estava
                    float tref = ((rx - ax) * abx + (rz - az) * abz) / len2;   // e se estava ao lado do trecho (não além da ponta)
                    if (tref > 0f && tref < 1f && Math.abs(sref) > 1e-4f) {
                        if (sref < 0f) { ux = -ux; uz = -uz; }
                        float sd = (p[0] - ax) * ux + (p[1] - az) * uz;       // distância com sinal (negativa = atravessou)
                        if (sd < r) {
                            p[0] += ux * (r - sd);
                            p[1] += uz * (r - sd);
                            any = true;
                        }
                        continue;
                    }
                }
                t = Math.max(0f, Math.min(1f, t));
                float dx = p[0] - (ax + abx * t), dz = p[1] - (az + abz * t);
                float d2 = dx * dx + dz * dz;
                if (d2 >= r * r) continue;
                float d = (float) Math.sqrt(d2);
                float nx, nz;
                if (d > 1e-5f) {
                    nx = dx / d;
                    nz = dz / d;
                } else {
                    float l = (float) Math.sqrt(len2);
                    nx = l > 1e-6f ? -abz / l : 1f;
                    nz = l > 1e-6f ? abx / l : 0f;
                }
                p[0] += nx * (r - d);
                p[1] += nz * (r - d);
                any = true;
            }
            if (!any) break;
        }
    }

    private static boolean segmentsIntersect(float ax, float az, float bx, float bz,
                                             float cx, float cz, float dx, float dz) {
        float d1 = (dx - cx) * (az - cz) - (dz - cz) * (ax - cx);
        float d2 = (dx - cx) * (bz - cz) - (dz - cz) * (bx - cx);
        float d3 = (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
        float d4 = (bx - ax) * (dz - az) - (bz - az) * (dx - ax);
        return ((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0));
    }

    private boolean wallBlocksRay(float x0, float z0, float x1, float z1) {
        if (wallSegs.length == 0) return false;
        float fy = terrain ? Math.min(groundYOr(x0, z0, 0f), groundYOr(x1, z1, 0f)) : 0f;
        int n = wallGrid.query(Math.min(x0, x1), Math.min(z0, z1), Math.max(x0, x1), Math.max(z0, z1), wallBuf);
        for (int k = 0; k < n; k++) {
            int o = wallBuf[k] * 4;
            if (!segActive(wallBuf[k], fy)) continue;
            if (wallTop[wallBuf[k]] < LOS_MIN_HEIGHT) continue; // objeto baixo (vaso, cadeira): dá para ver por cima
            if (segmentsIntersect(x0, z0, x1, z1, wallSegs[o], wallSegs[o + 1], wallSegs[o + 2], wallSegs[o + 3])) {
                return true;
            }
        }
        return false;
    }

    /** Há uma parede alta (4 m) entre os dois pontos? Serve para não desenhar o que está atrás dela. */
    private boolean occluderBlocks(float x0, float z0, float x1, float z1) {
        if (wallSegs.length == 0) return false;
        int n = wallGrid.query(Math.min(x0, x1), Math.min(z0, z1), Math.max(x0, x1), Math.max(z0, z1), wallBuf);
        for (int k = 0; k < n; k++) {
            int i = wallBuf[k];
            if (wallTop[i] < OCCLUDER_MIN_HEIGHT) continue;
            int o = i * 4;
            if (segmentsIntersect(x0, z0, x1, z1, wallSegs[o], wallSegs[o + 1], wallSegs[o + 2], wallSegs[o + 3])) return true;
        }
        return false;
    }

    private boolean hasLineOfSight(float x0, float z0, float x1, float z1) {
        if (wallBlocksRay(x0, z0, x1, z1)) return false;
        if (terrain) return true;                       // ao ar livre dá para ver por cima de buracos e rios
        float d = dist(x0, z0, x1, z1);
        int steps = (int) Math.ceil(d / 0.4f);
        for (int i = 1; i < steps; i++) {
            float t = i / (float) steps;
            if (!inFloor(x0 + (x1 - x0) * t, z0 + (z1 - z0) * t)) return false;
        }
        return true;
    }

    private float[] randomFloorPoint() {
        float total = cumArea[cumArea.length - 1];
        float r = rnd.nextFloat() * total;
        int i = 0;
        while (i < cumArea.length - 1 && cumArea[i] < r) i++;
        int o = i * 6;
        float u = (float) Math.sqrt(rnd.nextFloat());
        float v = rnd.nextFloat();
        float x = (1 - u) * floorTris[o] + u * (1 - v) * floorTris[o + 2] + u * v * floorTris[o + 4];
        float z = (1 - u) * floorTris[o + 1] + u * (1 - v) * floorTris[o + 3] + u * v * floorTris[o + 5];
        return new float[] {x, z};
    }

    private static float dist(float x0, float z0, float x1, float z1) {
        float dx = x1 - x0, dz = z1 - z0;
        return (float) Math.sqrt(dx * dx + dz * dz);
    }

    // ------------------------------------------------------------------
    // Monstro
    // ------------------------------------------------------------------

    private boolean isSeenFrom(float x, float z) {
        float dx = x - px, dz = z - pz;
        float d = (float) Math.sqrt(dx * dx + dz * dz);
        if (d < 0.001f) return true;
        if (d > FOG_END * 0.85f) return false; // além da névoa não dá para ver
        float fx = (float) Math.sin(yaw), fz = (float) -Math.cos(yaw);
        float dot = (dx * fx + dz * fz) / d;
        return dot > 0.5f && hasLineOfSight(px, pz, x, z);
    }

    // ------------------------------------------------------------------
    // Navegação do monstro: grade sobre o chão + busca em largura a partir do jogador.
    // Assim ele contorna paredes e segue pelos corredores em vez de andar em linha reta.
    // ------------------------------------------------------------------

    private int navIndex(float x, float z) {
        int c = (int) Math.floor((x - navMinX) / NAV_CELL);
        int r = (int) Math.floor((z - navMinZ) / NAV_CELL);
        if (c < 0 || r < 0 || c >= navCols || r >= navRows) return -1;
        return r * navCols + c;
    }

    private float navCenterX(int i) {
        return navMinX + (i % navCols + 0.5f) * NAV_CELL;
    }

    private float navCenterZ(int i) {
        return navMinZ + (i / navCols + 0.5f) * NAV_CELL;
    }

    private void buildNav() {
        float minX = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i + 1 < floorTris.length; i += 2) {
            minX = Math.min(minX, floorTris[i]);
            maxX = Math.max(maxX, floorTris[i]);
            minZ = Math.min(minZ, floorTris[i + 1]);
            maxZ = Math.max(maxZ, floorTris[i + 1]);
        }
        navMinX = minX;
        navMinZ = minZ;
        navCols = (int) Math.ceil((maxX - minX) / NAV_CELL) + 1;
        navRows = (int) Math.ceil((maxZ - minZ) / NAV_CELL) + 1;
        int n = navCols * navRows;
        navOk = new boolean[n];
        navDist = new int[n];
        navQueue = new int[n];
        navEdge = new byte[n];
        for (int i = 0; i < n; i++) {
            float x = navCenterX(i), z = navCenterZ(i);
            navOk[i] = walkable(x, z, 0.2f) && !nearWall(x, z, NAV_CLEAR);
            navDist[i] = -1;
        }
        // só liga duas células se o trecho entre elas tem folga das paredes (nada de roçar em quinas)
        for (int i = 0; i < n; i++) {
            if (!navOk[i]) continue;
            int c = i % navCols, r = i / navCols;
            for (int k = 0; k < 8; k++) {
                int nc = c + NAV_DC[k], nr = r + NAV_DR[k];
                if (nc < 0 || nr < 0 || nc >= navCols || nr >= navRows) continue;
                int ni = nr * navCols + nc;
                if (!navOk[ni]) continue;
                if (NAV_DC[k] != 0 && NAV_DR[k] != 0 && (!navOk[r * navCols + nc] || !navOk[nr * navCols + c])) continue;
                if (!straightClear(navCenterX(i), navCenterZ(i), navCenterX(ni), navCenterZ(ni))) continue;
                navEdge[i] |= (byte) (1 << k);
            }
        }
    }

    /** Célula livre mais próxima do ponto (ou -1). */
    private int navNearestOk(float x, float z) {
        int idx = navIndex(x, z);
        if (idx >= 0 && navOk[idx]) return idx;
        int c0 = (int) Math.floor((x - navMinX) / NAV_CELL);
        int r0 = (int) Math.floor((z - navMinZ) / NAV_CELL);
        for (int rad = 1; rad <= 4; rad++) {
            int best = -1;
            float bestD = Float.MAX_VALUE;
            for (int dr = -rad; dr <= rad; dr++) {
                for (int dc = -rad; dc <= rad; dc++) {
                    if (Math.max(Math.abs(dr), Math.abs(dc)) != rad) continue;
                    int c = c0 + dc, r = r0 + dr;
                    if (c < 0 || r < 0 || c >= navCols || r >= navRows) continue;
                    int i = r * navCols + c;
                    if (!navOk[i]) continue;
                    float d = dist(navCenterX(i), navCenterZ(i), x, z);
                    if (d < bestD) {
                        bestD = d;
                        best = i;
                    }
                }
            }
            if (best >= 0) return best;
        }
        return -1;
    }

    /** Preenche navDist com o número de passos de cada célula até o jogador. */
    private void computeFlow() {
        java.util.Arrays.fill(navDist, -1);
        int src = navNearestOk(px, pz);
        if (src < 0) return;
        int head = 0, tail = 0;
        navQueue[tail++] = src;
        navDist[src] = 0;
        while (head < tail) {
            int cur = navQueue[head++];
            int cc = cur % navCols, cr = cur / navCols;
            for (int k = 0; k < 8; k++) {
                if ((navEdge[cur] & (1 << k)) == 0) continue;
                int ni = (cr + NAV_DR[k]) * navCols + (cc + NAV_DC[k]);
                if (navDist[ni] >= 0) continue;
                navDist[ni] = navDist[cur] + 1;
                navQueue[tail++] = ni;
            }
        }
    }

    /** O trecho reto entre os dois pontos está livre, com folga das paredes? */
    private boolean straightClear(float x0, float z0, float x1, float z1) {
        float d = dist(x0, z0, x1, z1);
        int steps = Math.max(1, (int) Math.ceil(d / 0.25f));
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            float x = x0 + (x1 - x0) * t, z = z0 + (z1 - z0) * t;
            if (!inFloor(x, z) || nearWall(x, z, NAV_CLEAR)) return false;
        }
        return true;
    }

    /**
     * Calcula a direção (vetor unitário x,z) que o monstro deve seguir. Falso se não houver caminho.
     * Segue o caminho da busca em largura, mas mira no ponto mais distante dele que dá para alcançar
     * em linha reta com folga das paredes: o movimento fica suave e não roça nas quinas.
     */
    private boolean monsterHeading(float[] out) {
        float dxp = px - mx, dzp = pz - mz;
        float d = (float) Math.sqrt(dxp * dxp + dzp * dzp);
        if (d < 0.001f) return false;

        // caminho reto livre: vai direto
        if (d < 8f && straightClear(mx, mz, px, pz)) {
            out[0] = dxp / d;
            out[1] = dzp / d;
            return true;
        }

        int cur = navNearestOk(mx, mz);
        if (cur < 0 || navDist[cur] < 0) return false;

        int target = -1, first = -1, c = cur;
        if (dist(mx, mz, navCenterX(c), navCenterZ(c)) > 0.1f && straightClear(mx, mz, navCenterX(c), navCenterZ(c))) {
            target = c;
        }
        for (int step = 0; step < NAV_LOOKAHEAD && navDist[c] > 0; step++) {
            int cc = c % navCols, cr = c / navCols;
            int next = -1, bestD = navDist[c];
            for (int k = 0; k < 8; k++) {
                if ((navEdge[c] & (1 << k)) == 0) continue;
                int ni = (cr + NAV_DR[k]) * navCols + (cc + NAV_DC[k]);
                if (navDist[ni] >= 0 && navDist[ni] < bestD) {
                    bestD = navDist[ni];
                    next = ni;
                }
            }
            if (next < 0) break;
            c = next;
            if (first < 0) first = c;
            if (straightClear(mx, mz, navCenterX(c), navCenterZ(c))) target = c;
        }
        if (target < 0) target = first >= 0 ? first : cur;

        float tx = navCenterX(target) - mx, tz = navCenterZ(target) - mz;
        float td = (float) Math.sqrt(tx * tx + tz * tz);
        if (td < 0.02f) { // já está no centro da última célula: vai para o jogador
            out[0] = dxp / d;
            out[1] = dzp / d;
            return true;
        }
        out[0] = tx / td;
        out[1] = tz / td;
        return true;
    }

    // ------------------------------------------------------------------
    // Monstro: surge longe da vista, persegue, some na névoa e reaparece
    // ------------------------------------------------------------------

    private final float[] tmpDir = new float[2];
    private final float[] tmpPos = new float[2];

    private void hideMonster(float seconds) {
        endSaraFire();
        if (monsterActive && monsterFade > 0.3f) {                // some em fumaça, não de uma vez
            vanishT = VANISH_TIME * monsterFade;
            fx.emit(mx, groundYOr(mx, mz, 0f), mz, 0.5f, MONSTER_HEIGHT * 0.95f, 14, 6);
        }
        monsterActive = false;
        monsterTimer = seconds;
        monsterVisible = false;
        monsterDist = 999f;
        monsterSpeed = 0f;
        stuckTimer = 0f;
        monsterAttacking = false;
        monsterSlowTimer = 0f;
    }

    /** Faz o monstro surgir num ponto aleatório do mapa que o jogador não esteja vendo. */
    private void spawnMonster() {
        spawnMonster(false);
    }

    /** wantVisible: surge à vista do jogador (primeiros 900 testes), para a cena da 1ª página. */
    private void spawnMonster(boolean wantVisible) {
        computeFlow();
        navTimer = 0.25f;
        for (int tries = 0; tries < 1800; tries++) {
            // depois de 900 tentativas sem achar (sala com saídas distantes), aceita um ponto mais perto e um caminho mais longo
            boolean relaxed = tries >= 900;
            boolean showUp = wantVisible && !relaxed;
            float minD = relaxed ? SPAWN_MIN_DIST * 0.6f : (showUp ? 7f : SPAWN_MIN_DIST);
            float maxD = relaxed ? DESPAWN_DIST - 1f : (showUp ? 13f : SPAWN_MAX_DIST);
            float maxPath = relaxed ? SPAWN_MAX_PATH * 1.6f : SPAWN_MAX_PATH;
            float[] p = randomFloorPoint();
            float d = dist(p[0], p[1], px, pz);
            if (d < minD || d > maxD) continue;
            if (!walkable(p[0], p[1], 0.5f) || nearWall(p[0], p[1], 0.8f)) continue;
            int ni = navIndex(p[0], p[1]);
            if (ni < 0 || !navOk[ni] || navDist[ni] < 0) continue; // precisa conseguir chegar até o jogador
            if (navDist[ni] * NAV_CELL > maxPath) continue;  // e por um caminho curto (não surge do outro lado de um desvio enorme)
            if (showUp ? !isSeenFrom(p[0], p[1]) : isSeenFrom(p[0], p[1])) continue;   // normal: nunca surge na sua frente
            encounterSpawned = false;
            placeMonster(p[0], p[1]);
            return;
        }
        monsterActive = false;
        monsterTimer = 2f; // não achou um bom lugar, tenta de novo em 2 s
    }

    /** Aparecer/sumir em fumaça: avança o efeito e solta as partículas. */
    private void updateMonsterFx(float dt) {
        boolean appearing = monsterActive && monsterFade < 1f;
        boolean vanishing = !monsterActive && vanishT > 0f;
        if (appearing) monsterFade = Math.min(1f, monsterFade + dt / APPEAR_TIME);
        if (vanishing) vanishT = Math.max(0f, vanishT - dt);
        if (appearing || vanishing) {
            fxSmokeAcc += FX_SMOKE_RATE * dt;
            fxFlyAcc += FX_FLY_RATE * dt;
            int sm = (int) fxSmokeAcc, fl = (int) fxFlyAcc;
            fxSmokeAcc -= sm;
            fxFlyAcc -= fl;
            if (sm + fl > 0) fx.emit(mx, groundYOr(mx, mz, 0f), mz, 0.45f, MONSTER_HEIGHT * 0.95f, sm, fl);
        }
        fx.update(dt);
    }

    /** Coloca o monstro (ativo, de frente para a jogadora) no ponto dado. */
    private void placeMonster(float x, float z) {
        if (monsterActive && monsterFade > 0.3f) fx.emit(mx, groundYOr(mx, mz, 0f), mz, 0.5f, MONSTER_HEIGHT * 0.95f, 12, 5);   // sai da fumaça de onde estava
        mx = x;
        mz = z;
        monsterFade = 0f;                           // e se forma da fumaça no novo lugar
        vanishT = 0f;
        fx.emit(mx, groundYOr(mx, mz, 0f), mz, 0.5f, MONSTER_HEIGHT * 0.95f, 16, 7);
        monsterYaw = (float) Math.atan2(px - mx, pz - mz);
        monsterActive = true;
        monsterSpeed = 0f;
        stuckTimer = 0f;
        monsterAttacking = false;
        monsterSlowTimer = 0f;
        monsterAge = 0f;
        animCur = animPrev = MonsterModel.IDLE;
        animCurPhase = animPrevPhase = 0f;
        animFade = 1f;
    }

    /** O ponto está dentro de algum retângulo "avoidPages" da fase (com folga de margin metros)? */
    private boolean inAvoidRect(Level lv, float x, float z, float margin) {
        for (float[] r : lv.avoidPages) {
            if (x >= r[0] - margin && x <= r[2] + margin && z >= r[1] - margin && z <= r[3] + margin) return true;
        }
        return false;
    }

    /** Ponto livre e alcançável a pé mais perto de (x, z): serve para a página fixa (ex.: no meio da cabana). */
    /** Ponto do isqueiro: o mais perto de (x, z) que seja chão alcançável (aceita lugares estreitos como a salinha). */
    private float[] findLighterSpot(float x, float z) {
        for (float r = 0f; r <= 3f; r += 0.25f) {
            int steps = r == 0f ? 1 : Math.max(8, (int) (r * 8));
            for (int k = 0; k < steps; k++) {
                double a = k * 2 * Math.PI / steps;
                float cx = x + r * (float) Math.cos(a), cz = z + r * (float) Math.sin(a);
                if (!walkable(cx, cz, 0.3f) || nearWall(cx, cz, 0.4f)) continue;
                int ni = navIndex(cx, cz);
                if (ni < 0 || navDist[ni] < 0) continue;
                return new float[] {cx, cz};
            }
        }
        return findPageSpot(x, z, 25f);
    }

    private float[] findPageSpot(float x, float z) {
        return findPageSpot(x, z, 6f);
    }

    private float[] findPageSpot(float x, float z, float maxR) {
        for (float r = 0f; r <= maxR; r += 0.5f) {
            int steps = r == 0f ? 1 : Math.max(8, (int) (r * 8));
            for (int k = 0; k < steps; k++) {
                double a = k * 2 * Math.PI / steps;
                float cx = x + r * (float) Math.cos(a), cz = z + r * (float) Math.sin(a);
                if (!walkable(cx, cz, 0.6f) || nearWall(cx, cz, 0.9f)) continue;
                int ni = navIndex(cx, cz);
                if (ni < 0 || navDist[ni] < 0) continue;
                return new float[] {cx, cz};
            }
        }
        return null;
    }

    /** O chão ao redor de (x, z) é plano (dentro de tol) e livre até o raio r? */
    private boolean isOpenFlat(float x, float z, float r, float tol) {
        float h0 = groundYOr(x, z, Float.NaN);
        if (Float.isNaN(h0)) return false;
        for (int k = 0; k < 12; k++) {
            double a = k * Math.PI / 6.0;
            for (float rr : new float[] {r * 0.5f, r}) {
                float cx = x + rr * (float) Math.cos(a), cz = z + rr * (float) Math.sin(a);
                float h = groundYOr(cx, cz, Float.NaN);
                if (Float.isNaN(h) || Math.abs(h - h0) > tol) return false;
                if (!walkable(cx, cz, 0.5f)) return false;
            }
        }
        return true;
    }

    /**
     * Faz surgir a última página (fases com lastPageLate): fora das áreas evitadas, longe da jogadora, em chão plano e
     * aberto, para a Sara poder aparecer à frente dela sem problemas. Se não houver lugar assim, relaxa os critérios.
     */
    private void placeLatePage() {
        Level lv = LEVELS[levelIndex];
        computeFlow();
        float[] best = null;
        if (!Float.isNaN(lv.lateX)) {
            best = findPageSpot(lv.lateX, lv.lateZ, 8f);
            if (best == null) System.err.println("Aviso: o ponto fixo da última página (" + lv.lateX + ", " + lv.lateZ + ") não tem chão livre; sorteada.");
        }
        for (int pass = 0; pass < 4 && best == null; pass++) {
            float openR = new float[] {5f, 4f, 3f, 1.5f}[pass];
            float tol = new float[] {0.20f, 0.35f, 0.6f, 1.0f}[pass];
            float minFromPlayer = pass < 2 ? 18f : 9f;
            for (int tries = 0; tries < 4000; tries++) {
                float[] p = randomFloorPoint();
                if (dist(p[0], p[1], px, pz) < minFromPlayer) continue;
                if (inAvoidRect(lv, p[0], p[1], 3f)) continue;
                if (!walkable(p[0], p[1], 0.6f) || nearWall(p[0], p[1], openR)) continue;
                int ni = navIndex(p[0], p[1]);
                if (ni < 0 || navDist[ni] < 0) continue;
                if (!isOpenFlat(p[0], p[1], openR, tol)) continue;
                best = p;
                break;
            }
        }
        if (best == null) {
            System.err.println("Aviso: sem lugar plano e aberto para a última página; usando um ponto livre qualquer.");
            for (int tries = 0; tries < 4000 && best == null; tries++) {
                float[] p = randomFloorPoint();
                int ni = navIndex(p[0], p[1]);
                if (dist(p[0], p[1], px, pz) > 8f && !inAvoidRect(lv, p[0], p[1], 0f) && walkable(p[0], p[1], 0.6f)
                    && !nearWall(p[0], p[1], 0.9f) && ni >= 0 && navDist[ni] >= 0) best = p;
            }
        }
        if (best == null) best = new float[] {px + 8f, pz};
        pages.add(best);
        latePending = false;
    }

    /** Ponto de chão livre mais perto de (x, z), para a 1ª página. */
    private float[] findEncounterPage(float x, float z) {
        for (float r = 0f; r <= 5f; r += 0.5f) {
            int steps = r == 0f ? 1 : Math.max(8, (int) (r * 8));
            for (int k = 0; k < steps; k++) {
                double a = k * 2 * Math.PI / steps;
                float cx = x + r * (float) Math.cos(a), cz = z + r * (float) Math.sin(a);
                if (walkable(cx, cz, 0.6f) && !nearWall(cx, cz, 0.9f)) return new float[] {cx, cz};
            }
        }
        return null;
    }

    /** Espaço livre à frente (m) andando de (x, z) na direção +Z (dirZ = 1) ou -Z (dirZ = -1). */
    private float freeRunZ(float x, float z, float dirZ) {
        float d = 0f;
        while (d < ENCOUNTER_MAX_DIST + 2f) {
            float nz = z + dirZ * (d + 0.1f);
            if (!walkable(x, nz, 0.5f) || nearWall(x, nz, 0.5f)) break;
            d += 0.1f;
        }
        return d;
    }

    /**
     * Encontro marcado: a Sara surge de frente para a jogadora, na direção em que ela olha ao longo do eixo Z
     * (olhando para -Z ela vem de baixo no desenho do mapa; olhando para +Z, de cima), dentro do campo de visão.
     */
    private boolean tryEncounterSpawn(float dirZ) {
        Level lv = LEVELS[levelIndex];
        computeFlow();
        float[] lanes = {px, (px + lv.encX) / 2f, lv.encX};
        for (float x : lanes) {
            float free = freeRunZ(x, pz, dirZ);
            for (float d = Math.min(ENCOUNTER_MAX_DIST, free - 0.2f); d >= ENCOUNTER_MIN_DIST; d -= 0.5f) {
                float sz = pz + dirZ * d;
                if (!walkable(x, sz, 0.5f) || nearWall(x, sz, 0.6f)) continue;
                int ni = navIndex(x, sz);
                if (ni < 0 || !navOk[ni] || navDist[ni] < 0) continue;
                if (!isSeenFrom(x, sz)) continue;
                encounterSpawned = true;
                placeMonster(x, sz);
                return true;
            }
        }
        return false;
    }

    /** Espera a jogadora olhar ao longo da sala (eixo Z) e então faz a Sara surgir à frente dela. */
    private void updateEncounter(float dt) {
        encounterT += dt;
        float fz = -(float) Math.cos(yaw);
        boolean timeout = encounterT > ENCOUNTER_WAIT;
        Level lv = LEVELS[levelIndex];
        boolean inRoom = dist(px, pz, lv.encX, lv.encZ) < 9f;       // só vale se ela ainda está na sala
        if ((Math.abs(fz) >= 0.62f && inRoom) || timeout) {
            if (tryEncounterSpawn(fz >= 0f ? 1f : -1f)) {
                encounterPending = false;
                return;
            }
            if (timeout) {                              // não deu: surge do jeito normal (à vista, andando devagar)
                encounterPending = false;
                spawnMonster(true);
            }
        }
    }

    /** Anda um passo em direção ao jogador. Devolve a distância realmente percorrida. */
    private float chaseStep(float dt, float speed) {
        navTimer -= dt;
        if (navTimer <= 0f) {
            computeFlow();
            navTimer = 0.25f;
        }
        if (!monsterHeading(tmpDir)) return 0f;

        float step = speed * dt;
        tmpPos[0] = mx + tmpDir[0] * step;
        tmpPos[1] = mz + tmpDir[1] * step;
        pushOutOfWalls(tmpPos, MONSTER_RADIUS);
        float moved = 0f;
        if (inFloor(tmpPos[0], tmpPos[1])) {
            moved = dist(mx, mz, tmpPos[0], tmpPos[1]);
            mx = tmpPos[0];
            mz = tmpPos[1];
        }

        // vira suavemente para o lado em que está andando
        float target = (float) Math.atan2(tmpDir[0], tmpDir[1]);
        float diff = target - monsterYaw;
        diff = (float) Math.atan2(Math.sin(diff), Math.cos(diff));
        float maxTurn = 7f * dt;
        monsterYaw += Math.max(-maxTurn, Math.min(maxTurn, diff));
        return moved;
    }

    private float clipRate(int clip) {
        if (clip == MonsterModel.WALK) return Math.max(0.25f, Math.min(2.0f, monsterSpeed / WALK_CLIP_SPEED));
        if (clip == MonsterModel.RUN) return Math.max(0.6f, Math.min(1.6f, monsterSpeed / RUN_CLIP_SPEED));
        return 1f;
    }

    /** O ataque toca uma vez só (não repete); os outros clipes são cíclicos. */
    private float advancePhase(int clip, float phase, float dt) {
        float p = phase + dt * clipRate(clip) / monsterModel.duration(clip);
        if (clip == MonsterModel.ATTACK) return Math.min(0.999f, p);
        return p - (float) Math.floor(p);
    }

    private boolean hasAttackClip() {
        return monsterModel != null && monsterModel.clipCount() > MonsterModel.ATTACK;
    }

    private float attackDuration() {
        return hasAttackClip() ? monsterModel.duration(MonsterModel.ATTACK) : ATTACK_FALLBACK_TIME;
    }

    private void updateMonsterAnim(float dt) {
        if (monsterModel == null) return;
        int want = (monsterAttacking || saraSnuffing) && hasAttackClip() ? MonsterModel.ATTACK
            : monsterSpeed < 0.6f ? MonsterModel.IDLE
            : monsterSpeed < RUN_ANIM_SPEED ? MonsterModel.WALK : MonsterModel.RUN;
        float fadeTime = 0.3f;
        if (want != animCur) {
            animPrev = animCur;
            animPrevPhase = animCurPhase;
            animCur = want;
            animFade = 0f;
            // andar <-> correr: as pernas continuam no mesmo ponto do passo
            boolean locomotion = (animPrev == MonsterModel.WALK || animPrev == MonsterModel.RUN)
                && (want == MonsterModel.WALK || want == MonsterModel.RUN);
            animCurPhase = locomotion ? animPrevPhase : 0f;
        }
        if (animCur == MonsterModel.ATTACK) fadeTime = 0.12f; // o golpe começa rápido
        animCurPhase = advancePhase(animCur, animCurPhase, dt);
        animPrevPhase = advancePhase(animPrev, animPrevPhase, dt);
        if (animFade < 1f) animFade = Math.min(1f, animFade + dt / fadeTime);
    }

    /** Tira vida do jogador (1 a 3 pontos) e liga o efeito vermelho. */
    private void damagePlayer() {
        sfx.play("Sara_Hit");
        hurtPlayer(DAMAGE_MIN + rnd.nextInt(DAMAGE_MAX - DAMAGE_MIN + 1));
    }

    /** Tira vida da jogadora (golpe da Sara ou fogo), com o grito da Amanda. */
    private void hurtPlayer(int dmg) {
        sfx.play("Amanda_Damage");
        health -= dmg;
        hurtFlash = 1f;
        regenTimer = 0f;
        if (health <= 0f) {
            health = 0f;
            state = State.DEAD;
            deadAt = glfwGetTime();
            sfx.setLoop(null, 0f);
        }
    }

    private void turnMonsterToPlayer(float dt) {
        float target = (float) Math.atan2(px - mx, pz - mz);
        float diff = target - monsterYaw;
        diff = (float) Math.atan2(Math.sin(diff), Math.cos(diff));
        float maxTurn = 7f * dt;
        monsterYaw += Math.max(-maxTurn, Math.min(maxTurn, diff));
    }

    private void updateMonster(float dt) {
        hitCooldown = Math.max(0f, hitCooldown - dt);

        // escondido: espera o tempo e reaparece (mas só depois da primeira página)
        if (!monsterActive) {
            monsterVisible = false;
            monsterDist = 999f;
            if (finalScene) {                           // a Sara da cena final ainda não surgiu: não deixa a fase travada
                monsterIntroT += dt;
                if (monsterIntroT > 12f) {
                    if (!triggerEvent("fim")) state = State.WON;
                    return;
                }
            }
            if (collected < MONSTER_MIN_PAGES && !LEVELS[levelIndex].monsterFromStart) return;
            if (encounterPending) {
                updateEncounter(dt);
                return;
            }
            monsterTimer -= dt;
            if (monsterTimer <= 0f) spawnMonster(monsterIntro);
            return;
        }

        monsterSlowTimer = Math.max(0f, monsterSlowTimer - dt);
        monsterNoAttackT = Math.max(0f, monsterNoAttackT - dt);
        monsterAge += dt;
        monsterDist = dist(mx, mz, px, pz);
        monsterVisible = isSeenFrom(mx, mz);

        // velocidade de perseguição: sempre menor que o jogador correndo; lenta depois de acertar
        float speed = Math.min(MONSTER_MAX_SPEED, MONSTER_BASE_SPEED + MONSTER_SPEED_PER_PAGE * collected);
        if (monsterSlowTimer > 0f || monsterIntro) speed *= MONSTER_SLOW_FACTOR;

        // o fogo da jogadora: se ela o vê, vai bater nele até apagar (e não persegue ninguém enquanto isso)
        if (!fires.isEmpty() || saraFire != null) {
            if (saraFireStep(dt)) {
                stuckTimer = 0f;
                return;
            }
        } else if (saraSnuffing) {
            endSaraFire();
        }

        // começa o ataque quando está perto
        if (!monsterAttacking && !monsterIntro && monsterNoAttackT <= 0f && monsterDist < ATTACK_RANGE && hitCooldown <= 0f && state == State.PLAYING) {
            monsterAttacking = true;
            attackT = 0f;
            attackHitDone = false;
        }

        float moved = 0f;
        // no encontro marcado ela surge parada, olhando para a jogadora, até o diálogo começar
        boolean frozen = (FREEZE_WHEN_SEEN && monsterVisible) || (monsterIntro && encounterSpawned);
        if (monsterAttacking) {
            // parada, só vira para o jogador enquanto golpeia
            turnMonsterToPlayer(dt);
            float dur = attackDuration();
            attackT += dt;
            if (!attackHitDone && attackT >= dur * ATTACK_HIT_PHASE) {
                attackHitDone = true;
                if (dist(mx, mz, px, pz) <= ATTACK_REACH) {
                    damagePlayer();
                    monsterSlowTimer = MONSTER_SLOW_TIME; // acertou: fica lenta por 10 s
                }
            }
            if (attackT >= dur || state != State.PLAYING) {
                monsterAttacking = false;
                hitCooldown = HIT_COOLDOWN;
            }
        } else if (!frozen) {
            moved = chaseStep(dt, speed);
        }

        float measured = dt > 0f ? moved / dt : 0f;
        monsterSpeed += (measured - monsterSpeed) * Math.min(1f, dt * 8f);
        updateMonsterAnim(dt);

        // cena da 1ª página: ela caminha devagar até você; depois de ser vista por um tempo, o diálogo começa
        if (monsterIntro) {
            monsterIntroT += dt;
            if (monsterVisible) monsterSeenT += dt;
            boolean start = encounterSpawned
                ? (monsterSeenT >= ENCOUNTER_SEEN_TIME || monsterIntroT > 6f)
                : (monsterSeenT >= INTRO_SEEN_TIME || monsterDist < 5f || (monsterIntroT > 15f && monsterDist < DESPAWN_DIST - 4f));
            if (start) {
                if (!triggerEvent(finalScene ? "fim" : "pagina " + MONSTER_MIN_PAGES)) {
                    monsterIntro = false;
                    pagesUnlocked = true;
                    if (finalScene) state = State.WON;
                }
                return;
            }
        }

        // preso por muito tempo: reaparece em outro lugar
        // (colada no jogador esperando o próximo golpe não conta como preso)
        if (!frozen && !monsterAttacking && monsterDist > ATTACK_RANGE + 1f && measured < speed * 0.25f) stuckTimer += dt;
        else stuckTimer = 0f;
        if (stuckTimer > 3.5f) {
            spawnMonster(monsterIntro);
            if (!monsterActive) return;
        }

        monsterDist = dist(mx, mz, px, pz);

        // o jogador se afastou: o monstro some na névoa e volta daqui a 30 s ~ 1 min 30
        if (monsterDist > DESPAWN_DIST && monsterAge > DESPAWN_GRACE && !monsterIntro) {
            hideMonster(randomRange(RESPAWN_MIN, RESPAWN_MAX));
        }
    }

    /** Surge a 3~5 m à frente da jogadora (na direção do olhar), em chão plano e à vista. */
    private boolean tryFrontSpawn() {
        float fx = (float) Math.sin(yaw), fz = -(float) Math.cos(yaw);
        float[] offs = {0f, 0.3f, -0.3f, 0.6f, -0.6f};
        float base = groundYOr(px, pz, feetY);                 // altura do chão sob a jogadora
        for (float d = 5f; d >= 3f; d -= 0.5f) {
            for (float o : offs) {
                float c = (float) Math.cos(o), sn = (float) Math.sin(o);
                float x = px + (fx * c - fz * sn) * d, z = pz + (fx * sn + fz * c) * d;
                if (!walkable(x, z, 0.5f) || nearWall(x, z, 0.6f)) continue;
                int ni = navIndex(x, z);
                if (ni < 0 || !navOk[ni] || navDist[ni] < 0) continue;
                if (Math.abs(groundYOr(x, z, base) - base) > 0.5f) continue;      // só em chão plano
                if (!isSeenFrom(x, z)) continue;
                placeMonster(x, z);
                return true;
            }
        }
        return false;
    }

    /**
     * Cena final: depois da última página a Sara surge em fumaça à frente da jogadora, parada, e quando ela é vista
     * (ou passa um tempo) o diálogo [fim] começa. Quem já estava perseguindo "teleporta" para lá.
     */
    private void startFinalScene() {
        finalScene = true;
        monsterIntro = true;
        monsterIntroT = monsterSeenT = 0f;
        pagesUnlocked = true;
        monsterTimer = 9999f;
        computeFlow();
        navTimer = 0.25f;
        encounterSpawned = tryFrontSpawn();
        if (!encounterSpawned) {
            if (monsterActive) hideMonster(0f);
            monsterTimer = 0f;
            spawnMonster(true);                         // plano B: surge à vista, um pouco mais longe, e anda devagar
        }
    }

    // ------------------------------------------------------------------
    // Interação (tecla Z)
    // ------------------------------------------------------------------

    /** Até o diálogo com a Sara só a primeira página existe; depois as outras aparecem. */
    private boolean pageVisible(float[] p) {
        return pagesUnlocked || p == firstPage;
    }

    /** Índice da página interagível mais próxima, ou -1. Outros tipos de objeto podem ser adicionados aqui. */
    private int nearestInteractable() {
        int best = -1;
        float bestD = PICKUP_DIST;
        for (int i = 0; i < pages.size(); i++) {
            float[] p = pages.get(i);
            if (!pageVisible(p)) continue;
            float d = dist(p[0], p[1], px, pz);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** O isqueiro no chão está perto o bastante para pegar? */
    private boolean lighterNear() {
        return lighterItem != null && !hasLighter && dist(lighterItem[0], lighterItem[1], px, pz) < PICKUP_DIST + 0.3f
            && Math.abs(groundYOr(lighterItem[0], lighterItem[1], feetY) - feetY) < 1.2f;
    }

    /** Perto o bastante do espantalho (ainda inteiro) para examiná-lo? */
    private boolean scarecrowNear() {
        return scarecrowPos != null && !scarecrowBurned && dist(scarecrowPos[0], scarecrowPos[1], px, pz) < 2.2f;
    }

    /** A página cai ao lado do espantalho queimado, como se tivesse saído de dentro dele. */
    private void dropScarecrowPage() {
        float sx = scarecrowPos[0], sz = scarecrowPos[1];
        float[] spot = null;
        for (float r = 1.1f; r <= 2.0f && spot == null; r += 0.3f) {
            for (int k = 0; k < 12 && spot == null; k++) {
                double a = k * Math.PI / 6.0 + 0.4;
                float x = sx + r * (float) Math.cos(a), z = sz + r * (float) Math.sin(a);
                if (walkable(x, z, 0.4f) && !nearWall(x, z, 0.5f)) spot = new float[] {x, z};
            }
        }
        if (spot == null) spot = findPageSpot(sx, sz, 8f);
        if (spot == null) spot = new float[] {sx + 1.2f, sz};
        pages.add(spot);
        pagesUnlocked = true;
    }

    private void tryInteract() {
        if (state != State.PLAYING) return;
        int i = nearestInteractable();
        if (i < 0) {
            if (lighterNear()) {
                hasLighter = true;
                lighterItem = null;
            } else if (scarecrowNear()) {
                showHud(t("scarecrowthought"), 5f);
            }
            return;
        }
        pages.remove(i);
        collected++;
        sfx.play("Destroy_Seal");
        onPageCollected();
    }

    /** Depois de coletar uma página (do chão ou do espantalho): primeira página, fim da fase e diálogos. */
    private void onPageCollected() {
        String ev = "pagina " + collected;
        // primeira página: o monstro passa a existir. Com diálogo no roteiro, ela surge à vista, caminhando
        // devagar, e o diálogo começa depois; sem diálogo, aparece em alguns segundos.
        if (collected == MONSTER_MIN_PAGES && !monsterActive && !LEVELS[levelIndex].monsterFromStart) {
            if (collected < totalPages && eventPending(ev)) {
                monsterIntro = true;
                monsterIntroT = monsterSeenT = 0f;
                if (LEVELS[levelIndex].hasEncounter()) {
                    encounterPending = true;            // ela surge à frente da jogadora assim que ela olhar ao longo da sala
                    encounterT = 0f;
                } else {
                    spawnMonster(true);
                }
            } else {
                monsterTimer = randomRange(FIRST_APPEAR_MIN, FIRST_APPEAR_MAX);
            }
        }
        if (!monsterIntro) pagesUnlocked = true;        // sem a cena da Sara, as outras páginas já aparecem
        if (latePending && pages.isEmpty() && collected < totalPages) placeLatePage();   // as iniciais acabaram: surge a última
        if (collected >= totalPages) {
            if (LEVELS[levelIndex].finalScene && eventPending("fim")) startFinalScene();
            else if (!triggerEvent("fim")) state = State.WON;
        } else if (!monsterIntro) {
            triggerEvent(ev);
        }
    }

    // ------------------------------------------------------------------
    // Isqueiro e fogo (tecla C)
    // ------------------------------------------------------------------

    private void showHud(String msg, float secs) {
        hudMsg = msg;
        hudMsgT = secs;
    }

    /**
     * Para onde a jogadora está olhando: o ponto do chão (ou o espantalho) até FIRE_RANGE. Devolve
     * {x, y, z, 1 se for o espantalho} ou null se o olhar não acerta o chão perto o bastante.
     */
    private float[] fireTarget() {
        Vector3f f = forward();
        float ex = px, ey = py, ez = pz;
        for (float d = 0.25f; d <= FIRE_RANGE; d += 0.1f) {
            float x = ex + f.x * d, y = ey + f.y * d, z = ez + f.z * d;
            if (scarecrowPos != null && !scarecrowBurned) {
                float sh = dist(x, z, scarecrowPos[0], scarecrowPos[1]);
                if (sh < SCARECROW_HIT_R && y > scarecrowPos[2] - 0.2f && y < scarecrowPos[2] + 2.5f) {
                    return new float[] {scarecrowPos[0], scarecrowPos[2], scarecrowPos[1], 1f};
                }
            }
            float g = groundYOr(x, z, Float.NaN);
            if (Float.isNaN(g)) continue;
            if (y <= g + 0.04f) {
                if (d < 0.6f || !inFloor(x, z) || !hasLineOfSight(px, pz, x, z)) return null;
                // fogo no chão colado no espantalho também queima ele
                if (scarecrowPos != null && !scarecrowBurned && dist(x, z, scarecrowPos[0], scarecrowPos[1]) < 1.8f) {
                    return new float[] {scarecrowPos[0], scarecrowPos[2], scarecrowPos[1], 1f};
                }
                return new float[] {x, g, z, 0f};
            }
        }
        return null;
    }

    /** C: acende fogo no chão onde a jogadora olha (até FIRE_RANGE). Depois disso há uma recarga. */
    private void tryFire() {
        if (state != State.PLAYING || inMenu) return;
        if (!hasLighter) return;
        if (fireCooldown > 0f) {
            showHud(String.format(t("firewait"), (int) Math.ceil(fireCooldown)), 1.5f);
            return;
        }
        float[] tg = fireTarget();
        if (tg == null) {
            showHud(t("firenotarget"), 1.8f);
            return;
        }
        FireFx.Fire f = new FireFx.Fire();
        f.x = tg[0];
        f.y = tg[1];
        f.z = tg[2];
        f.life = FIRE_LIFE;
        if (tg[3] > 0.5f) {                             // o espantalho: chama alta, e o fogo dura enquanto ele queima
            f.scarecrow = true;
            f.scale = 1.9f;
            f.life = SCARECROW_BURN_TIME + 6f;
        }
        while (fires.size() >= 3) fires.remove(0);
        fires.add(f);
        fireCooldown = FIRE_COOLDOWN;
    }

    /** Fogos: envelhecem, apagam, queimam o espantalho; a recarga do isqueiro corre. */
    private void updateFire(float dt) {
        hudMsgT = Math.max(0f, hudMsgT - dt);
        fireCooldown = Math.max(0f, fireCooldown - dt);
        fireHurtT = Math.max(0f, fireHurtT - dt);
        if (state == State.PLAYING && fireHurtT <= 0f) {
            for (FireFx.Fire f : fires) {                          // encostou no fogo: queima
                if (f.age < 0.3f || f.age > f.life - 0.5f) continue;
                if (dist(f.x, f.z, px, pz) > 0.55f * f.scale + RADIUS) continue;
                if (Math.abs(feetY - f.y) > 1.2f) continue;
                hurtPlayer(1);
                fireHurtT = FIRE_HURT_EVERY;
                break;
            }
        }
        boolean scarecrowLit = false;
        for (int i = fires.size() - 1; i >= 0; i--) {
            FireFx.Fire f = fires.get(i);
            f.age += dt;
            if (f.scarecrow && !scarecrowBurned && !(saraSnuffing && saraFire == f)) scarecrowLit = true;
            if (f.age >= f.life) {
                if (saraFire == f) endSaraFire();
                fires.remove(i);
            }
        }
        if (scarecrowPos != null && !scarecrowBurned) {
            if (scarecrowLit) {
                scarecrowBurnT += dt;
                if (scarecrowBurnT >= SCARECROW_BURN_TIME) {
                    scarecrowBurned = true;
                    dropScarecrowPage();
                }
            } else {
                scarecrowBurnT = Math.max(0f, scarecrowBurnT - dt * 0.5f);   // o fogo apagou: a madeira esfria aos poucos
            }
        }
    }

    private void endSaraFire() {
        saraFire = null;
        saraSnuffing = false;
        saraFireStuckT = 0f;
    }

    /** O fogo mais perto da Sara que ela consegue ver (ou está bem perto). Null se não há. */
    private FireFx.Fire pickSaraFire() {
        FireFx.Fire best = null;
        float bestD = SARA_FIRE_SIGHT;
        for (FireFx.Fire f : fires) {
            if (f.age < 0.3f || f.age > f.life - 0.8f) continue;
            float d = dist(mx, mz, f.x, f.z);
            if (d >= bestD) continue;
            if (d > 5f && !straightClear(mx, mz, f.x, f.z)) continue;      // longe e atrás de parede: não vê
            best = f;
            bestD = d;
        }
        return best;
    }

    /**
     * A Sara se depara com o fogo: vai até ele e bate nele até apagar. Devolve true enquanto isso a ocupa
     * (ela não persegue a jogadora). Se a jogadora está colada nela, o ataque normal vem primeiro.
     */
    private boolean saraFireStep(float dt) {
        if (saraFire != null && !fires.contains(saraFire)) endSaraFire();
        if (monsterIntro || monsterAttacking || state != State.PLAYING) {
            if (!monsterAttacking) endSaraFire();
            return false;
        }
        if (monsterDist < ATTACK_RANGE + 0.8f && monsterNoAttackT <= 0f) {
            saraSnuffing = false;                       // a jogadora está colada nela: bate na jogadora
            return false;
        }
        if (saraFire == null) {
            saraFire = pickSaraFire();
            if (saraFire == null) return false;
            saraFireStuckT = 0f;
        }
        float d = dist(mx, mz, saraFire.x, saraFire.z);
        if (d > SARA_FIRE_REACH) {                      // anda até o fogo em linha reta (é perto), sem atravessar paredes
            saraSnuffing = false;
            float step = Math.min(MONSTER_BASE_SPEED + MONSTER_SPEED_PER_PAGE * collected, MONSTER_MAX_SPEED) * dt;
            tmpPos[0] = mx + (saraFire.x - mx) / d * step;
            tmpPos[1] = mz + (saraFire.z - mz) / d * step;
            pushOutOfWalls(tmpPos, MONSTER_RADIUS);
            float moved = 0f;
            if (inFloor(tmpPos[0], tmpPos[1])) {
                moved = dist(mx, mz, tmpPos[0], tmpPos[1]);
                mx = tmpPos[0];
                mz = tmpPos[1];
            }
            float target = (float) Math.atan2(saraFire.x - mx, saraFire.z - mz);
            float diff = (float) Math.atan2(Math.sin(target - monsterYaw), Math.cos(target - monsterYaw));
            monsterYaw += Math.max(-7f * dt, Math.min(7f * dt, diff));
            monsterSpeed += (moved / Math.max(dt, 1e-4f) - monsterSpeed) * Math.min(1f, dt * 8f);
            if (moved < step * 0.3f) saraFireStuckT += dt;
            else saraFireStuckT = 0f;
            if (saraFireStuckT > 2.5f) {                // não consegue chegar: desiste deste fogo (ele apaga sozinho)
                saraFire.age = Math.max(saraFire.age, saraFire.life - 0.7f);
                endSaraFire();
            }
        } else {
            saraSnuffing = true;                        // chegou: bate no fogo até apagar
            monsterSpeed = 0f;
            float target = (float) Math.atan2(saraFire.x - mx, saraFire.z - mz);
            float diff = (float) Math.atan2(Math.sin(target - monsterYaw), Math.cos(target - monsterYaw));
            monsterYaw += Math.max(-7f * dt, Math.min(7f * dt, diff));
            saraFire.snuff += dt;
            if (saraFire.snuff >= SARA_SNUFF_TIME) {
                fx.emit(saraFire.x, saraFire.y, saraFire.z, 0.5f, 0.6f, 10, 0);   // o fogo morre em fumaça negra
                fires.remove(saraFire);
                endSaraFire();
                monsterNoAttackT = Math.max(monsterNoAttackT, 0.6f);
            }
        }
        monsterVisible = isSeenFrom(mx, mz);
        updateMonsterAnim(dt);
        return true;
    }

    // ------------------------------------------------------------------
    // Diálogos (estilo visual novel)
    // ------------------------------------------------------------------

    private static final Path DIALOGUE_DIR = Paths.get("dialogues");

    private void loadScript() {
        script = DialogueScript.find(DIALOGUE_DIR, LEVELS[levelIndex].dialogue, lang.code);
        dlgImages = DialogueScript.indexImages(DIALOGUE_DIR);
        if (script == null) System.err.println("Sem roteiro de diálogos para a fase '" + LEVELS[levelIndex].name
            + "' (esperado: dialogues/" + LEVELS[levelIndex].dialogue + ".pt.txt). A fase segue sem diálogos.");
    }

    private String eventKey(String ev) {
        return levelIndex + ":" + DialogueScript.norm(ev);
    }

    /** Existe um diálogo para esse evento e ele ainda não foi tocado nesta partida? */
    private boolean eventPending(String ev) {
        return script != null && script.has(ev) && !seenEvents.contains(eventKey(ev));
    }

    /** Começa o diálogo do evento, se existir e ainda não tiver tocado. */
    private boolean triggerEvent(String ev) {
        if (!eventPending(ev)) return false;
        seenEvents.add(eventKey(ev));
        dlgLines = script.get(ev);
        dlgEvent = DialogueScript.norm(ev);
        dlgIndex = 0;
        dlgChars = 0f;
        dlgLock = DIALOGUE_LOCK;
        dlgIntro = 0f;
        dlgFade = 0f;                                   // a imagem entra deslizando da esquerda
        sfx.play("Image_Slide", 0.7f);
        dlgOut = 0f;
        dlgImgPrev = null;
        dlgImgCur = dlgLines.get(0).image;
        dlgWrapIdx = -1;
        state = State.DIALOGUE;
        tapRunKey = -1;
        lastTapKey = -1;
        monsterAttacking = false;
        return true;
    }

    private void dialogueKey(int key) {
        if (key == GLFW_KEY_ESCAPE || controls.is(Controls.Action.MENU, key)) openMenu();
        else if (controls.is(Controls.Action.SKIP, key)) skipDialogue();
        else if (isConfirmKey(key)) advanceDialogue();
    }

    /** X: pula o diálogo inteiro (vale o mesmo que ler até o fim: eventos e fases seguem normalmente). */
    private void skipDialogue() {
        if (dlgLines == null || dlgLock > 0f || dlgOut > 0f) return;
        closeDialogue();
    }

    /** Começa a animação de saída (a imagem desliza para a direita); o diálogo só termina de verdade no fim dela. */
    private void closeDialogue() {
        if (dlgLines == null || dlgOut > 0f) return;
        DialogueScript.Line last = dlgLines.get(dlgIndex);
        dlgChars = last.text.length();                  // a fala atual fica inteira enquanto sai
        dlgOut = 0.0001f;
        sfx.play("Image_Slide", 0.7f);                 // a imagem sai deslizando para a direita
    }

    /** O mundo aparece por trás enquanto o diálogo sai (menos no diálogo final da fase, que fecha em preto). */
    private boolean revealWorldBehindDialogue() {
        return state == State.DIALOGUE && dlgOut > 0f && !"fim".equals(dlgEvent);
    }

    /** Primeiro toque: completa a fala. Segundo: passa para a próxima (ou encerra o diálogo). */
    private void advanceDialogue() {
        if (dlgLines == null || dlgLock > 0f || dlgOut > 0f) return;
        DialogueScript.Line ln = dlgLines.get(dlgIndex);
        if (dlgChars < ln.text.length()) {
            dlgChars = ln.text.length();
            return;
        }
        if (dlgIndex + 1 >= dlgLines.size()) {
            closeDialogue();
            return;
        }
        dlgIndex++;
        dlgChars = 0f;
        dlgWrapIdx = -1;
        String img = dlgLines.get(dlgIndex).image;
        if (img != null && !img.equalsIgnoreCase(dlgImgCur == null ? "" : dlgImgCur)) {
            dlgImgPrev = dlgImgCur;
            dlgImgCur = img;
            dlgFade = 0f;
            sfx.play("Image_Slide", 0.7f);
        }
    }

    private void endDialogue() {
        String ev = dlgEvent;
        dlgLines = null;
        dlgOut = 0f;
        state = State.PLAYING;
        mouseDX = 0;
        mouseDY = 0;
        if (monsterIntro && ev.equals("pagina " + MONSTER_MIN_PAGES)) {
            monsterIntro = false;                       // agora a Sara persegue de verdade, mas começa devagar
            pagesUnlocked = true;                       // e as outras páginas aparecem no mapa
            monsterSlowTimer = Math.max(monsterSlowTimer, INTRO_SLOW_TIME);   // anda devagar: dá tempo de correr
            monsterNoAttackT = INTRO_NO_ATTACK;
            encounterSpawned = false;
            monsterAge = 0f;                            // carência: ela não some na névoa logo depois da conversa
        }
        if (ev.equals("fim")) {
            if (levelIndex + 1 >= LEVELS.length) startCredits(); else nextLevelOrRestart();
        }
    }

    // ------------------------------------------------------------------
    //  Créditos (depois do diálogo final): sobem centralizados; no fim o jogo volta ao menu inicial
    // ------------------------------------------------------------------

    private float creditsT;

    /** Linhas dos créditos: {tipo, chave}. Tipos: 0 = título da seção, 1 = nome, 2 = espaço, 3 = assinatura final. */
    private static final String[][] CREDITS = {
        {"0", "cr_script"}, {"1", "Kvn7"}, {"1", "Near"}, {"2", ""},
        {"0", "cr_art"}, {"1", "Kvn7"}, {"1", "IA"}, {"2", ""},
        {"0", "cr_music"}, {"1", "IA"}, {"2", ""},
        {"0", "cr_sfx"}, {"1", "Kvn7"}, {"1", "IA"}, {"2", ""},
        {"0", "cr_3d"}, {"1", "Kvn7"}, {"1", "IA"}, {"2", ""},
        {"0", "cr_debug"}, {"1", "Near"}, {"1", "Ninja"}, {"2", ""},
        {"0", "cr_thanks"}, {"1", "cr_you"}, {"2", ""}, {"2", ""},
        {"3", "cr_made"},
    };

    private void startCredits() {
        state = State.CREDITS;
        creditsT = 0f;
        glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
    }

    private float creditsLineH(String[] ln, float sc) {
        return switch (ln[0]) {
            case "0" -> 44f * sc;
            case "1" -> 38f * sc;
            case "3" -> 60f * sc;
            default -> 30f * sc;
        };
    }

    private float creditsTotalH(float sc) {
        float h = 0f;
        for (String[] ln : CREDITS) h += creditsLineH(ln, sc);
        return h;
    }

    private void updateCredits(float dt) {
        creditsT += dt;
        float sc = Math.max(0.6f, height / 1080f);
        // começa com o texto logo abaixo da tela e termina quando tudo subiu e ficou um instante vazio
        float travel = height + creditsTotalH(sc);
        if (creditsT * CREDITS_SPEED * sc > travel + 120f * sc) endCredits();
    }

    private void endCredits() {
        seenEvents.clear();
        playTime = 0f;
        hasLighter = false;
        loadLevel(0);                                  // zera tudo; a abertura da Zona 1 toca de novo ao jogar
        gameStarted = false;
        state = State.PLAYING;
        openMenu();
    }

    private void creditsKey(int key) {
        if (key == GLFW_KEY_ESCAPE || isConfirmKey(key)) endCredits();
    }

    private void drawCredits() {
        float sc = Math.max(0.6f, height / 1080f);
        ui.rect(0, 0, width, height, 0f, 0f, 0f, 1f);
        float y = height - creditsT * CREDITS_SPEED * sc;
        float cx = width / 2f;
        for (String[] ln : CREDITS) {
            float h = creditsLineH(ln, sc);
            if (y > -h && y < height) {
                // some suavemente perto das bordas de cima e de baixo
                float edge = Math.min(1f, Math.min(y + h, height - y) / (90f * sc));
                float a = Math.max(0f, edge);
                String txt = ln[1].startsWith("cr_") ? t(ln[1]) : ln[1];
                switch (ln[0]) {
                    case "0" -> ui.text(txt, (int) (30 * sc), cx, y, 1f, 1f, 1f, a, Ui.CENTER);
                    case "1" -> ui.text(txt, (int) (26 * sc), cx, y, 1f, 1f, 1f, a, Ui.CENTER);
                    case "3" -> ui.text(txt, (int) (32 * sc), cx, y, 1f, 1f, 1f, a, Ui.CENTER);
                    default -> { }
                }
            }
            y += h;
        }
        ui.text(t("cr_skip"), (int) (15 * sc), width - 24 * sc, height - 32 * sc, 1f, 1f, 1f, 0.7f, Ui.RIGHT);
    }

    static final float CREDITS_SPEED = 55f;           // px/s (a 1080p)

    /** Depois do último diálogo da fase: vai para a próxima; se não houver, reinicia o jogo. */
    private void nextLevelOrRestart() {
        if (levelIndex + 1 < LEVELS.length) {
            loadLevel(levelIndex + 1);
        } else {
            seenEvents.clear();      // reinicia tudo, inclusive o diálogo de abertura
            playTime = 0f;
            loadLevel(0);
        }
        // a abertura da nova fase começa já neste quadro: antes o cenário aparecia por uma fração de segundo antes do diálogo
        if (pendingEvent != null) {
            String ev = pendingEvent;
            pendingEvent = null;
            triggerEvent(ev);
        }
    }

    private void updateDialogue(float dt) {
        if (dlgLines == null) {
            state = State.PLAYING;
            return;
        }
        dlgLock = Math.max(0f, dlgLock - dt);
        dlgIntro = Math.min(1f, dlgIntro + dt * 2.5f);
        if (dlgFade < 1f) dlgFade = Math.min(1f, dlgFade + dt / DIALOGUE_SLIDE);
        float total = dlgLines.get(dlgIndex).text.length();
        int shown0 = (int) dlgChars;
        dlgChars = Math.min(total, dlgChars + DIALOGUE_CPS * dt);
        typeSfxT -= dt;
        if (dlgOut <= 0f && (int) dlgChars > shown0) {          // letras novas na tela: "tec" (não nos espaços)
            String tx = dlgLines.get(dlgIndex).text;
            boolean any = false;
            for (int k = shown0; k < (int) dlgChars && k < tx.length(); k++) if (!Character.isWhitespace(tx.charAt(k))) any = true;
            if (any && typeSfxT <= 0f) {
                typeSfxT = 0.075f;
                typeVariant = (typeVariant + 1 + rnd.nextInt(2)) % 3;
                sfx.play(typeVariant == 0 ? "Text_Type" : "Text_Type_" + (typeVariant + 1), 0.4f);
            }
        }
        if (dlgOut > 0f) {                              // saindo: no fim da animação o diálogo acaba de verdade
            dlgOut = Math.min(1f, dlgOut + dt / DIALOGUE_EXIT);
            if (dlgOut >= 1f) endDialogue();
        }
    }

    /** Cor de destaque (bordas e nome) de cada falante. */
    private static float[] speakerColor(String name) {
        String n = DialogueScript.role(name);                                   // vale em português, inglês, espanhol e japonês
        if (n.equals("amanda")) return new float[] {0.98f, 0.80f, 0.22f};     // loira: bordas amarelas
        if (n.equals("narrator")) return new float[] {0.70f, 0.76f, 0.84f};
        if (n.equals("sara")) return new float[] {0.92f, 0.16f, 0.18f};       // monstro (e a voz misteriosa, que é ela): vermelho
        if (n.equals("entity")) return new float[] {0.92f, 0.16f, 0.18f};     // a Entidade: vermelho também, mas sem tremer
        return new float[] {0.85f, 0.85f, 0.85f};
    }

    private static final String NO_LINE_START = "。、，．！？!?」』）)…・ー～";

    /** Quebra o texto em linhas que cabem na largura maxW. */
    private List<String> wrapText(String text, int size, float maxW) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String w : text.split(" ")) {
            String trial = cur.length() == 0 ? w : cur + " " + w;
            if (cur.length() > 0 && ui.measure(trial, size) > maxW) {
                out.add(cur.toString());
                cur = new StringBuilder(w);
            } else {
                cur = new StringBuilder(trial);
            }
            // palavra (ou frase japonesa, sem espaços) maior que a linha: quebra entre caracteres
            while (cur.length() > 1 && ui.measure(cur.toString(), size) > maxW) {
                int k = cur.length() - 1;
                while (k > 1 && ui.measure(cur.substring(0, k), size) > maxW) k--;
                while (k > 1 && NO_LINE_START.indexOf(cur.charAt(k)) >= 0) k--;   // pontuação não começa linha
                out.add(cur.substring(0, k));
                cur = new StringBuilder(cur.substring(k));
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private void frameRect(float x, float y, float w, float h, float t, float r, float g, float b, float a) {
        ui.rect(x, y, w, t, r, g, b, a);
        ui.rect(x, y + h - t, w, t, r, g, b, a);
        ui.rect(x, y + t, t, h - 2 * t, r, g, b, a);
        ui.rect(x + w - t, y + t, t, h - 2 * t, r, g, b, a);
    }

    /**
     * Desenha a imagem do diálogo inteira (sem esticar, 16:9 ou quadrada) dentro da área (ax, ay, aw, ah),
     * centralizada, com uma moldura de cantos na cor do falante. "dx" desloca tudo para a esquerda (animação).
     */
    private void drawPicture(String name, float ax, float ay, float aw, float ah, float dx, float alpha, float[] ac, float sc) {
        if (alpha <= 0.001f) return;
        TextureLib.Image im = null;
        if (name != null) {
            Path p = dlgImages.get(DialogueScript.norm(name));
            if (p != null) im = dlgTextures.getImage(p.toString());
        }
        float iw, ih;
        if (im != null) {
            float scale = Math.min(aw / im.w, ah / im.h);
            iw = im.w * scale;
            ih = im.h * scale;
        } else {                                   // imagem ausente: quadro 16:9 escuro com o nome dela
            iw = Math.min(aw, ah * 16f / 9f);
            ih = iw * 9f / 16f;
        }
        float x = ax + (aw - iw) / 2f + dx, y = ay + (ah - ih) / 2f;
        if (im != null) {
            ui.image(im.id, x, y, iw, ih, alpha);
        } else {
            ui.gradient(x, y, iw, ih, 0.09f, 0.08f, 0.12f, alpha, 0.02f, 0.02f, 0.03f, alpha);
            if (name != null) {
                ui.text("[ " + name + " ]", (int) (30 * sc), x + iw / 2f, y + ih * 0.45f, 0.55f, 0.55f, 0.6f, alpha, Ui.CENTER);
            }
        }
        // moldura: linha fina + cantos mais fortes
        float m = 7 * sc, th = Math.max(2f, 3f * sc), len = 28 * sc;
        float fx = x - m, fy = y - m, fw = iw + 2 * m, fh = ih + 2 * m;
        frameRect(fx, fy, fw, fh, Math.max(1f, 1.2f * sc), ac[0], ac[1], ac[2], 0.35f * alpha);
        float ca = 0.95f * alpha;
        ui.rect(fx - th / 2, fy - th / 2, len, th, ac[0], ac[1], ac[2], ca);
        ui.rect(fx - th / 2, fy - th / 2, th, len, ac[0], ac[1], ac[2], ca);
        ui.rect(fx + fw - len + th / 2, fy - th / 2, len, th, ac[0], ac[1], ac[2], ca);
        ui.rect(fx + fw - th / 2, fy - th / 2, th, len, ac[0], ac[1], ac[2], ca);
        ui.rect(fx - th / 2, fy + fh - th / 2, len, th, ac[0], ac[1], ac[2], ca);
        ui.rect(fx - th / 2, fy + fh - len + th / 2, th, len, ac[0], ac[1], ac[2], ca);
        ui.rect(fx + fw - len + th / 2, fy + fh - th / 2, len, th, ac[0], ac[1], ac[2], ca);
        ui.rect(fx + fw - th / 2, fy + fh - len + th / 2, th, len, ac[0], ac[1], ac[2], ca);
    }

    private static float easeOut(float t) {
        float u = 1f - Math.max(0f, Math.min(1f, t));
        return 1f - u * u * u;
    }

    private void drawDialogue() {
        float sc = height / 720f;
        float bgA = revealWorldBehindDialogue() ? 1f - dlgOut : 1f;      // na saída o mundo reaparece por trás
        ui.gradient(0, 0, width, height, 0.035f, 0.04f, 0.05f, bgA, 0.008f, 0.01f, 0.015f, bgA);
        if (dlgLines == null) return;
        DialogueScript.Line ln = dlgLines.get(dlgIndex);
        float[] ac = speakerColor(ln.speaker);
        boolean sara = ln.role.equals("sara");                  // "???" também é a Sara, ainda sem nome
        boolean entity = ln.role.equals("entity");

        // caixa de texto: discreta, fica embaixo e não cobre a imagem
        float boxW = Math.min(width * 0.84f, 1400f * sc);
        float boxH = 112 * sc;
        float boxX = (width - boxW) / 2f;
        float boxY = height - boxH - 28 * sc;
        float nameH = 38 * sc;

        // área da imagem: tudo o que sobra acima do nome/caixa
        float areaTop = height * 0.045f;
        float areaH = boxY - nameH - 20 * sc - areaTop;
        float areaX = boxX;
        float areaW = boxW;

        // imagem anterior some enquanto a nova entra deslizando da esquerda até o centro
        if (dlgFade < 1f && dlgImgPrev != null) {
            drawPicture(dlgImgPrev, areaX, areaTop, areaW, areaH, 0f, 1f - dlgFade, speakerColor(ln.speaker), sc);
        }
        float e = easeOut(dlgFade);
        float outE = dlgOut * dlgOut * (3f - 2f * dlgOut);                // saída: desliza para a direita, espelho da entrada
        drawPicture(dlgImgCur, areaX, areaTop, areaW, areaH, -(1f - e) * width * 0.22f + outE * width * 0.22f,
            Math.min(1f, dlgFade * 2.2f) * (1f - outE), ac, sc);

        float ia = dlgIntro * (1f - Math.min(1f, outE * 1.4f));            // caixas surgem suavemente e somem na saída

        // caixa do texto (translúcida, borda fina)
        ui.gradient(boxX, boxY, boxW, boxH, 0.03f, 0.03f, 0.05f, 0.58f * ia, 0.0f, 0.0f, 0.02f, 0.72f * ia);
        frameRect(boxX, boxY, boxW, boxH, Math.max(1.5f, 1.6f * sc), ac[0], ac[1], ac[2], 0.80f * ia);

        // caixa do nome (acima da caixa de texto, à esquerda)
        int nameSize = (int) (22 * sc);
        float nameW = Math.max(130 * sc, ui.measure(ln.speaker, nameSize) + 48 * sc);
        float nameX = boxX + 24 * sc;
        float nameY = boxY - nameH;
        ui.gradient(nameX, nameY, nameW, nameH, 0.05f, 0.04f, 0.07f, 0.70f * ia, 0.02f, 0.02f, 0.04f, 0.78f * ia);
        frameRect(nameX, nameY, nameW, nameH + Math.max(1.5f, 1.6f * sc), Math.max(1.5f, 1.6f * sc), ac[0], ac[1], ac[2], 0.80f * ia);
        ui.text(ln.speaker, nameSize, nameX + nameW / 2f, nameY + (nameH - ui.textHeight(nameSize)) / 2f,
            Math.min(1f, ac[0] + 0.12f), Math.min(1f, ac[1] + 0.12f), Math.min(1f, ac[2] + 0.12f), ia, Ui.CENTER);

        // texto (digitação); se a fala for longa, a letra diminui para caber na caixa
        float padX = 34 * sc;
        float maxW = boxW - 2 * padX - 40 * sc;
        int base = Math.max(10, (int) (24 * sc));
        if (dlgWrapIdx != dlgIndex || dlgWrapSize != base || Math.abs(dlgWrapW - maxW) > 0.5f) {
            int sz = base;
            List<String> w = wrapText(ln.text, sz, maxW);
            while (sz > 10 && w.size() * (ui.textHeight(sz) + 4 * sc) > boxH - 16 * sc) {
                sz -= 1;
                w = wrapText(ln.text, sz, maxW);
            }
            dlgWrap = w;
            dlgTextSize = sz;
            dlgWrapIdx = dlgIndex;
            dlgWrapSize = base;
            dlgWrapW = maxW;
        }
        int size = dlgTextSize;
        float lineH = ui.textHeight(size) + 4 * sc;
        float ty = boxY + (boxH - dlgWrap.size() * lineH) / 2f;
        int pos = 0;                                      // posição do texto original onde a linha começa
        for (String line : dlgWrap) {
            int n = Math.max(0, Math.min((int) dlgChars - pos, line.length()));
            if (sara) {                               // Sara: vermelho, cada letra treme
                ui.textShaky(line, size, boxX + padX, ty, 1f, 0.16f, 0.18f, ia, n, Math.max(1.2f, size * 0.055f), time);
            } else if (entity) {                      // Entidade: vermelho, parada (não treme como a Sara)
                ui.textPrefix(line, size, boxX + padX, ty, 1f, 0.16f, 0.18f, ia, n);
            } else if (ln.narrator()) {
                ui.textPrefix(line, size, boxX + padX, ty, 0.80f, 0.84f, 0.92f, ia, n);
            } else {
                ui.textPrefix(line, size, boxX + padX, ty, 0.97f, 0.97f, 0.97f, ia, n);
            }
            pos += line.length();
            if (pos < ln.text.length() && ln.text.charAt(pos) == ' ') pos++;   // o espaço da quebra não aparece
            ty += lineH;
        }

        // "Z >" discreto no canto, piscando quando a fala termina
        if (dlgChars >= ln.text.length()) {
            float a = (0.40f + 0.50f * (0.5f + 0.5f * (float) Math.sin(time * 5f))) * ia;
            float ix = boxX + boxW - 34 * sc, iy = boxY + boxH - 30 * sc;
            ui.text(actionKey(Controls.Action.INTERACT), (int) (15 * sc), ix - 12 * sc, iy - 3 * sc, 0.75f, 0.75f, 0.75f, a, Ui.RIGHT);
            for (int i = 0; i < 4; i++) {
                float h = (16 - i * 4f) * sc;
                ui.rect(ix + i * 3.5f * sc, iy + (16 * sc - h) / 2f, 3.5f * sc, h, ac[0], ac[1], ac[2], a);
            }
        }
        // dica discreta: X pula o diálogo
        ui.text(String.format(t("skip"), actionKey(Controls.Action.SKIP)), (int) (15 * sc), width - 28 * sc, 20 * sc, 0.62f, 0.62f, 0.66f, 0.75f * ia, Ui.RIGHT);
    }

    // ------------------------------------------------------------------
    // Atualização
    // ------------------------------------------------------------------

    private boolean key(int k) {
        return glfwGetKey(window, k) == GLFW_PRESS;
    }

    /** Distância horizontal até o Selo mais perto que ainda não foi destruído (o espantalho conta, até queimar). */
    private float nearestSealDist() {
        float best = Float.MAX_VALUE;
        for (float[] p : pages) {
            if (!pageVisible(p)) continue;
            best = Math.min(best, dist(p[0], p[1], px, pz));
        }
        if (scarecrowPos != null && !scarecrowBurned) best = Math.min(best, dist(scarecrowPos[0], scarecrowPos[1], px, pz));
        return best;
    }

    /** O chão sob a jogadora é concreto? Zona 1 inteira; na Zona 5 só o caminho de pedra (Stone). */
    private float tilesX = Float.NaN, tilesZ;
    private boolean tilesCached;

    private boolean onTiles() {
        if (levelIndex == 0) return true;
        if (!Float.isNaN(tilesX) && Math.abs(px - tilesX) < 0.25f && Math.abs(pz - tilesZ) < 0.25f) return tilesCached;   // mapas grandes têm 100 mil+ triângulos de piso
        tilesX = px;
        tilesZ = pz;
        tilesCached = onTilesNow();
        return tilesCached;
    }

    private boolean onTilesNow() {
        if (inTris(stoneTris)) return true;                     // Stone (Zona 5), ponte (Zona 2), estradas (Zona 4)
        return levelIndex != 4 && inTris(homeTris);             // dentro das cabanas (Zonas 2 e 3); na Zona 5 só vale o Stone
    }

    /** Os pés da jogadora estão sobre algum destes triângulos (x y z ×3)? Compara a altura: telhado e vigas sobre a grama não valem. */
    private boolean inTris(float[] t) {
        for (int i = 0; i + 8 < t.length; i += 9) {
            float ax = t[i], ay = t[i + 1], az = t[i + 2], bx = t[i + 3], by = t[i + 4], bz = t[i + 5], cx = t[i + 6], cy = t[i + 7], cz = t[i + 8];
            float d1 = (px - bx) * (az - bz) - (ax - bx) * (pz - bz);
            float d2 = (px - cx) * (bz - cz) - (bx - cx) * (pz - cz);
            float d3 = (px - ax) * (cz - az) - (cx - ax) * (pz - az);
            boolean neg = d1 < 0 || d2 < 0 || d3 < 0, pos = d1 > 0 || d2 > 0 || d3 > 0;
            if (neg && pos) continue;
            float det = (bz - cz) * (ax - cx) + (cx - bx) * (az - cz);
            if (Math.abs(det) < 1e-6f) continue;                 // triângulo sem área (vigas, bordas): com os d1..d3 zerados ele "contaria" em qualquer lugar
            float l1 = ((bz - cz) * (px - cx) + (cx - bx) * (pz - cz)) / det;
            float l2 = ((cz - az) * (px - cx) + (ax - cx) * (pz - cz)) / det;
            float y = l1 * ay + l2 * by + (1f - l1 - l2) * cy;
            if (Math.abs(y - feetY) < 0.6f) return true;
        }
        return false;
    }

    private void updateFootsteps(boolean moving, boolean running) {
        if (!moving) {
            sfx.stopLoops();
            return;
        }
        String surf = onTiles() ? "Tiles" : "Grass";
        sfx.setLoop((running ? "Run_" : "Walk_") + surf, SFX_STEP_VOL);
    }

    /** Sussurros distantes sorteados, de tempos em tempos, só enquanto se joga. */
    private void updateVoices(float dt) {
        voiceT -= dt;
        if (voiceT > 0f) return;
        voiceT = randomRange(25f, 70f);
        int v = rnd.nextInt(VOICES.length);
        if (v == lastVoice) v = (v + 1 + rnd.nextInt(VOICES.length - 1)) % VOICES.length;
        lastVoice = v;
        sfx.play(VOICES[v], SFX_VOICE_VOL);
    }

    /** Sinalizador (estilo "radar de esmeralda"), só visual e silencioso: o indicador pisca mais rápido quanto mais perto de um Selo. */
    private void updateRadar(float dt) {
        radarFlash = Math.max(0f, radarFlash - dt * 4f);
        radarDist = nearestSealDist();
        // o apito toca uma vez, quando a 1ª barrinha acende (entrou no alcance); só rearma ao sair dele (com folga)
        boolean bar1 = radarOn && state == State.PLAYING && radarDist <= RADAR_RANGE
            && (1f - Math.max(0f, Math.min(1f, (radarDist - 2f) / (RADAR_RANGE - 2f)))) * 5f > 0.15f;
        if (bar1 && radarSoundArmed) {
            radarSoundArmed = false;
            sfx.play("Signal", 0.8f);
        } else if (!radarOn || radarDist > RADAR_RANGE + 3f) {
            radarSoundArmed = true;
        }
        if (!radarOn || state != State.PLAYING || radarDist > RADAR_RANGE) {
            radarT = 0f;
            return;
        }
        radarT -= dt;
        if (radarT > 0f) return;
        float f = Math.max(0f, Math.min(1f, (radarDist - 2f) / (RADAR_RANGE - 2f)));      // 0 = colado, 1 = no limite
        radarT = 0.17f + 2.1f * (float) Math.pow(f, 0.8);
        radarFlash = 1f;
    }

    private void update(float dt) {
        time += dt;
        updateMusic();
        if (!inMenu && gameStarted) playTime += dt;
        menuMsgT = Math.max(0f, menuMsgT - dt);
        if (inMenu || state != State.PLAYING) sfx.stopLoops();      // menu, diálogo, morte e créditos: sem passos

        if (inMenu) {
            mouseDX = 0;
            mouseDY = 0;
            return;
        }

        if (state == State.DIALOGUE) {
            mouseDX = 0;
            mouseDY = 0;
            updateDialogue(dt);
            return;
        }
        if (state == State.CREDITS) {
            mouseDX = 0;
            mouseDY = 0;
            updateCredits(dt);
            return;
        }
        if (state == State.PLAYING && pendingEvent != null) {
            String ev = pendingEvent;
            pendingEvent = null;
            if (triggerEvent(ev)) return;
        }

        hurtFlash = Math.max(0f, hurtFlash - dt * 1.5f);
        updateRadar(dt);

        yaw += mouseDX * MOUSE_SENS;
        pitch -= mouseDY * MOUSE_SENS;
        float lk = LOOK_KEY_SPEED * dt;                             // olhar com o teclado (teclas Look ...; vazias por padrão)
        float lkYaw = LOOK_KEY_SPEED_YAW * dt;
        if (controls.down(Controls.Action.LOOK_LEFT, this::key)) yaw -= lkYaw;
        if (controls.down(Controls.Action.LOOK_RIGHT, this::key)) yaw += lkYaw;
        if (controls.down(Controls.Action.LOOK_UP, this::key)) pitch += lk;
        if (controls.down(Controls.Action.LOOK_DOWN, this::key)) pitch -= lk;
        pitch = Math.max(-1.5f, Math.min(1.5f, pitch));
        mouseDX = 0;
        mouseDY = 0;

        if (state != State.PLAYING) return;

        boolean fw = controls.down(Controls.Action.FORWARD, this::key);
        boolean bk = controls.down(Controls.Action.BACK, this::key);
        boolean rt = controls.down(Controls.Action.RIGHT, this::key);
        boolean lf = controls.down(Controls.Action.LEFT, this::key);
        float f = (fw ? 1 : 0) - (bk ? 1 : 0);
        float s = (rt ? 1 : 0) - (lf ? 1 : 0);
        if (sceneLocked()) { f = 0f; s = 0f; }            // a Sara está surgindo para o diálogo: a jogadora fica parada (ainda pode olhar)
        boolean moving = f != 0 || s != 0;

        // vida: parado recupera 1 ponto a cada 5 s (andar zera a contagem)
        if (health < MAX_HEALTH) {
            if (moving) regenTimer = 0f;
            else {
                regenTimer += dt;
                if (regenTimer >= HEALTH_REGEN_TIME) {
                    regenTimer = 0f;
                    health = Math.min(MAX_HEALTH, health + 1f);
                }
            }
        } else regenTimer = 0f;

        // toque duplo numa tecla de movimento: corre até soltar aquela tecla
        if (tapRunKey != -1 && !key(tapRunKey)) tapRunKey = -1;
        boolean wantRun = tapRunKey != -1;                         // corre com toque duplo rápido numa tecla de andar

        // estamina: correr gasta; andando recarrega devagar; parado recarrega rápido
        boolean running = false;
        {
            if (exhausted && stamina >= EXHAUST_RECOVER) exhausted = false;
            if (wantRun && moving && !exhausted && stamina > 0f) {
                running = true;
                stamina -= STAMINA_DRAIN * dt;
                if (stamina <= 0f) {
                    stamina = 0f;
                    exhausted = true;
                }
            }
            if (!running) {
                float rate = moving ? STAMINA_REGEN_WALK : STAMINA_REGEN_IDLE;
                stamina = Math.min(MAX_STAMINA, stamina + rate * dt);
            }
        }

        updateFootsteps(moving, running);
        updateVoices(dt);

        float sy = (float) Math.sin(yaw), cy = (float) Math.cos(yaw);

        {
            float dx = sy * f + cy * s;
            float dz = -cy * f + sy * s;
            float len = (float) Math.sqrt(dx * dx + dz * dz);
            if (len > 0.001f) {
                float speed = running ? SPRINT : WALK;
                dx = dx / len * speed * dt;
                dz = dz / len * speed * dt;
                // passos curtos: nunca atravessa uma parede mesmo em velocidade alta
                int steps = Math.max(1, (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dz)) / MAX_MOVE_STEP));
                for (int i = 0; i < steps; i++) stepPlayer(dx / steps, dz / steps);
            }
            float g = terrain ? groundYOr(px, pz, feetY) : 0f;          // os pés acompanham rampas e degraus
            feetY = Math.abs(g - feetY) < 0.003f ? g : feetY + (g - feetY) * Math.min(1f, 16f * dt);
            py = feetY + EYE_HEIGHT;
            if (moving) bobTime += dt * (running ? 11f : 8f);
        }

        updateFire(dt);
        updateMonster(dt);
        updateMonsterFx(dt);
    }

    /** Um passo pequeno: respeita o limite do chão, desliza nas paredes e nunca entra nelas. */
    /** True enquanto a Sara surge para uma cena de diálogo (antes de ele começar): a jogadora não anda nem corre. */
    private boolean sceneLocked() {
        return monsterIntro && monsterActive && (encounterSpawned || monsterFade < 1f);
    }

    private void stepPlayer(float dx, float dz) {
        float x = px, z = pz;
        if (walkable(x + dx, z, RADIUS)) x += dx;
        if (walkable(x, z + dz, RADIUS)) z += dz;

        float[] p = {x, z};
        pushOutOfWalls(p, WALL_MARGIN, px, pz);
        if (terrain && Float.isNaN(groundAt(p[0], p[1], feetY + WALL_STEP_UP))) return;   // degrau alto demais ou precipício
        if (inFloor(p[0], p[1])) {
            px = p[0];
            pz = p[1];
        }
        // se o empurrão levaria para fora do mapa, o passo é descartado
    }

    private float[] fogColor() {
        return LEVELS[levelIndex].night ? NIGHT_FOG_COLOR : FOG_COLOR;
    }

    private static float gamma(float linear) {
        return (float) Math.pow(linear, 1.0 / 2.2);
    }

    private Vector3f forward() {
        float cp = (float) Math.cos(pitch);
        return new Vector3f(cp * (float) Math.sin(yaw), (float) Math.sin(pitch), -cp * (float) Math.cos(yaw));
    }

    // ------------------------------------------------------------------
    // Renderização 3D
    // ------------------------------------------------------------------

    private void render() {
        if (state == State.DIALOGUE && !inMenu && !revealWorldBehindDialogue()) {      // a cena de diálogo cobre a tela toda: nem desenha o mundo
            glClearColor(0f, 0f, 0f, 1f);
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            return;
        }
        // o fundo tem a cor da névoa, então o que some na distância se mistura com ele
        float[] fogc = fogColor();
        glClearColor(gamma(fogc[0]), gamma(fogc[1]), gamma(fogc[2]), 1f);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

        float bob = (float) Math.sin(bobTime) * 0.035f;
        Vector3f eye = new Vector3f(px, py + bob, pz);
        Vector3f fwd = forward();
        Vector3f right = new Vector3f((float) Math.cos(yaw), 0, (float) Math.sin(yaw));

        Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(FOV), width / (float) height, 0.04f, FAR_PLANE);
        Matrix4f view = new Matrix4f().lookAt(eye, new Vector3f(eye).add(fwd), new Vector3f(0, 1, 0));
        FrustumIntersection frustum = new FrustumIntersection(new Matrix4f(proj).mul(view));

        Vector3f lightPos = new Vector3f(eye).add(right.x * 0.12f, -0.1f, right.z * 0.12f);

        float flash = 0f;
        if (flashOn && state != State.DEAD) {
            flash = 1f;
            if (!inMenu && monsterVisible && monsterDist < 10f) {
                flash = rnd.nextFloat() < 0.5f ? 0.15f + rnd.nextFloat() * 0.5f : 1f;
            }
        }

        if (LEVELS[levelIndex].night) stars.draw(proj, view, time, width / (float) height);   // atrás de tudo: o mapa desenha por cima

        shader.use();
        shader.setInt("uTex", 0);
        setSceneUniforms(shader, proj, view, eye, lightPos, fwd, flash);

        // mapa: só os pedaços perto e na frente da câmera
        shader.setMat4("uModel", new Matrix4f());
        shader.setFloat("uEmissive", 0f);
        mapMesh.draw(eye, DRAW_DIST, frustum, shader, occlusionOn && !terrain ? this::occluderBlocks : null);
        shader.setInt("uHasTex", 0);

        // Selos (totens): flutuam onde ficavam os papéis, giram devagar e brilham em vermelho
        sealGlows.clear();
        for (float[] p : pages) {
            if (!pageVisible(p)) continue;
            if (dist(p[0], p[1], eye.x, eye.z) > DRAW_DIST) continue;
            float gy = groundYOr(p[0], p[1], 0f);
            float sealBob = (float) Math.sin(time * 1.4f + p[0] * 0.7f) * 0.07f;
            float pulse = 0.5f + 0.5f * (float) Math.sin(time * 1.1f + p[1]);
            if (sealModel != null) {
                Matrix4f m = new Matrix4f()
                    .translate(p[0], gy + 0.62f + sealBob, p[1])
                    .rotateY(time * 0.5f + p[1])
                    .scale(SEAL_SIZE);
                shader.setMat4("uModel", m);
                shader.setInt("uHasTex", sealTex != 0 ? 1 : 0);
                if (sealTex != 0) {
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, sealTex);
                }
                shader.setVec3("uTint", 1.0f, 0.9f, 0.9f);
                shader.setFloat("uEmissive", 0.16f + 0.10f * pulse);   // um leve brilho vermelho vem do halo; aqui só clareia o modelo
                sealModel.mesh.draw();
                shader.setInt("uHasTex", 0);
                shader.setFloat("uEmissive", 0f);
                sealGlows.add(new float[] {p[0], gy + 0.62f + sealBob + SEAL_SIZE * 0.5f, p[1], 1.25f, 0.28f + 0.16f * pulse});
            } else {
                Matrix4f m = new Matrix4f()
                    .translate(p[0], gy + 1.25f + sealBob, p[1])
                    .rotateY(time * 1.2f + p[1])
                    .scale(0.4f, 0.52f, 0.02f);
                shader.setMat4("uModel", m);
                shader.setVec3("uTint", 0.95f, 0.95f, 0.85f);
                shader.setFloat("uEmissive", 0.35f);
                cube.draw();
            }
        }

        // isqueiro caído no chão (modelo improvisado: corpo de metal + tampa; troque depois por um modelo de verdade)
        if (lighterItem != null && !hasLighter && dist(lighterItem[0], lighterItem[1], eye.x, eye.z) <= DRAW_DIST) {
            float lx = lighterItem[0], lz = lighterItem[1], ly = groundYOr(lx, lz, 0f);
            float spin = time * 0.9f;
            shader.setFloat("uEmissive", 0.18f);
            shader.setMat4("uModel", new Matrix4f().translate(lx, ly + 0.03f, lz).rotateY(spin).rotateZ(1.5708f).scale(0.075f, 0.055f, 0.032f));
            shader.setVec3("uTint", 0.62f, 0.64f, 0.68f);            // corpo: metal
            cube.draw();
            shader.setMat4("uModel", new Matrix4f().translate(lx, ly + 0.03f, lz).rotateY(spin).translate(0f, 0.0525f, 0f).rotateZ(1.5708f).scale(0.022f, 0.052f, 0.030f));
            shader.setVec3("uTint", 0.95f, 0.78f, 0.25f);            // tampa dourada
            cube.draw();
            shader.setFloat("uEmissive", 0f);
        }

        // monstro (se forma / se desfaz em fumaça) e as partículas
        float dissolve = monsterActive ? monsterFade : (vanishT > 0f ? Math.min(1f, vanishT / VANISH_TIME) : 0f);
        if (dissolve > 0.001f && dist(mx, mz, eye.x, eye.z) <= DRAW_DIST) {
            drawMonster(proj, view, eye, lightPos, fwd, flash, dissolve);
        }
        // eixos da câmera (direita = frente x cima do mundo; cima = direita x frente)
        float rl = (float) Math.sqrt(fwd.x * fwd.x + fwd.z * fwd.z);
        float rx = rl > 1e-5f ? -fwd.z / rl : 1f, rz = rl > 1e-5f ? fwd.x / rl : 0f;
        float ux = -rz * fwd.y, uy = rz * fwd.x - rx * fwd.z, uz = rx * fwd.y;
        float ul = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (ul > 1e-5f) { ux /= ul; uy /= ul; uz /= ul; } else { ux = 0f; uy = 1f; uz = 0f; }
        Vector3f camRight = new Vector3f(rx, 0f, rz);
        Vector3f camUp = new Vector3f(ux, uy, uz);
        fx.draw(proj, view, camRight, camUp);
        float[] glint = lighterItem != null && !hasLighter ? new float[] {lighterItem[0], groundYOr(lighterItem[0], lighterItem[1], 0f), lighterItem[1]} : null;
        fireFx.draw(proj, view, camRight, camUp, fires, time, glint);
        sealGlow.draw(proj, view, camRight, camUp, sealGlows);
    }

    private void drawMonster(Matrix4f proj, Matrix4f view, Vector3f eye, Vector3f lightPos, Vector3f fwd, float flash, float dissolve) {
        if (monsterModel != null) {
            if (animFade >= 1f) {
                monsterModel.evaluate(animCur, animCurPhase, animCur, animCurPhase, 0f, boneMats);
            } else {
                monsterModel.evaluate(animPrev, animPrevPhase, animCur, animCurPhase, animFade, boneMats);
            }
            Shader ms = monsterModel.shader;
            ms.use();
            setSceneUniforms(ms, proj, view, eye, lightPos, fwd, flash);
            float grow = Math.max(0.001f, Math.min(1f, dissolve));
            grow = grow * grow * (3f - 2f * grow);                       // entra e sai suavemente
            ms.setMat4("uModel", new Matrix4f().translate(mx, groundYOr(mx, mz, 0f), mz).rotateY(monsterYaw)
                .scale(MONSTER_HEIGHT * (0.55f + 0.45f * grow), MONSTER_HEIGHT * grow, MONSTER_HEIGHT * (0.55f + 0.45f * grow)));
            monsterModel.draw(boneMats);
        } else {
            // sem o modelo: duas caixas (corpo e cabeça)
            float ang = (float) Math.atan2(px - mx, pz - mz);
            shader.setMat4("uModel", new Matrix4f().translate(mx, groundYOr(mx, mz, 0f) + 1.1f, mz).rotateY(ang).scale(0.5f, 2.2f, 0.3f));
            shader.setVec3("uTint", 0.04f, 0.04f, 0.05f);
            shader.setFloat("uEmissive", 0f);
            cube.draw();
            shader.setMat4("uModel", new Matrix4f().translate(mx, groundYOr(mx, mz, 0f) + 2.4f, mz).rotateY(ang).scale(0.35f, 0.45f, 0.35f));
            shader.setVec3("uTint", 0.8f, 0.8f, 0.8f);
            cube.draw();
        }
    }

    /** Câmera, lanterna, luz ambiente e névoa: iguais para o mapa e para o monstro. */
    private void setSceneUniforms(Shader sh, Matrix4f proj, Matrix4f view, Vector3f eye,
                                  Vector3f lightPos, Vector3f fwd, float flash) {
        sh.setMat4("uProj", proj);
        sh.setMat4("uView", view);
        sh.setVec3("uCam", eye.x, eye.y, eye.z);
        sh.setVec3("uLightPos", lightPos.x, lightPos.y, lightPos.z);
        sh.setVec3("uLightDir", fwd.x, fwd.y, fwd.z);
        sh.setFloat("uFlash", flash);
        sh.setFloat("uInner", (float) Math.cos(Math.toRadians(FLASH_INNER_DEG)));
        sh.setFloat("uOuter", (float) Math.cos(Math.toRadians(FLASH_OUTER_DEG)));
        sh.setFloat("uRange", FLASH_RANGE);
        if (state == State.DEAD) sh.setVec3("uAmbient", 0.35f, 0f, 0f);
        else sh.setVec3("uAmbient", 0.012f, 0.014f, 0.022f);
        float[] fogc = fogColor();
        sh.setVec3("uFogColor", fogc[0], fogc[1], fogc[2]);
        sh.setFloat("uFogStart", FOG_START);
        sh.setFloat("uFogEnd", FOG_END);
        sh.setFloat("uFireR", FIRE_LIGHT_RADIUS);
        for (int i = 0; i < 3; i++) {
            if (i < fires.size()) {
                FireFx.Fire f = fires.get(i);
                sh.setVec3("uFirePos[" + i + "]", f.x, f.y, f.z);
                sh.setFloat("uFireI[" + i + "]", f.intensity(time) * (0.8f + 0.2f * f.scale));
            } else {
                sh.setFloat("uFireI[" + i + "]", 0f);
            }
        }
    }

    // ------------------------------------------------------------------
    // Renderização 2D (HUD e menu)
    // ------------------------------------------------------------------

    /** Copia o que está na tela (o mundo, antes do menu e do HUD) e reduz para a miniatura de um save. */
    private BufferedImage grabThumb() {
        try {
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(width * height * 4);
            glPixelStorei(GL_PACK_ALIGNMENT, 1);
            glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, buf);
            byte[] arr = new byte[width * height * 4];
            buf.get(arr);
            return SaveGame.makeThumb(arr, width, height);
        } catch (RuntimeException e) {
            System.err.println("Não consegui capturar a tela para a miniatura: " + e);
            return null;
        }
    }

    private void renderUi() {
        if (captureThumb) {
            captureThumb = false;
            menuThumb = grabThumb();
        }
        ui.begin(width, height);
        if (inMenu) drawMenu();
        else if (state == State.DIALOGUE) drawDialogue();
        else if (state == State.CREDITS) drawCredits();
        else drawHud();
        if (brightness < 0.995f) ui.rect(0, 0, width, height, 0f, 0f, 0f, (1f - brightness) * 1.1f);
        else if (brightness > 1.005f) ui.lift(width, height, (brightness - 1f) * 0.35f);
        ui.end();
    }

    /** Barra com moldura, fundo escuro e degradê. */
    private void drawBar(float x, float y, float w, float h, float frac,
                         float r, float g, float b, float alpha) {
        frac = Math.max(0f, Math.min(1f, frac));
        ui.rect(x - 2, y - 2, w + 4, h + 4, 0f, 0f, 0f, 0.80f * alpha);
        ui.rect(x, y, w, h, 0.10f, 0.10f, 0.11f, 0.90f * alpha);
        if (frac > 0f) {
            ui.gradient(x, y, w * frac, h, Math.min(1f, r * 1.25f + 0.08f), Math.min(1f, g * 1.25f + 0.08f), Math.min(1f, b * 1.25f + 0.08f), alpha,
                r * 0.70f, g * 0.70f, b * 0.70f, alpha);
            ui.rect(x, y, w * frac, Math.max(1f, h * 0.12f), 1f, 1f, 1f, 0.22f * alpha); // brilho no topo
        }
    }

    /** Barra de vida dividida em um quadradinho por ponto de vida. */
    private void drawHealthBar(float x, float y, float w, float h, float sc) {
        int cells = (int) MAX_HEALTH;
        float gap = 3f * sc;
        float cw = (w - gap * (cells - 1)) / cells;
        boolean low = health <= LOW_HEALTH && health > 0f;
        float pulse = low ? 0.55f + 0.45f * (float) Math.sin(time * (health <= 1f ? 10f : 6f)) : 1f;
        ui.rect(x - 3 * sc, y - 3 * sc, w + 6 * sc, h + 6 * sc, 0f, 0f, 0f, 0.80f);
        for (int i = 0; i < cells; i++) {
            float cx = x + i * (cw + gap);
            ui.rect(cx, y, cw, h, 0.12f, 0.06f, 0.06f, 0.95f);
            if (health >= i + 1) {
                ui.gradient(cx, y, cw, h, 0.98f * pulse, 0.25f * pulse, 0.22f * pulse, 1f, 0.60f * pulse, 0.05f * pulse, 0.07f * pulse, 1f);
                ui.rect(cx, y, cw, Math.max(1f, h * 0.14f), 1f, 1f, 1f, 0.20f);
            }
        }
    }

    private void drawHud() {
        float sc = height / 720f;
        float cx = width / 2f;

        // bordas vermelhas: ao levar dano e piscando enquanto a vida está baixa
        if (state != State.DEAD) {
            if (health <= LOW_HEALTH) {
                float rate = health <= 1f ? 9f : 5f;
                float pulse = 0.5f + 0.5f * (float) Math.sin(time * rate);
                float strength = health <= 1f ? 0.85f : 0.65f;
                ui.vignette(0, 0, width, height, 0.85f, 0f, 0f, (0.30f + 0.70f * pulse) * strength, 0.45f, 1.05f);
            }
            if (hurtFlash > 0f) {
                float h = Math.min(hurtFlash, 1f);
                ui.rect(0, 0, width, height, 0.7f, 0f, 0f, h * 0.18f);
                ui.vignette(0, 0, width, height, 0.9f, 0f, 0f, h * 0.9f, 0.25f, 1.0f);
            }
        }

        // faixa escura no topo para dar leitura à interface
        ui.gradient(0, 0, width, 120 * sc, 0f, 0f, 0f, 0.62f, 0f, 0f, 0f, 0f);

        // ---- topo esquerdo: vida e estamina ----
        float lx = 28 * sc;
        float barX = lx + 96 * sc;
        float barW = 250 * sc;
        int ls = (int) (15 * sc);
        float row1 = 24 * sc, row2 = 58 * sc, bh = 20 * sc;

        ui.text(t("health").toUpperCase(), ls, lx, row1 + (bh - ui.textHeight(ls)) / 2f, 1f, 0.78f, 0.78f, 1f, Ui.LEFT);
        drawHealthBar(barX, row1, barW, bh, sc);
        ui.text((int) Math.ceil(health) + "/" + (int) MAX_HEALTH, ls, barX + barW + 14 * sc, row1 + (bh - ui.textHeight(ls)) / 2f,
            1f, 0.78f, 0.78f, 1f, Ui.LEFT);
        // recuperação de vida (só aparece enquanto você está parado e ferido)
        if (health < MAX_HEALTH && regenTimer > 0f) {
            float f = Math.min(1f, regenTimer / HEALTH_REGEN_TIME);
            ui.rect(barX, row1 + bh + 5 * sc, barW, 2 * sc, 1f, 1f, 1f, 0.10f);
            ui.rect(barX, row1 + bh + 5 * sc, barW * f, 2 * sc, 0.45f, 1f, 0.55f, 0.85f);
        }

        ui.text(t("stamina").toUpperCase(), ls, lx, row2 + (bh - ui.textHeight(ls)) / 2f, 1f, 0.95f, 0.72f, 1f, Ui.LEFT);
        float sf = stamina / MAX_STAMINA;
        if (exhausted) {
            float blink = 0.55f + 0.45f * (float) Math.sin(time * 12f);
            drawBar(barX, row2, barW, bh, sf, 0.95f, 0.45f, 0.10f, blink);
        } else {
            drawBar(barX, row2, barW, bh, sf, 0.95f, 0.78f, 0.15f, 1f);
        }

        // ---- topo direito: páginas, lanterna, depuração ----
        float rx = width - 28 * sc;
        int ps = (int) (30 * sc);
        String pg = collected + "/" + totalPages;
        float pw = ui.textWidth(pg, ps);
        ui.text(pg, ps, rx, 18 * sc, 1f, 1f, 1f, 1f, Ui.RIGHT);
        // ícone de página
        float iw = 22 * sc, ih = 28 * sc, ix = rx - pw - 18 * sc - iw, iy = 22 * sc;
        ui.rect(ix - 1, iy - 1, iw + 2, ih + 2, 0f, 0f, 0f, 0.8f);
        ui.rect(ix, iy, iw, ih, 0.93f, 0.91f, 0.82f, 1f);
        for (int i = 0; i < 4; i++) ui.rect(ix + 4 * sc, iy + (5 + i * 5) * sc, iw - 8 * sc, 1.5f * sc, 0.25f, 0.22f, 0.2f, 0.9f);
        ui.text(t("pages").toUpperCase(), (int) (13 * sc), rx, 18 * sc + ps + 2 * sc, 0.8f, 0.8f, 0.8f, 0.9f, Ui.RIGHT);

        float fy = 84 * sc;
        String fl = t("flashlight") + ": " + (flashOn ? t("on") : t("off")) + "  [" + actionKey(Controls.Action.FLASHLIGHT) + "]";
        if (flashOn) ui.text(fl, (int) (16 * sc), rx, fy, 1f, 0.93f, 0.6f, 1f, Ui.RIGHT);
        else ui.text(fl, (int) (16 * sc), rx, fy, 0.65f, 0.65f, 0.65f, 1f, Ui.RIGHT);
        fy += 24 * sc;
        if (showDebug) {
            String info = "FPS: " + fps + "   Chunks: " + mapMesh.drawnCount() + "/" + mapMesh.totalCount()
                + "   Ocultos: " + mapMesh.occludedCount() + (occlusionOn ? "" : " (F4 desligado)")
                + "   Tris: " + (mapMesh.drawnTriangles() / 1000) + "k";
            ui.text(info, (int) (15 * sc), rx, fy, 0.6f, 1f, 0.6f, 1f, Ui.RIGHT);
            fy += 22 * sc;
            String pos = String.format(java.util.Locale.ROOT, "Fase %d   Pos: x %.1f  y %.1f  z %.1f   Olhar: %.0f\u00B0 / %.0f\u00B0",
                levelIndex + 1, px, py, pz, Math.toDegrees(yaw), Math.toDegrees(pitch));
            ui.text(pos, (int) (15 * sc), rx, fy, 0.6f, 1f, 0.6f, 1f, Ui.RIGHT);
            fy += 22 * sc;
            ui.text(collisionDebug(), (int) (15 * sc), rx, fy, 1f, 0.85f, 0.4f, 1f, Ui.RIGHT);
        }

        // isqueiro: ícone, tecla C e barra de recarga (fica embaixo das barras de vida e estamina)
        if (hasLighter) {
            float lx2 = 28 * sc, ly2 = 92 * sc, lh = 20 * sc;
            int ls2 = (int) (15 * sc);
            boolean ready = fireCooldown <= 0f;
            float pulse = 0.75f + 0.25f * (float) Math.sin(time * 5f);
            ui.text(t("lighter").toUpperCase(), ls2, lx2, ly2 + (lh - ui.textHeight(ls2)) / 2f, 1f, 0.82f, 0.55f, 1f, Ui.LEFT);
            float bx = lx2 + 96 * sc, bw = 250 * sc;
            if (ready) drawBar(bx, ly2, bw, lh, 1f, 1f, 0.55f, 0.12f, pulse);
            else drawBar(bx, ly2, bw, lh, 1f - fireCooldown / FIRE_COOLDOWN, 0.55f, 0.30f, 0.12f, 1f);
            String lkName = actionKey(Controls.Action.LIGHTER);
            float kk = lh + 2 * sc, kkw = Math.max(kk, ui.textWidth(lkName, (int) (16 * sc)) + 12 * sc);
            ui.rect(bx + bw + 14 * sc, ly2 - 1 * sc, kkw, kk, 0.18f, 0.16f, 0.08f, 0.9f);
            ui.text(lkName, (int) (16 * sc), bx + bw + 14 * sc + kkw / 2f, ly2 + (lh - ui.textHeight((int) (16 * sc))) / 2f,
                ready ? 1f : 0.55f, ready ? 0.9f : 0.5f, ready ? 0.45f : 0.4f, 1f, Ui.CENTER);
        }
        // sinalizador de Selos: 5 barras que acendem conforme chega perto; pisca a cada apito
        if (radarOn && state == State.PLAYING) {
            float rx2 = 28 * sc, ry2 = (hasLighter ? 122 : 92) * sc, rh = 20 * sc;
            int rs = (int) (15 * sc);
            boolean on = radarDist <= RADAR_RANGE;
            float near = on ? 1f - Math.max(0f, Math.min(1f, (radarDist - 2f) / (RADAR_RANGE - 2f))) : 0f;
            float lit = radarFlash * 0.55f;
            ui.text(t("radar"), rs, rx2, ry2 + (rh - ui.textHeight(rs)) / 2f, 1f, 0.45f + lit, 0.45f + lit, 1f, Ui.LEFT);
            float bx = rx2 + 96 * sc, bw = 44 * sc;
            for (int i = 0; i < 5; i++) {
                boolean active = on && near * 5f > i + 0.15f;
                float a = active ? 0.55f + 0.45f * radarFlash : 0.18f;
                ui.rect(bx + i * (bw + 6 * sc), ry2, bw, rh, active ? 1f : 0.35f, active ? 0.12f + 0.4f * radarFlash : 0.12f, active ? 0.10f : 0.12f, a);
            }
        }
        if (hudMsgT > 0f && state == State.PLAYING) {
            ui.text(hudMsg, (int) (22 * sc), cx, height * 0.78f, 1f, 0.88f, 0.55f, Math.min(1f, hudMsgT * 1.5f), Ui.CENTER);
        }

        // mira
        ui.rect(cx - 3 * sc, height / 2f - 3 * sc, 6 * sc, 6 * sc, 0f, 0f, 0f, 0.45f);
        ui.rect(cx - 2 * sc, height / 2f - 2 * sc, 4 * sc, 4 * sc, 1f, 1f, 1f, 0.65f);

        // "Pressione Z": tecla desenhada + texto
        if (state == State.PLAYING && (nearestInteractable() >= 0 || lighterNear() || scarecrowNear())) {
            int ts = (int) (26 * sc);
            String label = t(nearestInteractable() >= 0 ? "collect" : lighterNear() ? "takelighter" : "examine");
            float key = 54 * sc;
            float tw = ui.textWidth(label, ts);
            float total = key + 18 * sc + tw;
            float kx = cx - total / 2f, ky = height * 0.64f;
            float glow = 0.75f + 0.25f * (float) Math.sin(time * 4f);
            ui.rect(kx - 3 * sc, ky - 3 * sc, key + 6 * sc, key + 6 * sc + 4 * sc, 0f, 0f, 0f, 0.8f);
            ui.rect(kx, ky + 4 * sc, key, key, 0.35f, 0.30f, 0.12f, 1f);                       // sombra da tecla
            ui.gradient(kx, ky, key, key, 1f, 0.95f, 0.55f, glow, 0.90f, 0.72f, 0.20f, glow);  // topo da tecla
            String ik = actionKey(Controls.Action.INTERACT);
            int ks = (int) (34 * sc);
            while (ks > 12 && ui.textWidth(ik, ks) > key - 10 * sc) ks--;                   // nomes longos (Enter, Shift...) encolhem para caber na tecla
            ui.text(ik, ks, kx + key / 2f, ky + (key - ui.textHeight(ks)) / 2f - 2 * sc,
                0.15f, 0.10f, 0.02f, 1f, Ui.CENTER);
            ui.text(label, ts, kx + key + 18 * sc, ky + (key - ui.textHeight(ts)) / 2f, 1f, 1f, 1f, 1f, Ui.LEFT);
        }

        // fim de jogo / fase
        if (state == State.DEAD) {
            float dt0 = (float) (glfwGetTime() - deadAt);
            float fa = Math.min(1f, dt0 / 1.2f);                                           // tudo escurece e avermelha
            float fb = Math.max(0f, Math.min(1f, (dt0 - 0.7f) / 0.9f));                     // o título e o resto entram depois
            float fc = Math.max(0f, Math.min(1f, (dt0 - 1.6f) / 0.7f));                     // por último, o convite para tentar de novo
            ui.gradient(0, 0, width, height, 0.22f, 0f, 0f, 0.60f * fa, 0f, 0f, 0f, 0.88f * fa);
            ui.vignette(0, 0, width, height, 0.55f, 0f, 0f, 0.95f * fa, 0.18f, 1f);
            float pulse = 0.88f + 0.12f * (float) Math.sin(dt0 * 2.4);
            float ty = height * 0.30f + (1f - fb) * 14 * sc;                               // sobe um pouco ao aparecer
            int tsz = (int) (92 * sc);
            String title = t("dead");
            for (int k = 0; k < 6; k++) {                                                   // brilho escuro em volta das letras
                float ang = k * 1.0472f;
                ui.text(title, tsz, cx + (float) Math.cos(ang) * 5 * sc, ty + (float) Math.sin(ang) * 5 * sc, 0.45f, 0f, 0f, 0.28f * fb, Ui.CENTER);
            }
            ui.text(title, tsz, cx, ty, 0.93f * pulse, 0.08f, 0.08f, fb, Ui.CENTER);
            float ly = ty + ui.textHeight(tsz) + 22 * sc;
            float lw = 380 * sc * fb;
            ui.rect(cx - lw, ly, lw * 2, 2 * sc, 0.75f, 0.08f, 0.08f, 0.55f * fb);          // linha que abre do centro
            ui.rect(cx - 5 * sc, ly - 4 * sc, 10 * sc, 10 * sc, 0.9f, 0.1f, 0.1f, fb);        // marca no meio
            ui.text(t("dead_sub"), (int) (28 * sc), cx, ly + 26 * sc, 0.80f, 0.74f, 0.74f, 0.85f * fb, Ui.CENTER);
            // convite: tecla + texto (a tecla respira)
            float kq = 46 * sc, ky2 = ly + 110 * sc, glow2 = 0.75f + 0.25f * (float) Math.sin(dt0 * 3.2);
            String rk = actionKey(Controls.Action.RESTART);
            int rs = (int) (28 * sc);
            while (rs > 12 && ui.textWidth(rk, rs) > kq - 10 * sc) rs--;
            String lbl = t("dead_retry");
            int dls = (int) (26 * sc);
            float totalW = kq + 18 * sc + ui.textWidth(lbl, dls);
            float kx2 = cx - totalW / 2f;
            ui.rect(kx2 - 3 * sc, ky2 - 3 * sc, kq + 6 * sc, kq + 6 * sc, 0.8f, 0.1f, 0.1f, 0.45f * fc * glow2);
            ui.gradient(kx2, ky2, kq, kq, 0.95f, 0.88f, 0.88f, fc, 0.62f, 0.50f, 0.50f, fc);
            ui.text(rk, rs, kx2 + kq / 2f, ky2 + (kq - ui.textHeight(rs)) / 2f - 2 * sc, 0.12f, 0.02f, 0.02f, fc, Ui.CENTER);
            ui.text(lbl, dls, kx2 + kq + 18 * sc, ky2 + (kq - ui.textHeight(dls)) / 2f, 0.95f, 0.95f, 0.95f, fc, Ui.LEFT);
        } else if (state == State.WON) {
            ui.gradient(0, 0, width, height, 0f, 0.08f, 0.03f, 0.50f, 0f, 0f, 0f, 0.75f);
            boolean more = levelIndex + 1 < LEVELS.length;
            ui.text(t(more ? "won" : "alldone"), (int) (66 * sc), cx, height * 0.32f, 0.45f, 1f, 0.55f, 1f, Ui.CENTER);
            ui.rect(cx - 160 * sc, height * 0.32f + 96 * sc, 320 * sc, 2 * sc, 0.4f, 0.9f, 0.5f, 0.7f);
            ui.text(String.format(t(more ? "next" : "restart"), actionKey(more ? Controls.Action.INTERACT : Controls.Action.RESTART)), (int) (26 * sc), cx, height * 0.32f + 118 * sc, 0.95f, 0.95f, 0.95f, 1f, Ui.CENTER);
        }
    }

    // ---- fundo do menu: imagem da protagonista, luz falhando e partículas brancas caindo ----
    private float flickerLevel = 1f, flickerNextChange, flickerBurstEnd, flickerNextBurst = 2.5f, menuFxT;
    private static final int PARTICLES = 120;
    private final float[] pX = new float[PARTICLES], pY = new float[PARTICLES], pS = new float[PARTICLES],
        pV = new float[PARTICLES], pP = new float[PARTICLES], pA = new float[PARTICLES];
    private boolean particlesInit;

    /** Luz falhando: quase sempre acesa com um tremor leve; de tempos em tempos uma rajada de quedas bruscas. */
    private void updateFlicker(float dt) {
        if (!flicker) {
            flickerLevel = 1f;
            return;
        }
        if (time >= flickerBurstEnd && time >= flickerNextBurst) {
            flickerBurstEnd = time + 0.30f + rnd.nextFloat() * 0.55f;
            flickerNextBurst = flickerBurstEnd + 2.5f + rnd.nextFloat() * 5.5f;
            flickerNextChange = 0f;
        }
        if (time < flickerBurstEnd) {
            if (time >= flickerNextChange) {
                flickerNextChange = time + 0.06f + rnd.nextFloat() * 0.10f;
                flickerLevel = rnd.nextFloat() < 0.35f ? 0.55f + rnd.nextFloat() * 0.3f : 0.10f + rnd.nextFloat() * 0.35f;
            }
        } else {
            float target = 0.90f + 0.10f * (float) Math.sin(time * 37f) * (float) Math.sin(time * 11f);   // tremida leve
            flickerLevel += (target - flickerLevel) * Math.min(1f, dt * 25f);
        }
    }

    private void drawParticles(float dt, float sc, float light) {
        if (!particlesInit) {
            particlesInit = true;
            for (int i = 0; i < PARTICLES; i++) {
                pX[i] = rnd.nextFloat();
                pY[i] = rnd.nextFloat();
                pS[i] = 1.4f + rnd.nextFloat() * 3.2f;
                pV[i] = 0.010f + rnd.nextFloat() * 0.028f;          // fração da altura por segundo: queda lenta
                pP[i] = rnd.nextFloat() * 6.28f;
                pA[i] = 0.25f + rnd.nextFloat() * 0.5f;
            }
        }
        for (int i = 0; i < PARTICLES; i++) {
            pY[i] += pV[i] * dt;
            pX[i] += (float) Math.sin(time * 0.5f + pP[i]) * 0.006f * dt;
            if (pY[i] > 1.03f) {
                pY[i] = -0.03f;
                pX[i] = rnd.nextFloat();
            }
            float sz = pS[i] * sc;
            ui.rect(pX[i] * width, pY[i] * height, sz, sz, 1f, 1f, 1f, pA[i] * light);
        }
    }

    private void drawMenuBackground(float dt, float sc, float light) {
        ui.rect(0, 0, width, height, 0.01f, 0.01f, 0.015f, 1f);
        TextureLib.Image bg = dlgTextures.getImage(MENU_BG);
        if (bg != null) {
            float k = Math.max(width / (float) bg.w, height / (float) bg.h);          // preenche a tela, cortando o que passar
            float w = bg.w * k, h = bg.h * k;
            ui.image(bg.id, width - w, (height - h) / 2f, w, h, Math.min(1f, light));  // ancorada na direita: a protagonista nunca é cortada
        } else {
            ui.gradient(0, 0, width, height, 0.02f, 0.02f, 0.04f, 1f, 0.07f, 0.01f, 0.01f, 1f);
        }
        // sombra à esquerda, onde ficam o logo e os botões
        int strips = 20;
        float shadeW = width * 0.55f;
        for (int i = 0; i < strips; i++) {
            float a = 0.55f * (1f - i / (float) strips) * (1f - i / (float) strips);
            ui.rect(shadeW * i / strips, 0, shadeW / strips + 1f, height, 0f, 0f, 0f, a);
        }
        ui.vignette(0, 0, width, height, 0f, 0f, 0f, 0.75f, 0.45f, 1.15f);
        drawParticles(dt, sc, light);
    }

    private static final String MENU_BG = "ui/menu.png", MENU_LOGO = "ui/logo.png";

    private static final float MENU_MOVE_VOL = 0.45f;          // som baixo, mas audível, ao trocar de opção (0 a 1)
    private int menuMoveSig = -1, menuMoveSigPage = -1;

    /** Toca o "tic" quando a opção escolhida muda dentro da mesma tela do menu (teclado ou mouse). */
    private void menuMoveSound(boolean reopened) {
        int sig = menuSel + slotSel * 16 + slotMenuSel * 256 + ctlRow * 4096 + ctlSlot * 65536 + (slotMenu ? 1 << 20 : 0) + (confirmAction != 0 ? 1 << 21 : 0);
        if (!reopened && menuPage == menuMoveSigPage && sig != menuMoveSig && sfx != null) sfx.play("Menu_Move", MENU_MOVE_VOL);
        menuMoveSig = sig;
        menuMoveSigPage = menuPage;
    }

    private void drawMenu() {
        float sc = height / 720f;
        menuMoveSound(time - menuFxT > 0.25f);                      // menu recém-aberto: só memoriza, sem som
        float dt = Math.min(0.1f, Math.max(0f, time - menuFxT));
        menuFxT = time;
        updateFlicker(dt);
        float light = flickerLevel;                                // fundo, logo e partículas piscam com tudo
        float uiLight = 0.55f + 0.45f * light;                     // os botões piscam menos, para continuarem legíveis

        hits.clear();                                              // as áreas clicáveis são refeitas a cada quadro
        drawMenuBackground(dt, sc, light);
        if (menuPage == 2 || menuPage == 5) {
            ui.rect(0, 0, width, height, 0f, 0f, 0f, 0.55f);        // escurece a imagem para a tela ficar legível
            if (menuPage == 2) drawSlots();
            else drawControls();
            drawVersion(sc, 1f);
            return;
        }

        float x0 = width * 0.07f;                                  // coluna da esquerda
        float colW = Math.min(width * 0.36f, 560 * sc);

        // logo
        TextureLib.Image logo = dlgTextures.getImage(MENU_LOGO);
        float logoY = height * 0.09f, logoH;
        if (logo != null) {
            float lw = colW * 1.08f;
            logoH = lw * logo.h / logo.w;
            ui.image(logo.id, x0 - colW * 0.04f, logoY, lw, logoH, Math.min(1f, 0.15f + light));
        } else {
            logoH = 80 * sc;
            ui.text("The Angel's Curse", (int) (54 * sc), x0, logoY, 0.90f, 0.90f, 0.92f, light, Ui.LEFT);
        }
        ui.rect(x0, logoY + logoH + 14 * sc, colW, 2 * sc, 0.75f, 0.1f, 0.1f, 0.85f * uiLight);

        String[] items;
        String[] values = null;
        float[] bars = null;                                       // 0..1 nas linhas com barra (volume e brilho)
        float y = logoY + logoH + 44 * sc;
        if (menuPage == 0) {
            items = new String[] {t(gameStarted ? "continue" : "play"), t("load"), t("settings"), t("support"), t("quit")};
        } else if (menuPage == 3) {
            items = new String[] {t("language"), t("display"), t("brightness"), t("sfxvol"), t("musicvol"), t("flicker"), t("controls") + "  \u25B8", t("back")};
            values = new String[] {lang.label, t(fullscreen ? "fullscreen" : "windowed"), Math.round(brightness * 100) + "%",
                Math.round(sfxVol * 100) + "%", Math.round(musicVol * 100) + "%", t(flicker ? "on" : "off"), null, null};
            bars = new float[] {-1, -1, brightness - 0.5f, sfxVol, musicVol, -1, -1, -1};
        } else if (menuPage == 4) {
            items = new String[] {t("back")};
            y = drawSupport(x0, y, colW, sc, uiLight, light);
        } else {
            ui.text(t("language"), (int) (30 * sc), x0, y - 8 * sc, 0.70f, 0.70f, 0.74f, uiLight, Ui.LEFT);
            y += 40 * sc;
            Lang[] all = Lang.values();
            items = new String[all.length + 1];
            for (int i = 0; i < all.length; i++) items[i] = all[i].label + (lang == all[i] ? "  \u2022" : "");
            items[all.length] = t("back");
        }

        float rowH = (menuPage == 3 ? 52 : 66) * sc, boxW = (menuPage == 3 ? colW * 1.35f : colW);
        int size = (int) ((menuPage == 3 ? 26 : 34) * sc);
        for (int i = 0; i < items.length; i++) {
            boolean sel = i == menuSel;
            float ty = y + (rowH - ui.textHeight(size)) / 2f - 4 * sc;
            float bh = rowH - 8 * sc;
            if (bars != null && bars[i] >= 0f) hits.add(new float[] {x0, y, boxW, bh, i, x0 + 26 * sc, boxW - 52 * sc});
            else hits.add(new float[] {x0, y, boxW, bh, i, 0f, 0f});
            if (sel) {
                float pulse = 0.75f + 0.25f * (float) Math.sin(time * 4f);
                ui.gradient(x0, y, boxW, bh, 0.60f, 0.08f, 0.08f, 0.55f * pulse * uiLight, 0.25f, 0.02f, 0.02f, 0.35f * pulse * uiLight);
                ui.rect(x0, y, 5 * sc, bh, 1f, 0.25f, 0.2f, uiLight);
                ui.text(items[i], size, x0 + 26 * sc, ty, 1f, 0.92f, 0.55f, uiLight, Ui.LEFT);
            } else {
                ui.text(items[i], size, x0 + 26 * sc, ty, 0.80f, 0.80f, 0.82f, uiLight, Ui.LEFT);
            }
            if (values != null && values[i] != null) {
                float vr = sel ? 1f : 0.62f, vg = sel ? 0.92f : 0.62f, vb = sel ? 0.55f : 0.66f;
                ui.text((sel && i >= 1 ? "<  " : "") + values[i] + (sel && i >= 1 ? "  >" : ""), size, x0 + boxW - 18 * sc, ty,
                    vr, vg, vb, uiLight, Ui.RIGHT);
                if (bars[i] >= 0f) {
                    float bw = boxW - 52 * sc;
                    ui.rect(x0 + 26 * sc, y + bh - 7 * sc, bw, 3 * sc, 0.25f, 0.25f, 0.28f, 0.8f * uiLight);
                    ui.rect(x0 + 26 * sc, y + bh - 7 * sc, bw * Math.max(0f, Math.min(1f, bars[i])), 3 * sc,
                        sel ? 1f : 0.7f, sel ? 0.35f : 0.2f, 0.2f, uiLight);
                }
            }
            y += rowH;
        }
        if (menuMsgT > 0f) {
            ui.text(menuMsg, (int) (22 * sc), x0, height - 96 * sc, 1f, 0.85f, 0.45f, Math.min(1f, menuMsgT * 2f), Ui.LEFT);
        }
        drawVersion(sc, light);
        if (!missingTextures.isEmpty()) {
            String msg = t("missingtex") + ": " + missingTextures;
            if (msg.length() > 110) msg = msg.substring(0, 107) + "...";
            ui.text(msg, (int) (15 * sc), x0, height - 60 * sc, 1f, 0.75f, 0.3f, 1f, Ui.LEFT);
        }
    }


    // ------------------------------------------------------------------
    // Teclas personalizáveis: nomes e tela "Controles"
    // ------------------------------------------------------------------

    /** Nome de uma tecla para mostrar na tela (as setas são escritas por extenso, no idioma do jogo). */
    private String keyName(int key) {
        return switch (key) {
            case 265 -> t("key_up");
            case 264 -> t("key_down");
            case 263 -> t("key_left");
            case 262 -> t("key_right");
            default -> Controls.name(key);
        };
    }

    /** Nome da primeira tecla da ação ("?" se estiver sem tecla). */
    private String actionKey(Controls.Action a) {
        int k = controls.get(a, 0) >= 0 ? controls.get(a, 0) : controls.get(a, 1);
        return k < 0 ? "?" : keyName(k);
    }

    private static final int CTL_ROWS = Controls.ACTIONS.length, CTL_RESET = CTL_ROWS, CTL_BACK = CTL_ROWS + 1;   // linhas 0-7 coluna esquerda, 8.. coluna direita

    private void ctlKey(int key) {
        if (ctlCapture) {                                              // esperando a nova tecla
            Controls.Action a = Controls.ACTIONS[ctlRow];
            if (key == GLFW_KEY_ESCAPE) {
                ctlCapture = false;
            } else if (key == GLFW_KEY_BACKSPACE || key == GLFW_KEY_DELETE) {
                controls.clear(a, ctlSlot);
                ctlCapture = false;
                saveSettings();
            } else if (Controls.reserved(key)) {
                showMenuMsg(t("ctl_reserved"));
            } else if (!Controls.assignable(key)) {
                showMenuMsg(t("ctl_invalid"));
            } else {
                Controls.Action lost = controls.assign(a, ctlSlot, key);
                ctlCapture = false;
                saveSettings();
                if (lost != null) showMenuMsg(String.format(t("ctl_moved"), keyName(key), t("ctl_" + lost.id)));
            }
            return;
        }
        switch (key) {
            case GLFW_KEY_ESCAPE -> ctlBack();
            case GLFW_KEY_UP, GLFW_KEY_W -> ctlRow = ctlRow == CTL_RESET ? 7 : ctlRow == CTL_BACK ? CTL_ROWS - 1 : ctlRow == 0 ? CTL_RESET : ctlRow == 8 ? CTL_BACK : ctlRow - 1;
            case GLFW_KEY_DOWN, GLFW_KEY_S -> ctlRow = ctlRow == 7 ? CTL_RESET : ctlRow == CTL_ROWS - 1 ? CTL_BACK : ctlRow == CTL_RESET ? 0 : ctlRow == CTL_BACK ? 8 : ctlRow + 1;
            case GLFW_KEY_LEFT, GLFW_KEY_A -> {
                if (ctlRow >= CTL_ROWS) ctlRow = CTL_RESET;
                else if (ctlSlot == 1) ctlSlot = 0;
                else if (ctlRow >= 8) {
                    ctlRow -= 8;
                    ctlSlot = 1;
                }
            }
            case GLFW_KEY_RIGHT, GLFW_KEY_D -> {
                if (ctlRow >= CTL_ROWS) ctlRow = CTL_BACK;
                else if (ctlSlot == 0) ctlSlot = 1;
                else if (ctlRow < 8) {
                    ctlRow = Math.min(ctlRow + 8, CTL_ROWS - 1);
                    ctlSlot = 0;
                }
            }
            case GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE -> {
                if (ctlRow < CTL_ROWS) {
                    controls.clear(Controls.ACTIONS[ctlRow], ctlSlot);
                    saveSettings();
                }
            }
            default -> {
                if (isConfirmKey(key)) ctlActivate();
            }
        }
    }

    private void ctlActivate() {
        if (ctlRow < CTL_ROWS) {
            ctlCapture = true;
        } else if (ctlRow == CTL_RESET) {
            controls.resetAll();
            saveSettings();
            showMenuMsg(t("ctl_resetdone"));
        } else {
            ctlBack();
        }
    }

    /** Sai da tela Controles de volta para as Configurações. */
    private void ctlBack() {
        menuPage = 3;
        menuSel = 6;
    }

    /** Tela Controles: duas colunas de ações, cada uma com dois espaços de tecla clicáveis. */
    private void drawControls() {
        float u = Math.min(height / 720f, width / 1280f);
        float cx = width / 2f;
        ui.text(t("controls"), (int) (40 * u), cx, height * 0.04f, 0.90f, 0.90f, 0.92f, 1f, Ui.CENTER);
        ui.rect(cx - 160 * u, height * 0.04f + 54 * u, 320 * u, 2 * u, 0.75f, 0.1f, 0.1f, 0.85f);

        float gap = 24 * u, cw = Math.min(560 * u, (width * 0.94f - gap) / 2f);
        float gx = cx - (cw * 2 + gap) / 2f, y0 = height * 0.04f + 84 * u, rowH = 50 * u;
        float kw = 124 * u, kh = rowH - 14 * u;
        for (int i = 0; i < CTL_ROWS; i++) {
            Controls.Action a = Controls.ACTIONS[i];
            float bx = gx + (i / 8) * (cw + gap), by = y0 + (i % 8) * rowH, bh = rowH - 6 * u;
            boolean rowSel = ctlRow == i;
            if (rowSel) {
                float pulse = 0.75f + 0.25f * (float) Math.sin(time * 4f);
                ui.gradient(bx, by, cw, bh, 0.45f, 0.08f, 0.08f, 0.50f * pulse, 0.18f, 0.02f, 0.02f, 0.30f * pulse);
                ui.rect(bx, by, 4 * u, bh, 1f, 0.25f, 0.2f, 1f);
            } else {
                ui.rect(bx, by, cw, bh, 0.05f, 0.04f, 0.06f, 0.78f);
            }
            ui.text(t("ctl_" + a.id), (int) (19 * u), bx + 16 * u, by + (bh - ui.textHeight((int) (19 * u))) / 2f - 2 * u,
                rowSel ? 1f : 0.82f, rowSel ? 0.92f : 0.82f, rowSel ? 0.55f : 0.85f, 1f, Ui.LEFT);
            for (int s = 0; s < Controls.SLOTS; s++) {
                float kx = bx + cw - 12 * u - kw - (1 - s) * (kw + 10 * u), ky = by + (bh - kh) / 2f;
                boolean cell = rowSel && ctlSlot == s;
                boolean waiting = cell && ctlCapture;
                hits.add(new float[] {kx, ky, kw, kh, 1000 + i * 2 + s, 0f, 0f});
                ui.rect(kx - 2 * u, ky - 2 * u, kw + 4 * u, kh + 4 * u, cell ? 1f : 0.30f, cell ? 0.85f : 0.30f, cell ? 0.35f : 0.34f, cell ? 1f : 0.8f);
                ui.rect(kx, ky, kw, kh, waiting ? 0.22f : 0.08f, waiting ? 0.16f : 0.08f, waiting ? 0.04f : 0.11f, 1f);
                int key = controls.get(a, s);
                String txt;
                float r = 0.90f, gg = 0.90f, b = 0.93f;
                if (waiting) {
                    txt = (time % 1f < 0.5f) ? "\u2022 \u2022 \u2022" : "";
                    r = 1f; gg = 0.85f; b = 0.40f;
                } else if (key < 0) {
                    txt = t("key_none");
                    r = 0.40f; gg = 0.40f; b = 0.44f;
                } else {
                    txt = keyName(key);
                    if (controls.conflicts(a, s)) { r = 1f; gg = 0.35f; b = 0.30f; }
                }
                int ts = (int) (18 * u);
                while (ts > 9 && ui.textWidth(txt, ts) > kw - 10 * u) ts--;
                ui.text(txt, ts, kx + kw / 2f, ky + (kh - ui.textHeight(ts)) / 2f - 1.5f * u, r, gg, b, 1f, Ui.CENTER);
            }
        }
        // botões: restaurar (coluna da esquerda) e voltar (coluna da direita)
        float byBtn = y0 + 8 * rowH + 10 * u, bhBtn = 50 * u;      // a coluna da esquerda tem 8 linhas, a da direita menos
        String[] btn = {t("ctl_reset"), t("back")};
        for (int k = 0; k < 2; k++) {
            float bx = gx + k * (cw + gap);
            boolean on = ctlRow == CTL_ROWS + k;
            hits.add(new float[] {bx, byBtn, cw, bhBtn, 2000 + k, 0f, 0f});
            if (on) {
                float pulse = 0.75f + 0.25f * (float) Math.sin(time * 4f);
                ui.gradient(bx, byBtn, cw, bhBtn, 0.60f, 0.08f, 0.08f, 0.55f * pulse, 0.25f, 0.02f, 0.02f, 0.35f * pulse);
                ui.rect(bx, byBtn, 5 * u, bhBtn, 1f, 0.25f, 0.2f, 1f);
            } else {
                ui.rect(bx, byBtn, cw, bhBtn, 0.05f, 0.04f, 0.06f, 0.78f);
            }
            int bs = (int) (26 * u);
            ui.text(btn[k], bs, bx + cw / 2f, byBtn + (bhBtn - ui.textHeight(bs)) / 2f - 2 * u,
                on ? 1f : 0.80f, on ? 0.92f : 0.80f, on ? 0.55f : 0.82f, 1f, Ui.CENTER);
        }
        if (ctlCapture) {                                   // aviso grande, que cabe na tela (encolhe se o idioma for comprido)
            String w = String.format(t("ctl_waiting"), t("ctl_" + Controls.ACTIONS[ctlRow].id));
            int ws = (int) (24 * u);
            while (ws > 10 && ui.textWidth(w, ws) > width * 0.92f) ws--;
            ui.text(w, ws, cx, height - 96 * u, 1f, 0.85f, 0.40f, 0.65f + 0.35f * (float) Math.sin(time * 6f) * (float) Math.sin(time * 6f), Ui.CENTER);
        } else if (menuMsgT > 0f) {
            ui.text(menuMsg, (int) (22 * u), cx, height - 96 * u, 1f, 0.85f, 0.45f, Math.min(1f, menuMsgT * 2f), Ui.CENTER);
        }
        ui.text(t("ctl_mouse"), (int) (16 * u), cx, height - 66 * u, 0.80f, 0.80f, 0.84f, 1f, Ui.CENTER);
        ui.text(t("ctl_hint"), (int) (15 * u), cx, height - 38 * u, 0.55f, 0.55f, 0.58f, 1f, Ui.CENTER);
    }

    /** Versão do jogo: texto pequeno no canto de baixo à direita do menu. */
    private void drawVersion(float sc, float light) {
        ui.text(VERSION, (int) (15 * sc), width - 24 * sc, height - 30 * sc, 0.62f, 0.62f, 0.66f, 0.55f + 0.30f * light, Ui.RIGHT);
    }

    // ------------------------------------------------------------------
    // Mouse nos menus
    // ------------------------------------------------------------------

    private float[] hitAt() {
        for (int i = hits.size() - 1; i >= 0; i--) {
            float[] h = hits.get(i);
            if (curX >= h[0] && curX <= h[0] + h[2] && curY >= h[1] && curY <= h[1] + h[3]) return h;
        }
        return null;
    }

    /** Mouse se mexeu: o item embaixo do cursor fica escolhido (ou, arrastando uma barra, o valor acompanha o cursor). */
    private void menuMouseMove() {
        if (dragRow >= 0 && menuPage == 3) {
            for (float[] h : hits) if ((int) h[4] == dragRow) setSliderFromMouse(dragRow, h);
            return;
        }
        if (ctlCapture) return;
        float[] h = hitAt();
        if (h == null) return;
        int id = (int) h[4];
        if (menuPage == 2) {
            if (confirmAction != 0) return;
            if (slotMenu) {
                if (id >= 100 && id < 103) slotMenuSel = id - 100;
            } else if (id >= 0 && id < SaveGame.SLOTS) {
                slotSel = id;
            }
        } else if (menuPage == 5) {
            if (id >= 2000) ctlRow = CTL_ROWS + (id - 2000);
            else if (id >= 1000) {
                ctlRow = (id - 1000) / 2;
                ctlSlot = (id - 1000) % 2;
            }
        } else {
            menuSel = id;
        }
    }

    /** Clique no menu: esquerdo ativa o que está embaixo do cursor; direito volta (como a tecla Esc). */
    private void menuMouseDown(int button) {
        if (button == GLFW_MOUSE_BUTTON_RIGHT) {
            menuKey(GLFW_KEY_ESCAPE);
            return;
        }
        if (button != GLFW_MOUSE_BUTTON_LEFT) return;
        float[] h = hitAt();
        int id = h == null ? -1 : (int) h[4];
        if (menuPage == 2) {
            if (confirmAction != 0) {
                slotKey(id == 200 ? GLFW_KEY_ENTER : GLFW_KEY_ESCAPE);          // dentro da caixa confirma; fora cancela
            } else if (slotMenu) {
                if (id >= 100 && id < 103) {
                    slotMenuSel = id - 100;
                    slotAction(slotMenuSel);
                } else {
                    slotMenu = false;
                }
            } else if (id >= 0 && id < SaveGame.SLOTS) {
                slotSel = id;
                slotActivate();
            }
        } else if (menuPage == 5) {
            if (ctlCapture) {
                ctlCapture = false;                                             // clicar de novo cancela a espera
            } else if (id >= 2000) {
                ctlRow = CTL_ROWS + (id - 2000);
                ctlActivate();
            } else if (id >= 1000) {
                ctlRow = (id - 1000) / 2;
                ctlSlot = (id - 1000) % 2;
                ctlActivate();
            }
        } else if (id >= 0) {
            menuSel = id;
            if (menuPage == 3 && id >= 2 && id <= 4) {
                dragRow = id;                                                    // barra: clicar e arrastar ajusta o valor
                setSliderFromMouse(id, h);
            } else {
                menuActivate();
            }
        }
    }

    /** Barras de brilho e volumes: a posição do cursor na barra vira o valor (em passos de 10%). */
    private void setSliderFromMouse(int row, float[] h) {
        float frac = Math.max(0f, Math.min(1f, (float) ((curX - h[5]) / Math.max(1f, h[6]))));
        float step = Math.round(frac * 10f) / 10f;
        boolean changed = false;
        switch (row) {
            case 2 -> {
                float v = Math.max(0.5f, Math.min(1.5f, 0.5f + step));
                changed = Math.abs(v - brightness) > 0.001f;
                brightness = v;
            }
            case 3 -> {
                changed = Math.abs(step - sfxVol) > 0.001f;
                sfxVol = step;
                sfx.setMaster(sfxVol);
                if (changed) sfx.play("Destroy_Seal");
            }
            default -> {
                changed = Math.abs(step - musicVol) > 0.001f;
                musicVol = step;
                music.setMaster(musicVol);
            }
        }
        if (changed) settingsDirty = true;
    }

    private static final String SUPPORT_IMG = "ui/support.png";
    private static final String BTC_ADDRESS = "bc1q5ss2lfrr6k32h759c7d9yslt3a7z37rku5zass";

    /** Aba "Suporte": um cartão com tudo centralizado (título, texto, QR code de Bitcoin, endereço). Devolve o y do botão Voltar. */
    private float drawSupport(float x0, float y, float colW, float sc, float uiLight, float light) {
        float pad = 22 * sc, cx = x0 + colW / 2f;
        int tsz = (int) (30 * sc), bsz = (int) (18 * sc);
        List<String> body = wrapText(t("supporttext"), bsz, colW - pad * 2);
        float lineH = 25 * sc, qs = Math.min(200 * sc, height * 0.27f), qpad = 9 * sc;
        float h = pad + 38 * sc + body.size() * lineH + 16 * sc + qs + qpad * 2 + 16 * sc + 22 * sc + 20 * sc + pad - 6 * sc;

        // cartão: fundo escuro translúcido, filete vermelho no topo e moldura fina
        ui.rect(x0, y, colW, h, 0.03f, 0.02f, 0.03f, 0.72f * uiLight);
        ui.rect(x0, y, colW, 3 * sc, 0.75f, 0.1f, 0.1f, 0.9f * uiLight);
        ui.rect(x0, y + h - 1.5f * sc, colW, 1.5f * sc, 0.35f, 0.35f, 0.40f, 0.7f * uiLight);
        ui.rect(x0, y, 1.5f * sc, h, 0.35f, 0.35f, 0.40f, 0.7f * uiLight);
        ui.rect(x0 + colW - 1.5f * sc, y, 1.5f * sc, h, 0.35f, 0.35f, 0.40f, 0.7f * uiLight);

        float ty = y + pad;
        ui.text(t("supporttitle"), tsz, cx, ty, 1f, 0.92f, 0.55f, uiLight, Ui.CENTER);
        ty += 38 * sc;
        for (String ln : body) {
            ui.text(ln, bsz, cx, ty, 0.84f, 0.84f, 0.87f, uiLight, Ui.CENTER);
            ty += lineH;
        }
        ty += 16 * sc;
        float qa = Math.min(1f, 0.55f + 0.45f * light);
        ui.rect(cx - qs / 2f - qpad, ty, qs + qpad * 2, qs + qpad * 2, 1f, 1f, 1f, qa);            // margem branca: o QR precisa dela para ser lido
        TextureLib.Image qr = dlgTextures.getImage(SUPPORT_IMG);
        if (qr != null) ui.image(qr.id, cx - qs / 2f, ty + qpad, qs, qs, qa);
        ty += qs + qpad * 2 + 16 * sc;
        ui.text(t("scanqr"), (int) (16 * sc), cx, ty, 0.70f, 0.70f, 0.74f, uiLight, Ui.CENTER);
        ty += 22 * sc;
        ui.text(BTC_ADDRESS, (int) (12 * sc), cx, ty, 0.50f, 0.50f, 0.54f, uiLight, Ui.CENTER);
        return y + h + 14 * sc;
    }

    private void drawSlots() {
        float u = Math.min(height / 720f, width / 1280f);
        float cx = width / 2f;
        String title = t("load");
        ui.text(title, (int) (40 * u), cx, height * 0.04f, 0.90f, 0.90f, 0.92f, 1f, Ui.CENTER);
        ui.rect(cx - 160 * u, height * 0.04f + 54 * u, 320 * u, 2 * u, 0.75f, 0.1f, 0.1f, 0.85f);

        float gap = 12 * u;
        float boxW = Math.min(560 * u, (width * 0.94f - 24 * u) / 2f);
        float boxH = 92 * u;
        float gridW = boxW * 2 + 24 * u;
        float x0 = cx - gridW / 2f;
        float y0 = height * 0.04f + 76 * u;

        for (int i = 0; i < SaveGame.SLOTS; i++) {
            int col = i & 1, row = i >> 1;
            float bx = x0 + col * (boxW + 24 * u);
            float by = y0 + row * (boxH + gap);
            hits.add(new float[] {bx, by, boxW, boxH, i, 0f, 0f});
            boolean sel = i == slotSel && !slotMenu;
            SaveGame sg = slots[i];

            if (sel) {
                float pulse = 0.75f + 0.25f * (float) Math.sin(time * 4f);
                ui.gradient(bx, by, boxW, boxH, 0.60f, 0.08f, 0.08f, 0.55f * pulse, 0.25f, 0.02f, 0.02f, 0.40f * pulse);
                ui.rect(bx, by, 5 * u, boxH, 1f, 0.25f, 0.2f, 1f);
            } else {
                ui.rect(bx, by, boxW, boxH, 0.06f, 0.06f, 0.09f, 0.80f);
            }
            // moldura fina
            float fr = sel ? 0.95f : 0.35f, fg = sel ? 0.75f : 0.35f, fb = sel ? 0.3f : 0.40f;
            ui.rect(bx, by, boxW, 1.5f * u, fr, fg, fb, 0.9f);
            ui.rect(bx, by + boxH - 1.5f * u, boxW, 1.5f * u, fr, fg, fb, 0.9f);
            ui.rect(bx, by, 1.5f * u, boxH, fr, fg, fb, 0.9f);
            ui.rect(bx + boxW - 1.5f * u, by, 1.5f * u, boxH, fr, fg, fb, 0.9f);

            // miniatura 16:9
            float th = boxH - 12 * u, tw = th * 16f / 9f;
            float tx = bx + 8 * u + 5 * u, ty = by + 6 * u;
            ui.rect(tx - 1.5f * u, ty - 1.5f * u, tw + 3 * u, th + 3 * u, 0.02f, 0.02f, 0.03f, 1f);
            if (sg != null && slotTex[i] != 0) ui.image(slotTex[i], tx, ty, tw, th, 1f);
            else ui.rect(tx, ty, tw, th, 0.12f, 0.12f, 0.15f, 1f);

            float textX = tx + tw + 16 * u;
            String num = t("slot") + " " + (i + 1);
            if (sg == null) {
                ui.text(num, (int) (16 * u), textX, by + 12 * u, 0.55f, 0.55f, 0.60f, 1f, Ui.LEFT);
                ui.text(t("empty"), (int) (24 * u), textX, by + boxH / 2f - 14 * u, 0.50f, 0.50f, 0.55f, 1f, Ui.LEFT);
                if (i == slotSel && !slotMenu) ui.text(t("savehere"), (int) (15 * u), textX, by + boxH / 2f + 18 * u, 1f, 0.85f, 0.45f, 1f, Ui.LEFT);
            } else {
                ui.text(num + "  \u2022  " + t("zone") + " " + (sg.level + 1), (int) (15 * u), textX, by + 9 * u, 0.62f, 0.62f, 0.68f, 1f, Ui.LEFT);
                ui.text(zoneName(sg.level), (int) (21 * u), textX, by + 30 * u, 1f, 0.92f, 0.62f, 1f, Ui.LEFT);
                ui.text(t("playtime") + "  " + SaveGame.formatTime(sg.playTime), (int) (17 * u), textX, by + 62 * u, 0.85f, 0.85f, 0.88f, 1f, Ui.LEFT);
            }
        }

        if (menuMsgT > 0f && confirmAction == 0 && !slotMenu) {
            ui.text(menuMsg, (int) (22 * u), cx, height - 78 * u, 1f, 0.85f, 0.45f, Math.min(1f, menuMsgT * 2f), Ui.CENTER);
        }
        ui.text(t("slothint"), (int) (16 * u), cx, height - 38 * u, 0.55f, 0.55f, 0.58f, 1f, Ui.CENTER);

        if (slotMenu || confirmAction != 0) {
            ui.rect(0, 0, width, height, 0f, 0f, 0f, 0.6f);
            hits.clear();                                // com a caixa aberta, só ela recebe cliques
            if (confirmAction != 0) {                    // "Apagar o slot N?"
                float w = 520 * u, h = 150 * u, x = cx - w / 2f, y = height / 2f - h / 2f;
                hits.add(new float[] {x, y, w, h, 200, 0f, 0f});
                ui.rect(x, y, w, h, 0.07f, 0.05f, 0.07f, 0.97f);
                ui.rect(x, y, w, 2 * u, 0.9f, 0.2f, 0.2f, 1f);
                ui.rect(x, y + h - 2 * u, w, 2 * u, 0.9f, 0.2f, 0.2f, 1f);
                ui.text(String.format(t("deleteq"), slotSel + 1), (int) (28 * u), cx, y + 30 * u, 0.95f, 0.95f, 0.95f, 1f, Ui.CENTER);
                ui.text(t("confirm"), (int) (20 * u), cx, y + 92 * u, 1f, 0.85f, 0.45f, 1f, Ui.CENTER);
            } else {                                     // ações do slot ocupado
                float w = 380 * u, rowH = 52 * u, h = 76 * u + rowH * 3, x = cx - w / 2f, y = height / 2f - h / 2f;
                ui.rect(x, y, w, h, 0.07f, 0.05f, 0.07f, 0.97f);
                ui.rect(x, y, w, 2 * u, 0.9f, 0.2f, 0.2f, 1f);
                ui.rect(x, y + h - 2 * u, w, 2 * u, 0.9f, 0.2f, 0.2f, 1f);
                ui.text(t("slot") + " " + (slotSel + 1), (int) (22 * u), cx, y + 14 * u, 0.75f, 0.75f, 0.80f, 1f, Ui.CENTER);
                String[] opts = {t("load"), t("overwriteopt"), t("deleteopt")};
                boolean canOver = saveBlockedReason() == null;
                for (int k = 0; k < 3; k++) {
                    float oy = y + 56 * u + k * rowH;
                    hits.add(new float[] {x + 14 * u, oy, w - 28 * u, rowH - 8 * u, 100 + k, 0f, 0f});
                    boolean on = k == slotMenuSel;
                    boolean dim = k == 1 && !canOver;
                    if (on) {
                        float pulse = 0.75f + 0.25f * (float) Math.sin(time * 4f);
                        ui.gradient(x + 14 * u, oy, w - 28 * u, rowH - 8 * u, 0.60f, 0.08f, 0.08f, 0.55f * pulse, 0.25f, 0.02f, 0.02f, 0.35f * pulse);
                        ui.rect(x + 14 * u, oy, 5 * u, rowH - 8 * u, 1f, 0.25f, 0.2f, 1f);
                    }
                    int size = (int) (28 * u);
                    float ty = oy + (rowH - 8 * u - ui.textHeight(size)) / 2f - 3 * u;
                    float c = dim ? 0.38f : (on ? 1f : 0.80f);
                    ui.text(opts[k], size, cx, ty, c, on && !dim ? 0.92f : c, on && !dim ? 0.55f : c, 1f, Ui.CENTER);
                }
                if (menuMsgT > 0f) ui.text(menuMsg, (int) (18 * u), cx, y + h + 14 * u, 1f, 0.85f, 0.45f, Math.min(1f, menuMsgT * 2f), Ui.CENTER);
            }
        }
    }

    private void loop() {
        double last = glfwGetTime();
        while (!glfwWindowShouldClose(window)) {
            double now = glfwGetTime();
            float dt = (float) Math.min(now - last, 0.05);
            last = now;

            fpsFrames++;
            fpsTimer += dt;
            if (fpsTimer >= 0.5f) {
                fps = Math.round(fpsFrames / fpsTimer);
                fpsFrames = 0;
                fpsTimer = 0f;
            }

            glfwPollEvents();
            if (restartRequested) {
                restartRequested = false;
                restartLevel();
                last = glfwGetTime();
                continue;
            }
            update(dt);
            render();
            renderUi();
            glfwSwapBuffers(window);
        }
    }

    // ------------------------------------------------------------------
    // Shaders (GLSL 3.30)
    // ------------------------------------------------------------------

    private static final String VERT = """
        #version 330 core
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec2 aUv;
        uniform mat4 uProj;
        uniform mat4 uView;
        uniform mat4 uModel;
        out vec3 vWorld;
        out vec2 vUv;
        void main() {
            vec4 w = uModel * vec4(aPos, 1.0);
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
        uniform int uHasTex;
        uniform vec3 uCam;
        uniform vec3 uLightPos;
        uniform vec3 uLightDir;
        uniform vec3 uTint;
        uniform vec3 uAmbient;
        uniform float uFlash;
        uniform float uEmissive;
        uniform float uInner;
        uniform float uOuter;
        uniform float uRange;
        uniform vec3 uFogColor;
        uniform float uFogStart;
        uniform float uFogEnd;
        uniform vec3 uFirePos[3];
        uniform float uFireI[3];
        uniform float uFireR;

        float hash(vec2 p) {
            return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
        }

        void main() {
            // normal calculada pela geometria (dispensa normais no .obj)
            vec3 n = normalize(cross(dFdx(vWorld), dFdy(vWorld)));
            if (dot(n, uCam - vWorld) < 0.0) n = -n;

            vec3 base = uTint;
            if (uHasTex == 1) {
                base *= pow(texture(uTex, vUv).rgb, vec3(2.2));      // textura sRGB -> linear
            } else {
                float v = hash(floor(vWorld.xz * 3.0) + floor(vWorld.y * 3.0));
                base *= 0.85 + 0.3 * v;                               // sem textura: ruído leve para não ficar liso
            }

            vec3 toL = uLightPos - vWorld;
            float d = length(toL);
            vec3 L = toL / max(d, 0.0001);
            float cosA = dot(-L, uLightDir);
            float spot = smoothstep(uOuter, uInner, cosA);
            float att = clamp(1.0 - d / uRange, 0.0, 1.0);
            att *= att;
            float diff = max(dot(n, L), 0.0);
            vec3 light = vec3(1.0, 0.93, 0.78) * uFlash * spot * att * (0.25 + 0.9 * diff) * 2.4;

            // luz do fogo (alaranjada, sem direção fixa: ilumina tudo ao redor)
            vec3 fireL = vec3(0.0);
            for (int i = 0; i < 3; i++) {
                if (uFireI[i] > 0.0) {
                    vec3 fd = uFirePos[i] + vec3(0.0, 0.5, 0.0) - vWorld;
                    float fl = length(fd);
                    float fa = clamp(1.0 - fl / uFireR, 0.0, 1.0);
                    fa *= fa;
                    float fdiff = 0.35 + 0.65 * max(dot(n, fd / max(fl, 0.0001)), 0.0);
                    fireL += vec3(1.0, 0.42, 0.10) * uFireI[i] * fa * fdiff * 3.2;
                }
            }

            vec3 col = base * (uAmbient + light + fireL) + base * uEmissive;

            // névoa: quanto mais longe da câmera, mais o pixel vira a cor da névoa
            float fogT = smoothstep(uFogStart, uFogEnd, length(uCam - vWorld));
            col = mix(col, uFogColor, fogT);

            col = pow(col, vec3(1.0 / 2.2));
            frag = vec4(col, 1.0);
        }
        """;
}
