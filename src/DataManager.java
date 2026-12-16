

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.*;
import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class DataManager {

    /*
        ----- ATTRIBUTI -----
    */
    private final Gson gson;
    // lista degli utenti del gioco (registrati) --> usare username come chiave consente di avere l'univocita sui players
    private ConcurrentHashMap<String, Player> loadedPlayers;
    private String playersFile;
    private GameManager gm;
    private PlayersManager pm;
    private long pendingResumeTime = -1;



    /*
        ----- ATTRIBUTI E METODI DI GESTIONE ISTANZA SINGLETON -----
    */
    private static DataManager instance;

    private DataManager() {
        this.gson = new GsonBuilder().setPrettyPrinting().create(); // PrettyPrinting rende il JSON più leggibile
        this.loadedPlayers = new ConcurrentHashMap<>();
    }

    public static DataManager getInstance() {
        if (instance == null) instance = new DataManager();
        return instance;
    }

    /*
        ----- CLASSI DI ISTANZA PER SUPPORTO -----
    */
    public static class GameStateLog {
        public int gameId;
        public long tempoRimanente;
        public boolean finita;
        public int numPartecipanti;
        public int numConclusi;
        public int numVincitori;
        public double punteggioMedio;

        public GameStateLog (int gameId, long tempoRimanente, boolean finita, int numPartecipanti, int numConclusi, int numVincitori, double punteggioMedio) {
            this.gameId = gameId;
            this.tempoRimanente = tempoRimanente;
            this.finita = finita;
            this.numPartecipanti = numPartecipanti;
            this.numConclusi = numConclusi;
            this.numVincitori = numVincitori;
            this.punteggioMedio = punteggioMedio;
        }
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    public synchronized int loadInitData(String playersFile) {
        this.playersFile = playersFile;

        // CARICAMENTO GIOCATORI --> uso DATA-BINDING API
        File players = new File(playersFile);

        // CONTROLLO FONDAMENTALE:
        // – Se il file esiste, lo leggo.
        // - Se non esiste (primo avvio), salto il blocco e lascio la mappa vuota (così il server può comunque partire).
        if (players.exists()){
            try (Reader reader = new FileReader(players)) {
                // STRUTTURA DATI PRINCIPALE PER GLI UTENTI:
                // - ConcurrentHashMap --> utilizzata per garantire accesso thread-safe alla collezione degli utenti in un contesto multi-thread.
                // Motivazione:
                // - Il server gestisce più client contemporaneamente
                // - Più thread possono leggere/scrivere utenti nello stesso momento (login, registrazione, aggiornamento punteggi, ecc.)
                Type playersMapType = new TypeToken<ConcurrentHashMap<String, Player>>(){}.getType(); // Gson ha bisogno del Type esatto per le collection generiche
                ConcurrentHashMap<String, Player> loadedPlayers = gson.fromJson(reader, playersMapType);
                if (loadedPlayers != null) this.loadedPlayers = loadedPlayers;
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        // CARICAMENTO PARTITE
        // prima controllo se esistono file .json nella cartella storicoPartite --> significa che mi sono interrotto durante
        // una di queste e devo fare ripresa a caldo (id=id_ultimo_file_salvato). Altrimenti devo caricare dalla prima partita (id=0)
        File dir = new File("storicoPartite");
        int maxId = -1;
        long savedStartTime = 0;

        // Caso A: La cartella esiste (Server già avviato in passato)
        if (dir.exists() && dir.isDirectory()) {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    String name = f.getName();
                    if (name.startsWith("game_") && name.endsWith(".json")) {
                        String numberStr = name.substring(5, name.lastIndexOf('.')); // Estraggo l'ID: "game_5.json" -> "5"
                        int id = Integer.parseInt(numberStr);
                        if (id > maxId) maxId = id;
                    }
                }
            }

            // Ho trovato almeno un file di partita valido?
            if (maxId >= 0) {
                File lastFile = new File(dir, "game_" + maxId + ".json");
                try (Reader reader = new FileReader(lastFile)) {
                    GameStateLog lastState = gson.fromJson(reader, GameStateLog.class);

                    if (lastState != null && lastState.finita) {
                        // Sottocaso A1: Ultima partita finita --> Preparo la prossima (maxId + 1)
                        System.out.println("[DataManager] Ultima partita (ID " + maxId + ") conclusa. Preparo la ID " + (maxId + 1));
                        maxId = maxId + 1;
                    } else if (lastState != null) {
                        // Sottocaso A2: Ultima partita NON finita (Crash) -> Ricarico la stessa (maxId)
                        System.out.println("[DataManager] Ripresa partita interrotta (ID " + maxId + ") con " + (lastState.tempoRimanente / 1000) + "s rimanenti.");
                        this.pendingResumeTime = lastState.tempoRimanente;
                    } else {
                        // File corrotto/vuoto -> Ripartiamo da 0 per sicurezza
                        throw new IOException("JSON Partita vuoto o corrotto");
                    }
                } catch (Exception e) {
                    System.err.println("[DataManager] Errore lettura stato game_" + maxId + ": " + e.getMessage());
                    System.out.println("[DataManager] Fallback: Inizio dalla partita ID 0.");
                }
            } else {
                // Sottocaso A3: Cartella esiste ma è vuota o senza file game_X.json
                System.out.println("[DataManager] Storico vuoto. Inizio dalla partita ID 0.");
            }

        } else {
            // Caso B: La cartella NON esiste (Primissimo avvio assoluto)
            System.out.println("[DataManager] Primo avvio assoluto. Inizio dalla partita ID 0.");
        }

        System.out.println("[DataManager] Dati utenti e partita caricati");

        return maxId;
    }

    public synchronized void saveData(){
        // ----- SALVATAGGIO PLAYER REGISTRATI -----
        // Creo una lista temporanea per iterare in sicurezza
        List<Player> safeList = new ArrayList<>(loadedPlayers.values()); // --> sicuro per ConcurrentHashMap

        // Lista dove metto le copie (snapshot)
        List<Player> playerSnapshots = new ArrayList<>();

        // Itero sulla lista sicura e creo gli snapshot
        for (Player p : safeList) {
            playerSnapshots.add(p.getSnapshot()); // creo la copia
        }

        // Salvo playerSnapshots su disco
        try (Writer writer = new FileWriter(playersFile)) {
            Map<String, Player> snapshotMap = new HashMap<>();
            for(Player p : playerSnapshots) {
                snapshotMap.put(p.getUsername(), p);
            }
            gson.toJson(snapshotMap, writer);
            System.out.println("[DataManager] Utenti salvati (snapshot).");
        } catch (IOException e) {
            System.err.println("[DataManager] ERRORE salvataggio utenti: " + e.getMessage());
        }

        // ----- SALVATAGGIO STATO PARTITA (PERIODICO) -----
        saveGame();
    }

    public synchronized void saveGame(){
        File dir = new File("storicoPartite");
        if (!dir.exists()) dir.mkdir();

        gm = GameManager.getInstance();
        File gameFile = new File(dir, "game_" + gm.getGameId() + ".json");

        double[] stats = calcolaStatistichePartita(gm.getGameId());
        int partecipanti = (int) stats[0];
        int conclusi = (int) stats[1];
        int vincitori = (int) stats[2];
        double punteggioMedio = (double) stats[3];

        GameStateLog state = new GameStateLog(gm.getGameId(), gm.calcolaRemainingTime(), gm.getPartitaFinita(), partecipanti, conclusi, vincitori, punteggioMedio);

        try (Writer writer = new FileWriter(gameFile)) {
            gson.toJson(state, writer);
        } catch (IOException e) {
            System.err.println("[DataManager] Errore salvataggio partita " + gm.getGameId() + ": " + e.getMessage());
        }
    }

    public void resetGameHistory() {
        File folder = new File("storicoPartite"); // O il percorso della tua cartella di salvataggio
        File[] files = folder.listFiles();

        if (files != null) {
            for (File f : files) {
                // per sicurezza controllo di cancellare solo i file relativi alle partite --> "game_123.json"
                if (f.isFile() && f.getName().startsWith("game_") && f.getName().endsWith(".json")) { // per sicurezza
                    if (f.delete()) {
                        System.out.println("[Cleaner] Eliminato vecchio storico: " + f.getName());
                    } else {
                        System.err.println("[Cleaner] Impossibile eliminare: " + f.getName());
                    }
                }
            }
        }
    }

    // Sostituisce la vecchia versione.
    // Ritorna: [0]=Partecipanti, [1]=Conclusi, [2]=Vincitori, [3]=MediaPunti
    public double[] calcolaStatistichePartita(int gameId) {
        int partecipanti = 0;
        int conclusi = 0;
        int vincitori = 0;
        int sommaPunti = 0;
        for (Player p : loadedPlayers.values()) {
            // Ha partecipato? (Login)
            if (p.hasPlayedById(gameId)) {
                partecipanti++;
                // Ha concluso? (Esiste storico salvato)
                Player.GameStats stats = p.getStatsForGame(gameId);
                if (stats != null) {
                    conclusi++;
                    sommaPunti += stats.punteggioOttenuto;
                }

                // Ha vinto?
                if (p.hasWonById(gameId)) {
                    vincitori++;
                }
            }
        }

        double media = conclusi > 0 ? (double) sommaPunti / conclusi : 0.0;

        return new double[]{partecipanti, conclusi, vincitori, media};
    }

    /*
        ----- GETTERS & SETTERS -----
    */
    public void addNewLoadedPlayer(String username, Player player) {
        this.loadedPlayers.putIfAbsent(username, player);
    }
    public Player getLoadedPlayerByUsername(String username) {
        return loadedPlayers.get(username); // ritorna null se non c'è mapping con la key (username)
    }

    public void updateKeyLoadedPlayer(String oldusername, String newUsername) {
        Player p = getLoadedPlayerByUsername(oldusername);
        this.loadedPlayers.remove(oldusername);
        this.loadedPlayers.put(newUsername, p);
    }

    public Collection<Player> getLoadedPlayers(){
        return this.loadedPlayers.values();
    }

    public long getPendingResumeTime() {
        long t = this.pendingResumeTime;
        this.pendingResumeTime = -1; // Lo restituisco una volta sola, poi resetto
        return t;
    }

    // Recupera lo SNAPSHOT globale dal file JSON
    public GameStateLog getArchivedGameStats(int gameId) {
        File f = new File("storicoPartite/game_" + gameId + ".json");

        System.out.println("FILE: "+f.getAbsolutePath());

        // Se il file non esiste, significa che la partita non è ancora finita o non esiste
        if (!f.exists()) return null;

        try (Reader reader = new FileReader(f)) {
            return gson.fromJson(reader, GameStateLog.class);
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }
}
