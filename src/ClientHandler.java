
import com.google.gson.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

public class ClientHandler implements Runnable {

    /*
        ----- ATTRIBUTI -----
    */
    private SocketChannel clientChannel;
    private SelectionKey key;
    private Gson gson;
    private PlayersManager pm;
    private DataManager dm;
    private GameManager gm;
    private StringBuilder messageBuffer; // Accumulatore di frammenti inviati dal Client
    private Player player = null; // giocatore gestito da qualche thread
    private int clientUDPPort;

    /*
        ----- CLASSI DI ISTANZA PER SUPPORTO -----
    */
    public static class ServerResponse {
        private int responseCode;
        private String message;

        public ServerResponse(int responseCode, String message) {
            this.responseCode = responseCode;
            this.message = message;
        }

        public int getResponseCode() {return responseCode;}
        public String getMessage() {return message;}
    }

    /*
        ----- COSTRUTTORE -----
    */
    public ClientHandler(SocketChannel client) {
        this.clientChannel = client;
        this.gson = new Gson();
        this.dm = DataManager.getInstance();
        this.pm = PlayersManager.getInstance();
        this.gm = GameManager.getInstance();
        this.messageBuffer = new StringBuilder();
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    @Override
    public void run() {
        try {
            // Leggo dalla Socket
            ByteBuffer buffer = ByteBuffer.allocate(1024); // alloco il buffer
            int bytesRead = clientChannel.read(buffer); // leggo i dati e li scrivo nel buffer

            if (bytesRead == -1) {
                // Il client ha chiuso la connessione
                gestisciDisconnessione();
                return;
            }

            if (bytesRead > 0) {
                buffer.flip(); // passo in draining mode
                // converto i byte appena letti in stringa e li accodo al buffer
                String fragment = new String(buffer.array(), 0, bytesRead, UTF_8);
                messageBuffer.append(fragment);

                int terminatoreIndex; // controllo se nel buffer c'è almeno un terminatore '\n'
                // Uso un while perché in un solo pacchetto TCP potrebbero esserci 2 comandi appiccicati
                // Esempio buffer: "{"op":"A"}\n{"op":"B"}\n"
                while ((terminatoreIndex = messageBuffer.indexOf("\n")) != -1) {

                    String jsonMessage = messageBuffer.substring(0, terminatoreIndex); // estraggo il messaggio completo (dall'inizio fino al terminatore escluso)
                    // Rimuovo il messaggio processato E il terminatore dal buffer
                    messageBuffer.delete(0, terminatoreIndex + 1); // +1 per cancellare anche \n

                    System.out.println(">>> Messaggio completo ricevuto: " + jsonMessage);

                    // Processo il singolo messaggio pulito
                    try{
                        JsonObject requestObj = gson.fromJson(jsonMessage, JsonObject.class); // Mi consente di fare operazioni come .has(), .get(), ... . Se json mal formato lancia eccezine
                        // Controllo di sicurezza base
                        if (requestObj != null) processRequest(requestObj);
                    }catch (JsonSyntaxException e) {
                        System.err.println("Errore formato JSON: " + jsonMessage);
                    }
                }
                // Se restano caratteri nel messageBuffer senza \n (es. metà comando), rimangono lì per la prossima read().
            }

            // FONDAMENTALE: RIABILITO IL SELETTORE ALLA LETTURA
            // Ho finito di lavorare, dico al ServerMain "se arriva altra roba, avvisami"
            if (key != null && clientChannel.isOpen()) {
                key.interestOps(SelectionKey.OP_READ);
                key.selector().wakeup(); // Sveglia il selettore se si era addormentato --> lui non sa che qua ho cambiato l'interestOps
            }
        }catch (IOException e) {
            try {
                gestisciDisconnessione();
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
        }
    }

    private void gestisciDisconnessione() throws IOException {
        System.out.println(">>> Disconnessione rilevata per client: " + clientChannel.getRemoteAddress());

        // Logout forzato
        // Se ho un oggetto player ed è segnato come loggato, devo buttarlo fuori
        try {
            pm.removePlayersLoggedInBySocketChannel(clientChannel); // Rimuovo dalla lista dei giocatori attivi nel PlayersManager
            if (key != null) key.cancel(); // Dico al selettore: "Dimentica questa chiave, non monitorarla più"
            if (clientChannel.isOpen()) clientChannel.close(); // Chiudo fisicamente la socket
            System.out.println(">>> Client disconnesso.");
        } catch (IOException e) { e.printStackTrace(); }
    }

    private void processRequest(JsonObject jsonRequest) throws IOException {
        System.out.println(">>> Richiesta ricevuta: " + jsonRequest);

        // Parsing della richiesta
        if (!jsonRequest.has("operation") || !jsonRequest.get("operation").isJsonPrimitive()) { // sto controllando se esiste e se è un tipo primitivo di java
            sendResponse(gson.toJson(new ServerResponse(400, "Campo 'operation' mancante.")));
            return;
        }

        String operation = jsonRequest.get("operation").getAsString();
        ServerResponse response; // Oggetto risposta

        switch (operation) {
            case "login":
                response = gestisciLogin(jsonRequest);
                break;
            case "register":
                response = gestisciRegistrazione(jsonRequest);
                break;
            case "logout":
                response = gestisciLogout(jsonRequest);
                break;
            case "updateCredential":
                response = gestisciUpdateCredentials(jsonRequest);
                break;
            case "submitProposal":
                response = gestisciProposal(jsonRequest);
                break;
            case "requestGameInfo":
                response = gestisciGameInfo(jsonRequest);
                break;
            case "requestGameStats":
                response = gestisciGameStats(jsonRequest);
                break;
            case "requestLeaderboard":
                response = gestisciLeaderboard(jsonRequest);
                break;
            case "requestPlayerStats":
                response = gestisciPlayerStats(jsonRequest);
                break;
            case "help":
                response = gestisciHelp(jsonRequest);
                break;
            default:
                response = new ServerResponse(400, "Comando non riconosciuto.");
                break;
        }

        // Invio Risposta TCP
        // Gson trasforma l'oggetto in stringa JSON automaticamente
        // Rispondo al client (anche qui AGGIUNGO \n per simmetria!)
        String responseStr = gson.toJson(response) + "\n";
        sendResponse(responseStr);
    }

    private void sendResponse(String msg) throws IOException {
        if (clientChannel.isOpen()) {
            byte[] bytes = msg.getBytes(UTF_8); // 1. Converti prima in array di byte
            ByteBuffer buffer = ByteBuffer.allocate(bytes.length); // 2. Alloca la dimensione ESATTA dei byte
            buffer.put(bytes);
            buffer.flip();
            // Sincronizziamo la scrittura perché più thread potrebbero scrivere sulla stessa socket
            synchronized (clientChannel) {
                while (buffer.hasRemaining()) {
                    clientChannel.write(buffer);
                }
            }
        }
    }

    private ServerResponse gestisciLogin(JsonObject requestObj) throws IOException {
        // Controllo preventivo di esistenza chiavi
        if (requestObj.get("username").getAsString() == null || requestObj.get("username").isJsonNull() ||
                requestObj.get("psw").getAsString() == null || requestObj.get("psw").isJsonNull() ||
                requestObj.get("udpPort").getAsString() == null || requestObj.get("udpPort").isJsonNull())
            return new ServerResponse(400, "Dati mancanti (username, psw o udpPort non ancora assegnata).");

        String username = requestObj.get("username").getAsString();
        String password = requestObj.get("psw").getAsString();
        String UDPPort =  requestObj.get("udpPort").getAsString();
        try {
            clientUDPPort = Integer.parseInt(UDPPort);
        } catch (NumberFormatException e) {
            return new ServerResponse(400, "Porta UDP non valida.");
        }

        Player player = dm.getLoadedPlayerByUsername(username); // controllo se il Player è registrato
        if (player == null){
            System.out.println(">>> Utente " + username + " non trovata. Deve prima registrarsi.");
            return new ServerResponse(403, "Sei un nuovo utente, devi prima registrarti.");
        }

        // CONTROLLO DOPPIO LOGIN
        // Controllo se è GIA' loggato (PlayersManager)
        if (pm.isPlayerAlreadyLoggedIn(username)) {
            System.out.println(">>> Tentativo di doppio login per: " + username);
            return new ServerResponse(403, "Utente già loggato da un'altra postazione.");
        }

        String clientIp = clientChannel.socket().getInetAddress().getHostAddress();
        boolean success = false;
        if (player.getPsw().equals(password)) { // verifico le credenziali --> la username l'ho gia verificata con getLoadedPlayerByUsername()
            player.setIP(clientIp);
            player.setUDPPort(clientUDPPort);
            if (player.getIdPartitaCorrente() != gm.getGameId()) { // se non era gia loggato per quella partita
                player.incrementaPartiteGiocate();
                player.aggiungiPartitaGiocata(gm.getGameId());
                player.initValues(gm.getGameId());
            }
            pm.addNewPlayersLoggedIn(clientChannel, player); // lo aggiungo alla lista dei Players Loggati
            success = true;
        }

        if (success){
            // Appena loggato, gli mando info sulla partita in corso
            gm.sendGameStatusToPlayer(player);
            System.out.println(">>> Utente " + username + " loggato correttamente");
            return new ServerResponse(200, "Login effettuato con successo.");
        }else{
            System.out.println(">>> Utente " + username + ": Username o password errati.");
            return new ServerResponse(401, "Username o password errati.");
        }
    }

    private ServerResponse gestisciRegistrazione(JsonObject requestObj) {
        // Controllo preventivo di esistenza chiavi
        if (requestObj.get("username").getAsString() == null || requestObj.get("username").isJsonNull() ||
                requestObj.get("psw").getAsString() == null || requestObj.get("psw").isJsonNull())
            return new ServerResponse(400, "Dati mancanti (username, psw).");

        String username = requestObj.get("username").getAsString();
        String password = requestObj.get("psw").getAsString();

        Player player = dm.getLoadedPlayerByUsername(username);
        if (player != null) { // esiste gia nell'elenco degli utenti registrati
            System.out.println(">>> Utente " + username + " esiste gia. Deve semplicemente loggarsi.");
            return new ServerResponse(403, "Sei gia registrato. Devi solamente loggarti.");
        }else {
            player = new Player(username, password); // istanzio il nuovo giocatore
            dm.addNewLoadedPlayer(username, player); // lo aggiungo all'elenco degli utenti registrati
        }

        System.out.println(">>> Utente " + username + " registrato con successo");
        return new ServerResponse(200, "Registrazione effettuata con successo. Loggati per poter giocare.");
    }

    private ServerResponse gestisciLogout(JsonObject requestObj) {
        Player player = pm.getPlayersLoggedInBySocketChannel(clientChannel); // ricavo il player che si vuole disconnettere
        if (player == null) return new ServerResponse(400, "Non ti sei mai loggato.");

        pm.removePlayersLoggedInBySocketChannel(clientChannel); // lo tolgo dall'elenco dei players loggati
        return new ServerResponse(200, "Logout effettuato");
    }

    private ServerResponse gestisciUpdateCredentials(JsonObject requestObj) {
        // Controllo preventivo di esistenza chiavi
        if (requestObj.get("oldUsername").getAsString() == null || requestObj.get("oldUsername").isJsonNull() ||
                requestObj.get("newUsername").getAsString() == null || requestObj.get("newUsername").isJsonNull() ||
                requestObj.get("oldPsw").getAsString() == null || requestObj.get("oldPsw").isJsonNull() ||
                requestObj.get("newPsw").getAsString() == null || requestObj.get("newPsw").isJsonNull())
            return new ServerResponse(400, "Dati mancanti (oldUsername, newUsername, oldPassword, newPassword).");

        String oldUsername = requestObj.get("oldUsername").getAsString();
        String oldPassword = requestObj.get("oldPsw").getAsString(); // Recupero la vecchia pass per verifica

        Player player = dm.getLoadedPlayerByUsername(oldUsername);

        if (player == null) {
            return new ServerResponse(404, "Utente non trovato.");
        } else {
            // VERIFICA PASSWORD: Solo se la vecchia password corrisponde posso cambiare i dati
            if (player.getPsw().equals(oldPassword)){

                // ----- KICK DELLA VITTIMA dell'hacker -----
                // Se c'è un Client A loggato con questo username (che non sono io), buttalo fuori.
                // Lo faccio PRIMA di cambiare i dati, usando il vecchio username per trovarlo.
                pm.kickUser(oldUsername, clientChannel);

                String newUsername = requestObj.get("newUsername").getAsString();
                String newPassword = requestObj.get("newPsw").getAsString();

                // Aggiorno i dati in memoria (e nel file JSON tramite DataManager)
                player.setUsername(newUsername);
                player.setPsw(newPassword);

                // Aggiorno la chiave nella mappa globale del DataManager
                dm.updateKeyLoadedPlayer(oldUsername, newUsername);

                System.out.println(">>> Credenziali aggiornate per " + oldUsername + " -> " + newUsername);
                return new ServerResponse(200, "Credenziali aggiornate. Se eri loggato altrove, sei stato disconnesso.");
            } else {
                return new ServerResponse(401, "Vecchia password errata. Impossibile aggiornare.");
            }
        }
    }

    private ServerResponse gestisciProposal(JsonObject requestObj) {
        Player player = pm.getPlayersLoggedInBySocketChannel(clientChannel);
        if (player == null) { // utente non loggato --> forse anche non registrato si vedra quando proverà a fare login
            System.out.println(">>> Utente non loggato. Proposal non accettata.");
            return new ServerResponse(403, "Per poter giocare devi prima loggarti.");
        }

        // Controllo se è presente il campo "words"
        if (!requestObj.has("words")) return new ServerResponse(400, "Campo 'words' mancante");

        // Estraggo l'array JSON words
        JsonArray wordsArray = requestObj.getAsJsonArray("words");
        List<String> paroleRicevute = new ArrayList<>(); // Converto JsonArray in ArrayList<String>
        for (JsonElement elem : wordsArray) {
            paroleRicevute.add(elem.getAsString().toUpperCase());
        }

        // Validazione (devono essere 4 parole)
        if (paroleRicevute.size() != 4) return new ServerResponse(400, "Devi inviare esattamente 4 parole.");
        else if (gm.getGameById(player.getIdPartitaCorrente()).getFinita())
            return new ServerResponse(400, "Proposal di una partita gia terminata.");
        else if (player.getPartitaFinita())
            return new ServerResponse(400, "Hai gia concluso questa partita. Attendi l'inizio della prossima!");

        System.out.println(">>> L'utente propone: " + paroleRicevute);

        // Delego al GameManager il controllo di validità della proposal
        String ris = gm.checkProposal(player, paroleRicevute);

        // Gestione Risposta
        // Se la stringa inizia con "VITTORIA", "Corretto", "Sbagliato" o "PERSO" è una risposta valida di gioco (200 OK)
        // Se inizia con "Proposal non valida" è un errore utente ma non di protocollo (200 OK con messaggio di avviso)
        if (ris.startsWith("VITTORIA")) return new ServerResponse(200, ris);
        else if (ris.startsWith("PERSO")) return new ServerResponse(200, ris);
        else return new ServerResponse(200, ris); // Caso generico (Corretto, Sbagliato, Non Valido)
    }

    private ServerResponse gestisciGameInfo(JsonObject requestObj) {
        Player player = pm.getPlayersLoggedInBySocketChannel(clientChannel);
        if (player == null) return new ServerResponse(401, sendError("Non sei loggato."));

        int reqGameId = -1;
        if (requestObj.has("gameId")) {
            reqGameId = requestObj.get("gameId").getAsInt();
        }

        Game currentGame = gm.getCurrentGame();
        JsonObject data = new JsonObject();

        // ----- CASO A: Partita CORRENTE -----
        if (currentGame != null && (reqGameId == -1 || reqGameId == currentGame.getGameId())) {
            data.addProperty("responseCode", 200);
            data.addProperty("gameId", currentGame.getGameId());
            data.addProperty("state", "attiva");
            data.addProperty("tempoRimanente", gm.getTempoFormattato());
            data.addProperty("punteggioCorrente", player.getPunteggioCorrente());
            data.addProperty("erroriCommessi", player.getErroriCommessi());
            data.add("gruppiIndovinati", gson.toJsonTree(player.getGruppiIndovinati()));

            List<String> rimaste = new ArrayList<>(currentGame.getShuffledWords());
            rimaste.removeAll(player.getParoleIndovinate());
            data.add("paroleRimaste", gson.toJsonTree(rimaste));

            return new ServerResponse(200, data.toString());
        }
        // ----- CASO B: Partita CONCLUSA (Storico) -----
        else if (reqGameId != -1) {

            // Impedisco di spoilerarmi le partite future
            int currentGameId = (currentGame != null) ? currentGame.getGameId() : 0;

            // Se l'ID richiesto è maggiore o uguale a quello corrente, blocco tutto.
            // (N.B.: se fosse uguale sarebbe dovuto entrare nel CASO A. Se siamo qui,
            // o è futura, o c'è un disallineamento, comunque non dobbiamo mostrare le soluzioni).
            if (reqGameId >= currentGameId) return new ServerResponse(403, sendError("Non puoi richiedere info su partite future o non ancora terminate."));

            // Recupero la partita (Soluzioni)
            // --> funziona anche post-crash grazie al lazy loading dal file
            Game oldGame = gm.getGameById(reqGameId);
            if (oldGame == null) return new ServerResponse(404, "Partita inesistente.");

            // Recupero le sue statistiche
            // --> funziona anche post-crash perché caricate da players.json
            Player.GameStats oldStats = player.getStatsForGame(reqGameId);

            data.addProperty("responseCode", 200);
            data.addProperty("gameId", reqGameId);
            data.addProperty("state", "conclusa"); // Stato per il client

            if (oldStats != null){
                // ECCO I DATI CHE CERCAVI:
                data.addProperty("punteggioOttenuto", oldStats.punteggioOttenuto);
                data.addProperty("numeroErroriCommessi", oldStats.numeroErroriCommessi);
                data.addProperty("numeroProposteCorrette", oldStats.numeroProposteCorrette);
            }else{
                // Partita esistente ma non l'ha giocata il player che ha fatto richiesta
                data.addProperty("punteggioOttenuto", 0);
                data.addProperty("numeroErroriCommessi", 0);
                data.addProperty("numeroProposteCorrette", 0);
                data.addProperty("message", "Non hai partecipato a questa partita.");
            }

            // 3. Aggiungo le Soluzioni (Assegnazione corretta)
            JsonArray soluzione = new JsonArray();
            for (Game.Category cat : oldGame.getGroups()) {
                JsonObject gruppo = new JsonObject();
                gruppo.addProperty("categoria", cat.getTheme());
                gruppo.add("parole", gson.toJsonTree(cat.getWords()));
                soluzione.add(gruppo);
            }
            data.add("soluzioni", soluzione);

            return new ServerResponse(200, data.toString());
        }
        return new ServerResponse(404, sendError("Richiesta non valida."));
    }

    private ServerResponse gestisciGameStats(JsonObject requestObj) {
        Player player = pm.getPlayersLoggedInBySocketChannel(clientChannel);
        if (player == null) return new ServerResponse(401, sendError("Non sei loggato."));

        int reqGameId = -1;
        if (requestObj.has("gameId")) reqGameId = requestObj.get("gameId").getAsInt();

        Game currentGame = gm.getCurrentGame();
        JsonObject data = new JsonObject();

        // ----- CASO A: Partita IN CORSO (Stats Live dalla RAM) -----
        if (currentGame != null && (reqGameId == -1 || reqGameId == currentGame.getGameId())) {
            data.addProperty("responseCode", 200);
            data.addProperty("gameId", currentGame.getGameId());
            data.addProperty("state", "attiva");
            data.addProperty("tempoRimanente", gm.getTempoFormattato());

            // Calcolo stats live sui giocatori connessi
            Collection<Player> activePlayers = pm.getAllLoggedInPlayers();
            int countActive = 0;
            int countFinished = 0;
            int countWon = 0;

            for (Player p : activePlayers) {
                if (p.getPartitaFinita()) {
                    countFinished++;
                    if (p.isWinner()) countWon++;
                } else {
                    countActive++;
                }
            }

            data.addProperty("giocatoriInCorso", countActive);
            data.addProperty("giocatoriConclusi", countFinished);
            data.addProperty("giocatoriVittoria", countWon);

            return new ServerResponse(200, data.toString());
        }

        // ----- CASO B: Partita CONCLUSA (Stats Storiche da File) -----
        else if (reqGameId != -1) {

            // Provo a recuperare lo SNAPSHOT dal DataManager
            // Questo legge il file "game_ID.json" che contiene già i totali calcolati alla fine della partita
            DataManager.GameStateLog archivedStats = dm.getArchivedGameStats(reqGameId);

            if (archivedStats != null) {
                data.addProperty("responseCode", 200);
                data.addProperty("gameId", reqGameId);
                data.addProperty("state", "conclusa");

                // Mappo i campi dell'oggetto GameStateLog nel JSON di risposta
                data.addProperty("partecipantiTotali", archivedStats.numPartecipanti);
                data.addProperty("giocatoriConclusi", archivedStats.numConclusi);
                data.addProperty("giocatoriVittoria", archivedStats.numVincitori);

                double media = Math.round(archivedStats.punteggioMedio * 100.0) / 100.0; // arrotondamento media
                data.addProperty("punteggioMedio", media);

                return new ServerResponse(200, data.toString());
            } else {
                return new ServerResponse(404, sendError("Statistiche partita non trovate (forse non ancora conclusa)."));
            }
        }

        return new ServerResponse(404, sendError("Richiesta non valida."));
    }

    private ServerResponse gestisciLeaderboard(JsonObject requestObj) {
        Player player = pm.getPlayersLoggedInBySocketChannel(clientChannel);
        if (player == null) return new ServerResponse(401, sendError("Non sei loggato."));

        // Recupero tutti i player e li ordino (Score decrescente)
        List<Player> allPlayers = new ArrayList<>(dm.getLoadedPlayers());
        allPlayers.sort((p1, p2) -> Integer.compare(p2.getPunteggioGlobale(), p1.getPunteggioGlobale()));

        int limit = allPlayers.size(); // Default: tutti. Atrimenti: i primi k (fino a reqLimit).
        if (requestObj.has("limit")) {
            int reqLimit = requestObj.get("limit").getAsInt();
            if (reqLimit > 0 && reqLimit < limit) {
                limit = reqLimit;
            }
        }

        String targetUsername = null;
        if (requestObj.has("username")) {
            targetUsername = requestObj.get("username").getAsString();
        }

        JsonObject responseData = new JsonObject();

        // COSTRUZIONE LISTA (Leaderboard) - tagliata a 'limit'
        JsonArray rankingArray = new JsonArray();
        for (int i = 0; i < limit; i++) {
            Player p = allPlayers.get(i);
            JsonObject pObj = new JsonObject();
            pObj.addProperty("rank", i + 1);
            pObj.addProperty("username", p.getUsername());
            pObj.addProperty("score", p.getPunteggioGlobale());
            rankingArray.add(pObj);
        }
        responseData.add("leaderboard", rankingArray);

        // RICERCA UTENTE SPECIFICO (Se richiesto)
        // Lo cerco in tutta la lista, non solo nella Top K!
        if (targetUsername != null) {
            boolean found = false;
            for (int i = 0; i < allPlayers.size(); i++) {
                Player p = allPlayers.get(i);
                if (p.getUsername().equals(targetUsername)) {
                    JsonObject targetObj = new JsonObject();
                    targetObj.addProperty("rank", i + 1); // Posizione reale
                    targetObj.addProperty("username", p.getUsername());
                    targetObj.addProperty("score", p.getPunteggioGlobale());
                    responseData.add("requestedUser", targetObj);
                    found = true;
                    break;
                }
            }
            if (!found) {
                responseData.addProperty("message", "Utente " + targetUsername + " non trovato in classifica.");
            }
        }

        return new ServerResponse(200, responseData.toString());
    }

    private ServerResponse gestisciPlayerStats(JsonObject requestObj) {
        Player player = pm.getPlayersLoggedInBySocketChannel(clientChannel);
        if (player == null) return new ServerResponse(401, sendError("Non sei loggato."));

        JsonObject stats = new JsonObject();

        // Recupero i contatori degli esiti
        int won = player.getTotVinte();
        int lostErrors = player.getTotPersePerErrori(); // "completing 4 mistakes"
        int lostTimeout = player.getTotPersePerTimeout(); // "did not finish"

        int totalPlayed = won + lostErrors + lostTimeout;

        // Calcolo percentuali (Gestione divisione per zero)
        double winRate = (totalPlayed > 0) ? ((double) won / totalPlayed) * 100 : 0.0;
        double lossRate = (totalPlayed > 0) ? ((double) lostErrors / totalPlayed) * 100 : 0.0;

        // Costruzione JSON
        stats.addProperty("puzzlesCompleted", totalPlayed);
        stats.addProperty("winRatePercentage", Math.round(winRate * 100.0) / 100.0);
        stats.addProperty("lossRatePercentage", Math.round(lossRate * 100.0) / 100.0);
        stats.addProperty("currentStreak", player.getStreakCorrente()); // Usa getter corretto
        stats.addProperty("maxStreak", player.getMaxStreak());

        // Perfect Puzzles (Indice 0 dell'istogramma vittorie)
        int[] winsHisto = player.getIstogrammaErrori(); // Questo contiene solo [0, 1, 2, 3] errori VINTI
        stats.addProperty("perfectPuzzles", winsHisto[0]);

        // COSTRUZIONE ISTOGRAMMA COMPLETO
        // deve contenere: [Vinte0, Vinte1, Vinte2, Vinte3, Perse4, Timeout]
        JsonArray fullHistoArray = new JsonArray();

        // Aggiungo vittorie (0-3 errori)
        for (int val : winsHisto) {
            fullHistoArray.add(val);
        }
        // Aggiungo sconfitte per errori (equivalente a "4 mistakes")
        fullHistoArray.add(lostErrors);
        // Aggiungo non finite (Timeout)
        fullHistoArray.add(lostTimeout);

        stats.add("mistakeHistogram", fullHistoArray);

        return new ServerResponse(200, stats.toString());
    }

    private ServerResponse gestisciHelp(JsonObject requestObj) {
        String helpMsg = "Comandi disponibili: \n" +
                "login <username> <password>, \n" +
                "logout, \n" +
                "register <username>, <password>, \n" +
                "updateCredentials <oldUsername> <newUsername> <oldPassword> <newPassword>\n" +
                "submitProposal <parola1> <parola2> <parola3> <parola4>, \n" +
                "requestPlayerStats, \n" +
                "requestGameInfo <idGame>, \n" +
                "requestGameStats <idGame>, \n" +
                "requestLeaderboard <playerName> <topPlayers>, \n";
        return new ServerResponse(200, helpMsg);
    }

    // Helper per inviare errori JSON uniformi
    private String sendError(String msg) {
        JsonObject err = new JsonObject();
        err.addProperty("error", msg);
        return err.toString();
    }

    /*
        ----- GETTERS & SETTERS -----
    */
    public void setSelectionKey(SelectionKey key) {
        this.key = key;
    }
}
