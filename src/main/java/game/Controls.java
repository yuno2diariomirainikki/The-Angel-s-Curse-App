package game;

import java.util.Locale;
import java.util.function.IntPredicate;

/**
 * Teclas do jogo que o jogador pode trocar (tela "Controles"). Cada ação tem 2 espaços de tecla (ex.: andar para frente = W e seta
 * para cima). Os códigos são os do GLFW (os mesmos de GLFW_KEY_*); -1 = vazio/desativado.
 * <p>
 * Não depende de janela nem de OpenGL, então dá para testar sozinha.
 */
final class Controls {

    /** Onde a ação vale: no jogo, nos diálogos e/ou nos menus. Duas ações só brigam pela mesma tecla se valerem no mesmo lugar. */
    static final int CTX_GAME = 1, CTX_DIALOGUE = 2, CTX_MENU = 4;

    enum Action {
        FORWARD("forward", CTX_GAME, 87, 265),          // W, seta cima
        BACK("back", CTX_GAME, 83, 264),                // S, seta baixo
        LEFT("left", CTX_GAME, 65, 263),                // A, seta esquerda
        RIGHT("right", CTX_GAME, 68, 262),              // D, seta direita
        LOOK_UP("lookup", CTX_GAME, -1, -1),            // olhar com o teclado: vazios por padrão
        LOOK_DOWN("lookdown", CTX_GAME, -1, -1),
        LOOK_LEFT("lookleft", CTX_GAME, -1, -1),
        LOOK_RIGHT("lookright", CTX_GAME, -1, -1),
        INTERACT("interact", CTX_GAME | CTX_DIALOGUE | CTX_MENU, 90, 257),   // Z, Enter: interagir, avançar texto, confirmar
        SKIP("skip", CTX_DIALOGUE, 88, -1),             // X: pular diálogo (só nos diálogos)
        LIGHTER("lighter", CTX_GAME, 67, -1),           // C
        FLASHLIGHT("flashlight", CTX_GAME, 70, -1),     // F
        RESTART("restart", CTX_GAME, 82, -1),           // R
        MENU("menu", CTX_GAME | CTX_DIALOGUE | CTX_MENU, 256, -1);           // Esc

        final String id;
        final int ctx;
        final int[] defaults;

        Action(String id, int ctx, int k1, int k2) {
            this.id = id;
            this.ctx = ctx;
            this.defaults = new int[] {k1, k2};
        }
    }

    static final Action[] ACTIONS = Action.values();
    static final int SLOTS = 2;

    /** Teclas fixas do jogo (depuração e tela cheia): não podem ser usadas nas ações. */
    static boolean reserved(int key) {
        return key == 292 || key == 293 || key == 300; // F3, F4, F11
    }

    private final int[][] keys = new int[ACTIONS.length][SLOTS];

    Controls() {
        resetAll();
    }

    // ------------------------------------------------------------------ consulta

    int get(Action a, int slot) {
        return keys[a.ordinal()][slot];
    }

    /** A tecla é uma das teclas dessa ação? */
    boolean is(Action a, int key) {
        if (key < 0) return false;
        int[] k = keys[a.ordinal()];
        return k[0] == key || k[1] == key;
    }

    /** Alguma tecla da ação está pressionada agora? ({@code pressed} diz se um código está pressionado) */
    boolean down(Action a, IntPredicate pressed) {
        int[] k = keys[a.ordinal()];
        return (k[0] >= 0 && pressed.test(k[0])) || (k[1] >= 0 && pressed.test(k[1]));
    }

    /** A tecla é de alguma das quatro ações de andar? (usada no toque duplo para correr) */
    boolean isMoveKey(int key) {
        return is(Action.FORWARD, key) || is(Action.BACK, key) || is(Action.LEFT, key) || is(Action.RIGHT, key);
    }

    /** Nome da primeira tecla da ação (para mostrar na tela: "Pressione Z"); "?" se a ação estiver sem tecla. */
    String label(Action a) {
        int[] k = keys[a.ordinal()];
        if (k[0] >= 0) return name(k[0]);
        if (k[1] >= 0) return name(k[1]);
        return "?";
    }

    // ------------------------------------------------------------------ alteração

