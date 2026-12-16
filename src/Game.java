
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class Game {
    /*
        ----- ATTRIBUTI -----
    */
    private int gameId;
    private List<Category> groups; // lista di Categorie
    private boolean finita;
    private long gameStartTime;



    /*
        ----- CLASSI DI ISTANZA PER SUPPORTO -----
    */
    public static class Category {
        private String theme; // Nome gruppo
        private List<String> words; // Le 4 parole

        // Metodo pr controllare le proposal del giocatore
        public boolean isSameGroup(List<String> proposedWords) {
            if (proposedWords == null || this.words == null) return false;
            // Verifica se le liste contengono gli stessi elementi, ignorando l'ordine
            return this.words.containsAll(proposedWords) && proposedWords.containsAll(this.words);
        }

        // ----- Getters -----
        public List<String> getWords() { return words; }
        public String getTheme() { return theme; }
    }

    /*
        ----- COSTRUTTORE -----
    */
    public Game(int gameId, List<Category> groups) {
        this.gameId = gameId;
        this.groups = groups;
        this.finita = false;
        this.gameStartTime = System.currentTimeMillis();
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    // Controlla se le 4 parole appartengono a UN SINGOLO gruppo corretto
    public String getCategoryNameIfCorrect(List<String> paroleRicevute) {
        for (Category cat : groups) {
            if (cat.isSameGroup(paroleRicevute)) {
                return cat.getTheme(); // Restituisce il nome del tema se corretto
            }
        }
        return null; // Nessun gruppo corrisponde
    }

    // Controlla se TUTTE le parole inviate esistono in QUESTA partita
    public boolean verificaValiditaParole(List<String> paroleRicevute) {
        if (paroleRicevute == null) return false;

        List<String> allWords = new ArrayList<>();
        for (Category cat : groups) {
            allWords.addAll(cat.getWords());
        }
        return allWords.containsAll(paroleRicevute);
    }

    public List<String> getShuffledWords() {
        List<String> allWords = new ArrayList<>();
        for (Category cat : groups) {
            allWords.addAll(cat.getWords()); // prendo le 4 parole di ogni categoria
        }
        Collections.shuffle(allWords); // mescolo le parole
        return allWords;
    }

    public void start() {
        this.gameStartTime = System.currentTimeMillis();
    }

    // Serve per ripristinare il tempo corretto dopo un crash del server
    public void setStartTimeForResume(long savedRemainingTime, long totalDurationMinutes) {
        long durationMs = java.util.concurrent.TimeUnit.MINUTES.toMillis(totalDurationMinutes);
        long timeAlreadyElapsed = durationMs - savedRemainingTime;
        this.gameStartTime = System.currentTimeMillis() - timeAlreadyElapsed;
    }

    /*
        ----- GETTERS & SETTERS
    */
    public int getGameId() {
        return gameId;
    }
    public List<Category> getGroups() {
        return groups;
    }

    public void setFinita(boolean finita) {
        this.finita = finita;
    }
    public boolean getFinita() {
        return finita;
    }

    public long getGameStartTime() {
        return gameStartTime;
    }

    public List<String> getParoleDatoGruppo(String theme) {
        for (Category cat : groups) {
            if (cat.getTheme().equals(theme)) {
                return cat.getWords();
            }
        }
        return null;
    }

    public List<String> getSoluzioni(){
        List<String> soluzioni = new ArrayList<>();
        for (Category cat : groups) {
            soluzioni.add(cat.getTheme() + ": " + cat.getWords());
        }
        return soluzioni;
    }
}
