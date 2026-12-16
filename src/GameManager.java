

import java.io.IOException;
import java.net.*;
import java.nio.channels.SocketChannel;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

public class GameManager {

    /*
        ----- ATTRIBUTI -----
    */
    private ParseGame pg;
    private DataManager dm;
    private PlayersManager pm;
    private List<Player> players;
    private volatile Game game = null;
    private long DURATA_PARTITA;
    private String gamesFile;
    private int gameToSkip;
    private long SAVE_PERIOD;
    private int partecipanti = 0;
    private int vincitori = 0;
    private Map<Integer, Game> playedGamesCache = new HashMap<>(); // cache per tenere in memoria le partite giocate (per recuperare le soluzioni)

    /*
        ----- THREAD POOL -----
    */
    // Scheduler dedicato alla gestione dei turni di gioco
    private final ScheduledExecutorService gameScheduler = Executors.newSingleThreadScheduledExecutor();
    // Scheduler per le attività periodiche (il salvataggio)
    private final ScheduledExecutorService saveScheduler = Executors.newSingleThreadScheduledExecutor();


    /*
        ----- ATTRIBUTI E METODI DI GESTIONE ISTANZA SINGLETON -----
    */
    private static GameManager instance;

    private GameManager() {
        pg = ParseGame.getInstance();
        dm = DataManager.getInstance();
        pm = PlayersManager.getInstance();
    }