    /**
     * Põe a tecla no espaço da ação. Se outra ação que vale no mesmo lugar (jogo/diálogo/menu) usava a tecla, ela perde a tecla.
     * @return a ação que perdeu a tecla, ou null
     */
    Action assign(Action a, int slot, int key) {
        Action lost = null;
        for (Action o : ACTIONS) {
            if ((o.ctx & a.ctx) == 0) continue;
            int[] k = keys[o.ordinal()];
            for (int s = 0; s < SLOTS; s++) {
                if (k[s] == key && !(o == a && s == slot)) {
                    k[s] = -1;
                    if (o != a) lost = o;
                }
            }
        }
        keys[a.ordinal()][slot] = key;
        return lost;
    }

    void clear(Action a, int slot) {
        keys[a.ordinal()][slot] = -1;
    }

    void resetAll() {
        for (Action a : ACTIONS) {
            keys[a.ordinal()][0] = a.defaults[0];
            keys[a.ordinal()][1] = a.defaults[1];
        }
    }

    /** Alguma tecla está em duas ações que valem no mesmo lugar? (só acontece com arquivo de opções editado à mão) */
    boolean conflicts(Action a, int slot) {
        int key = keys[a.ordinal()][slot];
        if (key < 0) return false;
        for (Action o : ACTIONS) {
            if ((o.ctx & a.ctx) == 0) continue;
            for (int s = 0; s < SLOTS; s++) if (keys[o.ordinal()][s] == key && !(o == a && s == slot)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ arquivo de opções

    /** Linhas "key.forward=87,265" para o settings.txt. */
    String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Action a : ACTIONS) {
            int[] k = keys[a.ordinal()];
            sb.append("key.").append(a.id).append('=').append(k[0]).append(',').append(k[1]).append('\n');
        }
        return sb.toString();
    }

    /** Lê uma linha do settings.txt (chave "key.xxx"); devolve true se era uma tecla. Valores estragados são ignorados. */
    boolean parse(String k, String v) {
        if (!k.startsWith("key.")) return false;
        String id = k.substring(4);
        for (Action a : ACTIONS) {
            if (!a.id.equals(id)) continue;
            String[] p = v.split(",");
            for (int s = 0; s < SLOTS && s < p.length; s++) {
                try {
                    int code = Integer.parseInt(p[s].trim());
                    keys[a.ordinal()][s] = code < 0 || reserved(code) || code > 400 ? -1 : code;
                } catch (NumberFormatException e) {
                    // fica o padrão
                }
            }
            return true;
        }
        return true;
    }

    // ------------------------------------------------------------------ nomes

    /** Nome curto de uma tecla (letras e números como estão; as especiais em palavras que cabem num botão). */
    static String name(int key) {
        if (key < 0) return "";
        if (key >= 65 && key <= 90) return String.valueOf((char) key);
        if (key >= 48 && key <= 57) return String.valueOf((char) key);
        if (key >= 290 && key <= 314) return "F" + (key - 289);
        if (key >= 320 && key <= 329) return "Num " + (key - 320);
        switch (key) {
            case 32: return "Space";
            case 39: return "'";
            case 44: return ",";
            case 45: return "-";
            case 46: return ".";
            case 47: return "/";
            case 59: return ";";
            case 61: return "=";
            case 91: return "[";
            case 92: return "\\";
            case 93: return "]";
            case 96: return "`";
            case 256: return "Esc";
            case 257: return "Enter";
            case 258: return "Tab";
            case 259: return "Backspace";
            case 260: return "Insert";
            case 261: return "Delete";
            case 262: return "\u2192";                 // setas: o texto do jogo localiza isso em Controls.arrowName
            case 263: return "\u2190";
            case 264: return "\u2193";
            case 265: return "\u2191";
            case 266: return "PgUp";
            case 267: return "PgDn";
            case 268: return "Home";
            case 269: return "End";
            case 280: return "Caps";
            case 330: return "Num .";
            case 331: return "Num /";
            case 332: return "Num *";
            case 333: return "Num -";
            case 334: return "Num +";
            case 335: return "Num Enter";
            case 340: case 344: return "Shift";
            case 341: case 345: return "Ctrl";
            case 342: case 346: return "Alt";
            default: return "Key " + key;
        }
    }

    /** Teclas de verdade são só as que têm nome (evita aceitar teclas multimídia estranhas). */
    static boolean assignable(int key) {
        return key > 0 && !reserved(key) && !name(key).startsWith("Key ") && key != 256;
    }

    @Override
    public String toString() {
        return serialize().toLowerCase(Locale.ROOT);
    }
}
