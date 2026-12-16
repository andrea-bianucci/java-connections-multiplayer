

import java.io.IOException;
import java.util.Scanner;
import java.util.concurrent.BlockingQueue;
import java.nio.channels.Selector;

public class ConsoleProducer implements Runnable {

    /*
        ----- ATTRIBUTI -----
    */
    // coda dei comandi --> per una buona sincronizzazione tra me producer e ClientMain consumer
    private BlockingQueue<String> queue;
    private Selector selector;
    private volatile boolean running = true; // Flag volatile per coordinare l'arresto

    /*
        ----- COSTRUTTORE -----
    */
    public ConsoleProducer(BlockingQueue<String> queue, Selector selector) {
        this.queue = queue;
        this.selector = selector;
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    @Override
    public void run() {
        Scanner scanner = new Scanner(System.in);
        System.out.println("Console in ascolto. Inserisci comandi e premi invio:");

        while (running) {
            try {
                // Se System.in viene chiuso, hasNextLine() ritorna false o lancia eccezione
                if (scanner.hasNextLine()) {
                    String line = scanner.nextLine(); // SI BLOCCA QUI
                    queue.put(line);
                    selector.wakeup();
                } else
                    break;
            } catch (IllegalStateException | java.util.NoSuchElementException e) {
                // Quando viene chiuso System.in
                System.out.println("[Console] Input stream chiuso. Terminazione thread."); // Quando viene chiuso System.in
                break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        System.out.println("[ConsoleProducer] Thread terminato correttamente.");
    }

    public void stop() {
        running = false;
        // Chiudere System.in forza lo scanner a lanciare eccezione e sbloccarsi
        try {
            System.in.close();
        } catch (IOException e) {
            // Ignora
        }
    }
}