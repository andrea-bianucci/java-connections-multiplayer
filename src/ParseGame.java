
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.stream.JsonReader;

import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.IOException;

public class ParseGame {

    /*
        ----- ATTRIBUTI -----
    */
    private static JsonReader reader = null;
    static Gson gson = null;
    private static boolean isStreamFinished = false;

    /*
        ----- ATTRIBUTI E METODI DI GESTIONE ISTANZA SINGLETON -----
    */
    private static ParseGame instance;

    private ParseGame() {
        gson = new GsonBuilder().setPrettyPrinting().create(); // PrettyPrinting rende il JSON più leggibile
    }

    public static ParseGame getInstance() {
        if (instance == null) instance = new ParseGame();
        return instance;
    }

    /*
        ----- METODI DELLA CLASSE -----
    */

    public Game parseNewGame(String gamesFile, int gameToSkip) {
        if (reader == null) { // per sicurezza
            try {
                // Lancerà un'eccezione se il file non c'è
                if (gamesFile.equals("Connections_Data.json")) reader = new JsonReader(new FileReader(gamesFile));
                else throw new FileNotFoundException("Il file deve chiamarsi 'Connections_Data.json'");

                try {
                    reader.beginArray(); // Il file inizia con un array gigante '['

                    // ----- LOGICA DI SKIP (Ripresa a caldo) ------
                    // Se devo saltare delle partite (es. ne ho già giocate 5), uso skipValue
                    // che è velocissimo e non occupa memoria dato che de facto non costruisce alcun oggetto --> passo al token successivo
                    if (gameToSkip >= 0) {
                        System.out.println("[ParseGame] Salto " + gameToSkip + " partite già giocate...");
                        for (int i = 0; i < gameToSkip; i++) {
                            if (reader.hasNext()) {
                                reader.skipValue(); // Salta un intero oggetto { ... } --> salto partite
                            }
                        }
                    }
                } catch (IOException e) {
                    System.err.println("[ParseGame] Errore IO durante lo skip: " + e.getMessage());
                }
            } catch (FileNotFoundException e) {
                System.err.println("[ParseGame] Errore IO: " + e.getMessage());
            }
        }
        return parseNextGame();
    }

    public Game parseNextGame() {
        if (isStreamFinished) {
            // Se il file è finito, lo riapro da capo!
            System.out.println("[ParseGame] File terminato. Ricomincio dalla prima partita.");
            isStreamFinished = false;
            DataManager.getInstance().resetGameHistory(); // svuoto la cartella dello storico
            // Chiamo parseNewGame resettando lo skip a 0 --> rinizio dalla prima partita (gameId = 0)
            return parseNewGame("Connections_Data.json", 0);
        }

        try {
            // Controllo se ci sono ancora elementi nell'array principale
            if (reader.hasNext()) {
                // Gson legge dal punto corrente del reader ESATTAMENTE un oggetto Game.
                return gson.fromJson(reader, Game.class);
            }else {
                // Fine dell'array ']' --> finito il file
                reader.endArray();
                reader.close();
                isStreamFinished = true;
                return null;
            }
        } catch (IOException e) {
            System.err.println("[ParseGame] Errore parsing: " + e.getMessage());
            return null;
        }
    }

    // Metodo "Chirurgico": Apre il file, salta N partite, legge la N+1esima, chiude.
    public Game getGameByIndex(String filename, int targetIndex) {
        try (JsonReader localReader = new JsonReader(new FileReader(filename))) {
            Gson localGson = new Gson();

            // Inizio array '['
            localReader.beginArray();

            // FASE DI SKIP (Veloce)
            // Salto esattamente 'targetIndex' elementi
            int count = 0;
            while (localReader.hasNext() && count < targetIndex) {
                localReader.skipValue(); // <--- LA MAGIA: Salta l'intero oggetto senza leggerlo in memoria
                count++;
            }

            // FASE DI LETTURA (Target)
            // Se c'è ancora qualcosa, vuol dire che siamo arrivati all'indice giusto
            if (localReader.hasNext()) {
                Game g = localGson.fromJson(localReader, Game.class);

                // Controllo di sicurezza: verifichiamo che l'ID corrisponda davvero
                // (Assumiamo che nel file siano ordinati per ID: 0, 1, 2...)
                if (g.getGameId() == targetIndex) {
                    return g;
                }
            }

            // Fine array ']' (opzionale, il try-with-resources chiude comunque)
        } catch (IOException e) {
            System.err.println("[ParseGame] Errore skip-search: " + e.getMessage());
        }
        return null; // Non trovato o indice fuori limite
    }

}
