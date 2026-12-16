
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class Player {

    /*
        ----- ATTRIBUTI -----
    */
    private String username;
    private String psw;
    private volatile String IP; // volatili per avere visibilita immediata
    private volatile int UDPPort;
    private Set<String> paroleIndovinate;// Set per tracciare le parole singole già indovinate


    // variabili per statistiche generali del giocatore
    private AtomicInteger totPartiteGiocate;
    private List<Integer> idGiocate;
    private AtomicInteger totVinte; // concluse con successo
    private List<Integer> idVinte;
    private AtomicInteger totPersePerErrori; // finite per troppi errori
    private AtomicInteger totPersePerTimeout; // finite per tempo scaduto
    private AtomicInteger streakCorrente; // Quante vittorie consecutive ha fatto l'utente adesso. (Se perde, torna a 0).
    private AtomicInteger maxStreak; // Il record personale di vittorie consecutive.
    private AtomicInteger punteggioGlobale = new AtomicInteger(0);

    private int[] istogrammaErrori = new int[4];// [0] = #vittorie con 0 errori, [1] = #vittorie con 1 errore, ...
    // Storico (Mappa sincronizzata)
    private Map<Integer, GameStats> matchHistory;

    // variabili volatile per gestire i dati della partita corrente --> risolvere problemi di disconnessioni durante la partita
    private volatile int idPartitaCorrente = -1; // per sapere a quale partita riferiscono i dati attuali
    private AtomicInteger punteggioCorrente = new AtomicInteger(0);
    private AtomicInteger erroriCommessi = new AtomicInteger(0); // tra 0 e 4 --> se arriva a 4 perdo la partita

    private CopyOnWriteArrayList<String> gruppiIndovinati; // // lista di theme gia indovinati --> molte letture (broadcast), poche scritture (vittoria)

    private AtomicBoolean partitaFinita = new AtomicBoolean(false);
    private AtomicBoolean vincita = new AtomicBoolean(false);

    /*
        ----- CLASSI DI ISTANZA -----
    */
    // Classe interna per i dati storici
    public static class GameStats {
        public int gameId;
        public int numeroProposteCorrette;
        public int numeroErroriCommessi;
        public int punteggioOttenuto;
        public List<String> soluzioni; // corretta assegnazione ai gruppi

        public GameStats(int gameId, int numeroProposteCorrette, int numeroErroriCommessi, int punteggioOttenuto, List<String> soluzioni) {
            this.gameId = gameId;
            this.numeroProposteCorrette = numeroProposteCorrette;
            this.numeroErroriCommessi = numeroErroriCommessi;
            this.punteggioOttenuto = punteggioOttenuto;
            this.soluzioni = soluzioni;
        }
    }

    /*
        ----- COSTRUTTORE -----
    */
    public Player(String username, String psw) {
        this.username = username;
        this.psw = psw;
        this.IP = "";
        this.UDPPort = -1;
        // DataManager leggerà questa lista per salvarla su file
        // ClientHandler (un altro thread ancora) potrebbe scriverci sopra
        this.gruppiIndovinati = new CopyOnWriteArrayList<>();
        this.paroleIndovinate = Collections.synchronizedSet(new HashSet<>()); // velocizza la ricerca e sinchronized
        this.matchHistory = Collections.synchronizedMap(new HashMap<>());

        this.totPartiteGiocate = new AtomicInteger(0);
        this.idGiocate = Collections.synchronizedList(new ArrayList<>());
        this.totVinte = new AtomicInteger(0);
        this.idVinte = Collections.synchronizedList(new ArrayList<>());
        this.totPersePerErrori = new AtomicInteger(0);
        this.totPersePerTimeout = new AtomicInteger(0);
        this.streakCorrente = new AtomicInteger(0);
        this.maxStreak = new AtomicInteger(0);
        initValues(-1); // inizializzazione fittizia, verrà sovrascritta quando inizia una nuova partita
    }

    // Costruttore di copia --> SNAPSHOT
    // per scrittura consistente su disco (no lettura inconsistente/perdita di aggiornamento)
    public Player(Player other) {
        synchronized (other) {
            this.username = other.username;
            this.psw = other.psw;
            this.totPartiteGiocate = new AtomicInteger(other.totPartiteGiocate.get());
            this.totVinte = new AtomicInteger(other.totVinte.get());
            this.totPersePerErrori = new AtomicInteger(other.totPersePerErrori.get());
            this.totPersePerTimeout = new AtomicInteger(other.totPersePerTimeout.get());
            this.streakCorrente = new AtomicInteger(other.streakCorrente.get());
            this.maxStreak = new AtomicInteger(other.maxStreak.get());
            this.punteggioGlobale = new AtomicInteger(other.punteggioGlobale.get());
            this.istogrammaErrori = other.istogrammaErrori.clone();
            this.idGiocate = Collections.synchronizedList(new ArrayList<>(other.idGiocate));
            this.idVinte = Collections.synchronizedList(new ArrayList<>(other.idVinte));
            this.matchHistory = Collections.synchronizedMap(new HashMap<>(other.matchHistory));

            this.idPartitaCorrente = other.idPartitaCorrente;
            this.punteggioCorrente = new AtomicInteger(other.punteggioCorrente.get());
            this.erroriCommessi = new AtomicInteger(other.erroriCommessi.get());
            this.gruppiIndovinati = new CopyOnWriteArrayList<>(other.gruppiIndovinati);
            this.paroleIndovinate = Collections.synchronizedSet(new HashSet<>(other.paroleIndovinate));
            this.partitaFinita = new AtomicBoolean(other.partitaFinita.get());
            this.vincita = new AtomicBoolean(other.vincita.get());
        }
    }

    /*
        ----- METODI DELLA CLASSE -----
    */

    public synchronized void initValues(int idPartita) {
        this.idPartitaCorrente = idPartita;
        this.punteggioCorrente.set(0);
        this.erroriCommessi.set(0);
        this.vincita.set(false);
        this.partitaFinita.set(false);
        this.gruppiIndovinati = new CopyOnWriteArrayList<>();
        this.paroleIndovinate = Collections.synchronizedSet(new HashSet<>());
    }

    public void salvaStatistichePartita(Game game) {
        // Creo un oggetto snapshot dei dati attuali
        GameStats stats = new GameStats(
                game.getGameId(),
                this.gruppiIndovinati.size(),
                this.erroriCommessi.get(),
                this.punteggioCorrente.get(),
                game.getSoluzioni()
        );
        this.matchHistory.put(game.getGameId(), stats);
    }

    public synchronized void aggiungiVittoriaCategoria(List<String> parole, String theme) {
        paroleIndovinate.addAll(parole); // aggiungo le parole a quelle gia indovinate
        gruppiIndovinati.add(theme); // aggiungo il theme tra quelli indovinati
        this.punteggioCorrente.addAndGet(6);
        this.punteggioGlobale.addAndGet(6);
    }

    public synchronized void aggiungiErrore(){
        this.erroriCommessi.incrementAndGet();
        this.punteggioCorrente.addAndGet(-4);
        this.punteggioGlobale.addAndGet(-4);
    }

    public synchronized boolean controllaVittoria(){
        if(this.gruppiIndovinati.size() == 3){ // ha indovinato il 3° gruppo -> vince automaticamente il 4°
            this.totPartiteGiocate.incrementAndGet();
            this.totVinte.incrementAndGet();
            this.streakCorrente.incrementAndGet();

            if (streakCorrente.get() > maxStreak.get()) {
                maxStreak.set(streakCorrente.get());
            }

            int err = this.erroriCommessi.get();
            if (err >= 0 && err < 4) {
                this.istogrammaErrori[err]++;
            }

            // Aggiungiamo ID partita vinta se non c'è
            if (!this.idVinte.contains(idPartitaCorrente)) {
                this.idVinte.add(idPartitaCorrente);
            }

            this.partitaFinita.set(true);
            this.vincita.set(true);
            return true;
        }
        return false;
    }

    public synchronized boolean controllaPerdita(){
        if (this.erroriCommessi.get() == 4){
            this.totPersePerErrori.incrementAndGet();
            this.streakCorrente.set(0); // Reset streak
            this.partitaFinita.set(true);
            return true;
        }
        return false;
    }

    // Controlla se l'utente sta provando a usare parole che ha gia risolto
    public boolean staUsandoParoleGiaIndovinate(List<String> proposal) {
        Set<String> safeSet = getParoleIndovinate();
        synchronized(safeSet) { // Iterazione sicura su Set sincronizzato
            for (String parola : proposal) {
                if (safeSet.contains(parola)) return true;
            }
        }
        return false;
    }

    /*
        ----- GETTERS & SETTERS -----
    */
    public int getPunteggioCorrente() { return punteggioCorrente.get(); }
    public int getErroriCommessi() { return erroriCommessi.get(); }
    public boolean getPartitaFinita() { return partitaFinita.get(); }
    public boolean isWinner() { return vincita.get(); }
    public int getIdPartitaCorrente() { return idPartitaCorrente; }

    // Per le liste, assicuriamo di non ritornare null
    public List<String> getGruppiIndovinati() {
        if (gruppiIndovinati == null) gruppiIndovinati = new CopyOnWriteArrayList<>();
        return gruppiIndovinati;
    }

    public Set<String> getParoleIndovinate() {
        if (paroleIndovinate == null) paroleIndovinate = Collections.synchronizedSet(new HashSet<>());
        return paroleIndovinate;
    }

    public void setParoleIndovinateLista(List<String> list) {
        getParoleIndovinate().addAll(list);
    }

    // Metodi stats globali
    public int getPunteggioGlobale() { return punteggioGlobale.get(); }
    public int getTotPartiteGiocate() { return totPartiteGiocate.get(); }
    public int getTotVinte() { return totVinte.get(); }
    public int getMaxStreak() { return maxStreak.get(); }
    public int[] getIstogrammaErrori() { return istogrammaErrori; } // Array non atomico ma modificato in synchronized

    public GameStats getStatsForGame(int gameId) {
        if(matchHistory == null) matchHistory = Collections.synchronizedMap(new HashMap<>());
        return matchHistory.get(gameId);
    }

    public void incrementaPartiteGiocate() { this.totPartiteGiocate.incrementAndGet(); }

    public void aggiungiPartitaGiocata(int gameId){
        if (!hasPlayedById(gameId)) this.idGiocate.add(gameId);
    }

    public boolean hasPlayedById(int gameId){
        if(idGiocate == null) idGiocate = Collections.synchronizedList(new ArrayList<>());
        return idGiocate.contains(gameId);
    }
    public boolean hasWonById(int gameId){
        if(idVinte == null) idVinte = Collections.synchronizedList(new ArrayList<>());
        return idVinte.contains(gameId);
    }

    // Getters/Setters semplici
    public void setUsername(String u) { this.username = u; }
    public String getUsername() { return username; }
    public void setPsw(String p) { this.psw = p; }
    public String getPsw() { return psw; }
    public void setIP(String ip) { this.IP = ip; }
    public String getIP() { return IP; }
    public void setUDPPort(int p) { this.UDPPort = p; }
    public int getUDPPort() { return UDPPort; }

    // Metodo getSnapshot sincronizzato (già corretto nel costruttore di copia)
    public Player getSnapshot() {
        return new Player(this);
    }

    public int getTotPersePerErrori() {
        return totPersePerErrori.get();
    }

    public void increasePerditaPerTmeout(){
        if (!this.vincita.get()) {
            this.totPersePerTimeout.incrementAndGet();
            this.streakCorrente.set(0); // Reset streak anche qui
        }
    }

    public int getTotPersePerTimeout() {
        return totPersePerTimeout.get();
    }

    public int getStreakCorrente() {
        return streakCorrente.get();
    }
}
