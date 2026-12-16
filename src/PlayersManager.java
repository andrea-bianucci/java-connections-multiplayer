

import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class PlayersManager {

    /*
        ----- ATTRIBUTI -----
    */
    // sottoinsieme della ConcurrentHashMap di DataManager --> players loggati
    private ConcurrentHashMap<SocketChannel , Player> playersLoggedIn;

    /*
        ----- ATTRIBUTI E METODI DI GESTIONE ISTANZA SINGLETON -----
    */
    private static PlayersManager instance;

    private PlayersManager() {
        this.playersLoggedIn = new ConcurrentHashMap<>();
    }

    public static PlayersManager getInstance() {
        if (instance == null) instance = new PlayersManager();
        return instance;
    }

    /*
        ----- METODI DELLA CLASSE -----
    */

    // Cerca se un giocatore è loggato tramite il suo Username e lo disconnette forzatamente.
    // Utile quando hacker cambia le credenziali.
    public synchronized void kickUser(String targetUsername, SocketChannel excludeChannel) {
        SocketChannel targetSocket = null;

        // Cerco la socket associata a quello username
        for (Map.Entry<SocketChannel, Player> entry : playersLoggedIn.entrySet()) {
            if (entry.getValue().getUsername().equals(targetUsername)) {
                targetSocket = entry.getKey();
                break;
            }
        }

        // Se l'ho trovato e non è chi sta facendo la richiesta (caso raro di auto-update)
        if (targetSocket != null && targetSocket != excludeChannel) {
            try {
                System.out.println(">>> [SECURITY] Kick forzato per l'utente: " + targetUsername);

                // Rimuovo dalla mappa dei loggati
                playersLoggedIn.remove(targetSocket);

                // Chiudo fisicamente la connessione TCP
                // Il Client riceverà -1 alla prossima read() e gestirà la disconnessione lato suo
                targetSocket.close();

            } catch (IOException e) {
                System.err.println("Errore durante il kick dell'utente: " + e.getMessage());
            }
        }
    }

    // Controlla se uno username è già presente tra i giocatori loggati.
    public boolean isPlayerAlreadyLoggedIn(String username) {
        // Scorro tutti i valori (Player) della mappa
        for (Player p : playersLoggedIn.values()) {
            if (p.getUsername().equals(username)) {
                return true; // Trovato!
            }
        }
        return false; // Non trovato
    }

    /*
        ----- GETTERS & SETTERS -----
    */
    public void addNewPlayersLoggedIn(SocketChannel client, Player player) throws IOException {
        this.playersLoggedIn.putIfAbsent(client, player);
    }
    public Player getPlayersLoggedInBySocketChannel(SocketChannel client) {
        return playersLoggedIn.get(client);
    }
    public void removePlayersLoggedInBySocketChannel(SocketChannel client) {
        if (client != null) this.playersLoggedIn.remove(client);
    }
    public Collection<Player> getAllLoggedInPlayers() {
        return this.playersLoggedIn.values();
    }
}
