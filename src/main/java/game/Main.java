package game;

public class Main {
    public static void main(String[] args) {
        // O Java só é usado para desenhar o texto em imagens; não precisa de janela AWT.
        System.setProperty("java.awt.headless", "true");
        new Game().run();
    }
}