    public static GameManager getInstance() {
        if (instance == null) instance = new GameManager();
        return instance;
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    public void startGameLoop(String gamesFile, int gameToSkip, long DURATA_PARTITA, long SAVE_PERIOD, int UDP_SERVER_PORT) {
        this.DURATA_PARTITA = DURATA_PARTITA;
        this.gamesFile = gamesFile;
        this.gameToSkip = gameToSkip;

        avviaPartitaCorrente();
        msgBroadcastInfoPartita();

        // Avvio salvataggio periodico
        System.out.println(">>> Avvio salvataggio automatico ogni " + SAVE_PERIOD + " minuti");
        saveScheduler.scheduleAtFixedRate(
                () -> { // metodo run() del thread
                    System.out.println("[AutoSave] Salvataggio periodico in corso...");
                    dm.saveData();
                },
                SAVE_PERIOD, // Ritardo iniziale (aspetta 2 min prima del primo save)
                SAVE_PERIOD, // Periodo (ogni 2 min successivi)
                TimeUnit.MINUTES
        );

        // Schedulazione della fine della partita
        // Tra X minuti, esegui endCurrentGame()
        gameScheduler.scheduleAtFixedRate(
                () -> this.endCurrentGame(),
                DURATA_PARTITA, // ritardo iniziale
                DURATA_PARTITA, // Periodo (Dopo 10 min finisci la partita)
                TimeUnit.MINUTES
        );
    }

    private void avviaPartitaCorrente() {
        game = pg.parseNewGame(gamesFile, gameToSkip);

        if (game == null) {
            System.out.println("[GameManager]: File partite terminato. Reset dello storico e riavvio dalla partita id=0.");
            dm.resetGameHistory();
            game = pg.parseNewGame(gamesFile, 0);

            if (game == null) {
                System.err.println("[CRITICAL] Impossibile riavviare le partite. Shutdown.");
                shutdown(gameScheduler);
                shutdown(saveScheduler);

                // Notifico i client via UDP che il server chiude
                sendUDPBroadcast(">>> Chiusura del server in corso...");
                ServerMain.stopServer(); // chiudo il server
                System.exit(1);
            }
        }

        if (game.getFinita()) pg.parseNextGame(); // se ripresa a caldo ma la partita era finita salto a quella dopo

        game.start();

        playedGamesCache.put(game.getGameId(), game); // Salvo la partita nella cache per poter recuperare la soluzione in futuro

        // --- GESTIONE RIPRESA DOPO CRASH ---
        // Se il DataManager ha un tempo salvato in sospeso per QUESTA partita, lo ripristino
        long resumeTime = dm.getPendingResumeTime(); // Assumi di aver aggiunto questo metodo in DataManager come detto prima
        if (resumeTime != -1 && game.getGameId() == gameToSkip) {
            System.out.println(">>> Ripristino tempo partita: " + (resumeTime/1000) + "s rimanenti.");
            game.setStartTimeForResume(resumeTime, DURATA_PARTITA);
        }
        //msgBroadcastInfoPartita();
    }

    private void msgBroadcastInfoPartita() {
        if (game == null) return;

        // Uso il metodo helper per formattare
        String griglia = formattaGrigliaParole(game.getShuffledWords());

        String msg = "NUOVA PARTITA! ID: " + game.getGameId() + "\n" +
                "Tempo rimanente: " + getTempoFormattato() + " min\n\n" +
                "PAROLE:\n" + griglia; // <--- Qui uso la griglia formattata

        System.out.println(msg);
        sendUDPBroadcast(msg);
    }

    public void sendGameStatusToPlayer(Player p) {
        if (game == null) return;
        System.out.println("[GameManager]: Sending game status to player: " + p.getUsername());
        // Uso il metodo helper per formattare
        List<String> paroleRimaste = new ArrayList<>(game.getShuffledWords()); // copia
        List<String> paroleIndovinate = new ArrayList<>();
        List<String> gruppiIndovinati = new ArrayList<>();
        gruppiIndovinati = p.getGruppiIndovinati();
        System.out.println("INDOVINATI: " + gruppiIndovinati.toString() + " PAROLE INDOVINATE: " + p.getParoleIndovinate().toString());
        for (String g : gruppiIndovinati){
            paroleIndovinate.addAll(game.getParoleDatoGruppo(g));
        }
        paroleRimaste.removeAll(paroleIndovinate);
        p.setParoleIndovinateLista(paroleIndovinate);
        System.out.println("INDOVINATI: " + gruppiIndovinati.toString() + " PAROLE INDOVINATE: " + p.getParoleIndovinate().toString());
        System.out.println("RIMASTE: " + paroleRimaste.toString());
        String griglia = formattaGrigliaParole(paroleRimaste);

        String msg = "BENTORNATO! Partita in corso ID: " + game.getGameId() + "\n" +
                "Tempo rimanente: " + getTempoFormattato() + " min\n" +
                "Punteggio corrente: " + p.getPunteggioCorrente() + "\n" +
                "Errori commessi: " + p.getErroriCommessi() + "\n" +
                "Proposte corrette gia inviate: " + p.getParoleIndovinate().toString() + "\n\n" +
                "PAROLE:\n" + griglia; // <--- Qui uso la griglia formattata

        sendUDPToSinglePlayer(p, msg);
    }

    private String formattaGrigliaParole(List<String> words) {
        StringBuilder sb = new StringBuilder();
        sb.append("----------------------------------------------------------------\n");
        for (int i = 0; i < words.size(); i++) {
            // Allinea a sinistra occupando 18 spazi per parola
            sb.append(String.format("%-18s", words.get(i)));

            // Ogni 4 parole va a capo
            if ((i + 1) % 4 == 0) {
                sb.append("\n\n"); // Doppio a capo per spaziare bene
            }
        }
        sb.append("----------------------------------------------------------------");
        return sb.toString();
    }

    public long calcolaRemainingTime() {
        if (game == null) return 0;
        long elapsedTime = System.currentTimeMillis() - game.getGameStartTime();
        long durationMs = TimeUnit.MINUTES.toMillis(DURATA_PARTITA);
        long remaining = durationMs - elapsedTime;

        return (remaining > 0) ? remaining : 0;
    }

    public void sendUDPBroadcast(String message) {
        // Recupero tutti i giocatori loggati
        Collection<Player> onlinePlayers = pm.getAllLoggedInPlayers();

        try (DatagramSocket socket = new DatagramSocket()) { // Apro la socket per inviare
            byte[] buffer = message.getBytes(UTF_8);

            for (Player p : onlinePlayers) {
                try {
                    if (p.getIP() != null && p.getUDPPort() > 0) {
                        InetAddress address = InetAddress.getByName(p.getIP());
                        DatagramPacket packet = new DatagramPacket(buffer, buffer.length, address, p.getUDPPort());
                        socket.send(packet); // INVIO (Non ascolto!)
                        System.out.println(">>> Notifica UDP inviata a " + p.getUsername());
                    }
                }catch (IOException e) {
                    System.err.println("Errore invio UDP a " + p.getUsername() + "\n\n" + e.getMessage()); // Non blocca gli altri invii
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    // Helper per invio singolo
    private void sendUDPToSinglePlayer(Player p, String message) {
        try (DatagramSocket socket = new DatagramSocket()) {
            byte[] buffer = message.getBytes(UTF_8);
            if (p.getIP() != null && p.getUDPPort() > 0) {
                InetAddress address = InetAddress.getByName(p.getIP());
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length, address, p.getUDPPort());
                socket.send(packet);
            }
        } catch (IOException e) {
            System.err.println("[UDP Single Error] " + e.getMessage());
        }
    }

    private synchronized void endCurrentGame() {
        if (game == null) return;
        System.out.println(">>> TEMPO SCADUTO! La partita " + game.getGameId() + " è terminata.");

        game.setFinita(true);

        // 1. Calcolo statistiche
        double[] stats = dm.calcolaStatistichePartita(game.getGameId());
        partecipanti = (int) stats[0]; // Cast a int
        // stats[1] sono i "Conclusi", ma per il broadcast semplice non ci servono
        vincitori = (int) stats[2];    // Attenzione all'indice! Vincitori ora è [2]

        // 2.Generazione classifica
        // Recupero la lista sicura dei giocatori loggati dal PlayerManager
        List<Player> allPlayers = new ArrayList<>(pm.getAllLoggedInPlayers());
        verificaPerditaPerTimeout(allPlayers);
        // ordino per punteggio globale decrescente
        allPlayers.sort((p1, p2) -> Integer.compare(p2.getPunteggioGlobale(), p1.getPunteggioGlobale()));

        StringBuilder classifica = new StringBuilder("\n--- CLASSIFICA ---\n");
        int limit = allPlayers.size();
        for (int i = 0; i < limit; i++) {
            Player p = allPlayers.get(i);
            classifica.append((i + 1)).append(". ")
                    .append(p.getUsername()).append(" - Punti: ")
                    .append(p.getPunteggioGlobale()).append("\n");
        }

        // 3. Costruzione Messaggio
        String notificaFine = "PARTITA TERMINATA!\n" +
                "Partecipanti: " + partecipanti + "\n" +
                "Vincitori: " + vincitori + "\n" +
                classifica.toString();

        sendUDPBroadcast(notificaFine);

        // Salvo lo storico dei player
        for (Player p : pm.getAllLoggedInPlayers()) {
            // Salvo i dati della partita (ID corrente) nello storico del player
            p.salvaStatistichePartita(game);
        }

        // Salvo definitivamente lo stato
        dm.saveData();

        // Avvio prossima partita
        this.game = pg.parseNextGame();

        // ripristino lo stato dei Players
        Collection<Player> loggedPlayers = pm.getAllLoggedInPlayers();
        for (Player p : loggedPlayers) {
            p.initValues(game.getGameId());
        }

        // Avvio la nuova partita (Timer e Reset player)
        if (this.game != null) {
            this.game.start(); // Faccio partire il timer della NUOVA partita

            // Aggiungo la nuova partita alla cache storica
            playedGamesCache.put(this.game.getGameId(), this.game);

            // Resetto lo stato locale dei player loggati (punteggio corrente = 0, errori = 0)
            // E passo il nuovo gameId
            for (Player p : pm.getAllLoggedInPlayers()) {
                p.initValues(this.game.getGameId());
            }

            // Invio notifica di inizio nuova partita
            msgBroadcastInfoPartita(); // invio griglia e info della nuova partita
        } else {
            System.err.println("[CRITICAL] Impossibile caricare la prossima partita.");
        }
    }

    private void verificaPerditaPerTimeout(List<Player> players) {
        if (players != null && players.size() > 0) {
            for (Player p : players) {
                if(!p.isWinner() && p.getErroriCommessi()<4)
                    p.increasePerditaPerTmeout();
            }
        }
    }

    public boolean partitaValida(int id){
        return game.getGameId() == id;
    }

    public String checkProposal(Player player, List<String> paroleRicevute) {
        // CONTROLLO VALIDITÀ (Caso: Parole non esistono nella partita)
        // Se l'utente manda parole che non sono tra le 16 correnti
        if (!game.verificaValiditaParole(paroleRicevute)) {
            return "Proposal non valida: alcune parole non appartengono a questa partita.";
            // non aumento gli errori come da specifiche
        }

        // CONTROLLO DUPLICATI UTENTE (Caso: Parole già indovinate)
        // Se l'utente manda parole che LUI ha già risolto in un turno precedente
        if (player.staUsandoParoleGiaIndovinate(paroleRicevute)) {
            return "Proposal non valida: hai già indovinato alcune di queste parole.";
            // non aumento gli errori come da specifiche
        }

        // CONTROLLO LOGICA DI GIOCO
        String theme = game.getCategoryNameIfCorrect(paroleRicevute);

        if (theme != null) {
            // --- CASO VITTORIA GRUPPO ---
            player.aggiungiVittoriaCategoria(paroleRicevute, theme);

            if (player.controllaVittoria()) { // Se ha trovato tutti i gruppi
                return "VITTORIA! Hai completato la partita.";
            }
            return "Corretto! Categoria individuata: " + theme;

        } else {
            // --- CASO ERRORE (Penalità) ---
            // Le parole sono lecite, non le ha ancora usate, ma non formano un gruppo.
            player.aggiungiErrore(); // Qui aumentiamo erroriCommessi e decremento il punteggio

            if (player.controllaPerdita()) { // se ha commesso 4 errori
                return "PERSO. Hai raggiunto il limite di errori.";
            }
            return "Sbagliato. Riprova.";
        }
    }

    public static void shutdown(ExecutorService pool) {
        // Shutdown client executor
        pool.shutdown(); // dico al pool di non accettare nuove task
        try {
            // Aspetto che i thread correnti finiscano
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
                System.err.println("Client executor did not terminate gracefully, forcing shutdown");
                pool.shutdownNow(); // se non hanno finito li forzo --> tento di terminare tutti i thread in esecuzione
            }
        }catch (InterruptedException e) {
            // se siamo stati interrotti mentre attendevamo gentilmente --> niente piu buone maniere --> ricomincio la forzatura
            pool.shutdownNow();
            // salvarsi l'appunto che il pool è terminato non gentilmente --> andrebbe perso questo flag altrimenti
            Thread.currentThread().interrupt();
        }
    }

    /*
        ----- GETTERS & SETTERS -----
    */
    public int getGameId(){
        return game.getGameId();
    }

    public boolean getPartitaFinita(){
        return game.getFinita();
    }

    public Game getCurrentGame(){
        return this.game;
    }

    public int getNumPartecipanti(){
        return partecipanti;
    }

    public int getNumVincitori(){
        return vincitori;
    }

    public String getTempoFormattato() {
        Game g = this.game;
        if (g == null) return "0";

        long remainingMs = calcolaRemainingTime();

        long totalSeconds = remainingMs / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;

        // %02d --> stampa un numero di almeno 2 cifre, riempiendo con 0 se necessario
        return String.format("%d:%02d", minutes, seconds); // mm:ss
    }

    public Game getGameById(int id) {
        // Controllo veloce: è la partita corrente?
        if (game != null && game.getGameId() == id) return game;

        // Controllo cache RAM (per partite giocate in questa sessione server)
        // utile per non rileggere da file se l'abbiamo giocata e terminata e il server non è crollato
        if (playedGamesCache.containsKey(id)) {
            return playedGamesCache.get(id);
        }

        // Server riavviato / Cache vuota --> skip
        // uso il metodo con skipValue() per andare a pescarla dal file senza caricare tutto (ottimizzo)
        System.out.println("[GameManager] Recupero partita ID " + id + " da file tramite Skip...");

        // N.B.: Qui assumiamo (come nel caricamento iniziale delle partite) che l'ordine nel file sia 0, 1, 2... , quindi indice == id
        Game recoveredGame = pg.getGameByIndex(gamesFile, id);

        if (recoveredGame != null) {
            playedGamesCache.put(id, recoveredGame); // la metto in cache così se me la richiede successivamente non devo riaprire il file
            return recoveredGame;
        }

        return null;
    }
}
