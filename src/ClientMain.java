
import com.google.gson.*;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

import static java.nio.charset.StandardCharsets.UTF_8;

public class ClientMain {

    /*
        ----- PARAMETRI DI CONFIGUAZIONE (letti da file config) -----
    */
    private static int SERVER_TCP_PORT;
    private static int SERVER_UDP_PORT;
    private static String SERVER_IP;

    /*
        ----- ATTRIBUTI -----
    */
    // BlockingQueue per gestire il blocco di Scanner --> capacità 10 (fino a 10 comandi completi in coda --> sufficiente)
    private static BlockingQueue<String> commandQueue = new ArrayBlockingQueue<>(10); // --> Ho 1 thread che scrive e 1 che legge. Il vantaggio dei due lock della Linked è totalmente inutile qui
    private static Selector selector;
    private static StringBuilder incomingBuffer = new StringBuilder(); // Accumulatore per i messaggi frammentati dal server
    private static int CLIENT_UDP_PORT = -1;
    private static DataManager dm = DataManager.getInstance();
    private static ClientUDP udpListenerInstance = null;
    private static ConsoleProducer consoleProducerInstance;
    private static Gson gson = new Gson();

    private static boolean isConnected = false; // Stato TCP
    private static boolean isLogged = false;    // Stato Logico (Applicativo)

    /*
        ----- THREAD POOL -----
    */
    // Uso un Thread per gestire l'unica connessione UDP con il Server
    private static Thread udpThread;

    /*
        ----- MAIN -----
    */
    public static void main(String[] args) {
        loadConfig();
        serverConnection();
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    private static void loadConfig(){
        File file = new File("client_config.properties");
        try (FileReader reader = new FileReader(file)) {
            Properties prop = new Properties(); // creo un oggetto Properties
            prop.load(reader); // gli passo il file dove andare a prendere le informazioni --> si crea una sorta di HashMap (chiave:valore)

            // N.B.: getProperty restituisce una String, dobbiamo convertirla in int
            String portTCP = prop.getProperty("server_tcp_port"); // Lettura della porta TCP
            String portUDP = prop.getProperty("server_udp_port");// Lettura della porta UDP
            String ip = prop.getProperty("server_ip");
            if (portTCP == null)
                throw new IOException("[ServerMain]: Parametro 'server_tcp_port' mancante nel file di configurazione.");
            else if (portUDP == null)
                throw new IOException("[ServerMain]: Parametro 'server_udp_port' mancante nel file di configurazione.");
            else if (ip == null)
                throw new IOException("[ServerMain]: Parametro 'server_ip' mancante nel file di configurazione.");

            SERVER_IP = ip;
            SERVER_TCP_PORT = Integer.parseInt(portTCP);
            SERVER_UDP_PORT = Integer.parseInt(portUDP);
        }catch (Exception e){
            e.printStackTrace();
        }
    }

    private static void serverConnection(){
        System.out.println(">>> Tentativo di connessione con il Server...");
        try {
            selector = Selector.open(); // apro un selettore
            SocketChannel socketChannel = SocketChannel.open(); // apro un canale
            socketChannel.configureBlocking(false); // Fondamentale per il non-blocking
            // Inizia la connessione
            socketChannel.connect(new InetSocketAddress(SERVER_IP, SERVER_TCP_PORT)); // invio SYN al Server MA SENZA BLOCCARMI (perche lo sto facendo non-bloccante). Quindi vado alla prossima istruzione senza aspettare l'ok dal server --> comportamento asincorno
            // Registro l'interesse per la connessione completata e la lettura
            socketChannel.register(selector, SelectionKey.OP_CONNECT); // registro il canale sul selettore che mi notificherà se avverrà una connect

            // Avvio il PRODUTTORE (Thread Input)
            // Gli passiamo il riferimento alla coda e al selector (per svegliarlo)
            consoleProducerInstance = new ConsoleProducer(commandQueue, selector);
            Thread inputThread = new Thread(consoleProducerInstance);
            // lo rendo DAEMON
            // dice alla JVM: "Se il programma deve chiudersi, uccidi questo thread brutalmente, non aspettarlo"
            inputThread.setDaemon(true);
            inputThread.start(); // ricorda differenza tra submit e start --> vedi CHAT

            ByteBuffer buffer = ByteBuffer.allocate(1024); // Per l'intero

            while (true) {
                try{
                    selector.select(); // Si sveglia quando la connessione è pronta o arrivano dati sul canale che abbiamo registrato
                } catch (IOException e) {
                    // Se selector chiuso (shutdown), esco
                    break;
                }

                if (!selector.isOpen()) break;

                // ----- CONSUMATORE -----
                if (isConnected) { // Però solo se la connessione TPC è gia stata stabilita
                    SelectionKey key = socketChannel.keyFor(selector); // Recupero la chiave corrente (se connesso)

                    // ----- CONSUMATORE (Gestione Coda) -----
                    // 1. Deve essere connesso
                    // 2. NON deve essere già in scrittura (altrimenti sovrascrivo il buffer!)
                    // 3. La coda non deve essere vuota
                    if (key != null && (key.interestOps() & SelectionKey.OP_WRITE) == 0 && !commandQueue.isEmpty()) { // E solo se ci sono comandi da leggere
                        String cmd = commandQueue.poll(); // Estrae la testa senza bloccarsi --> restituisce null se la coda è vuota
                        gestisciCmd(cmd, buffer, key); // GESTISCO IL COMANDO ARRIVATO DAL CLIENT
                    }
                }

                // anche se sto gestendo un solo canale devo fare comunque questi due passi
                Set<SelectionKey> keys = selector.selectedKeys();
                Iterator<SelectionKey> it = keys.iterator();

                while (it.hasNext()) { // finché ci sono chiavi da iterare
                    SelectionKey key = it.next();
                    it.remove(); // Pulizia solita

                    if (key.isConnectable()) { // significa che si è verificato un OP_CONNECT --> il server mi ha risposto al SYN con SYN+ACK
                        // Dobbiamo confermare la fine della connessione
                        if (socketChannel.finishConnect()) { // finishConnect() --> ritorna true se la connessione è completata, false altrimenti
                            System.out.println(">>> Connesso al Server TCP!");
                            isConnected = true;
                            startUDP();
                            key.interestOps(SelectionKey.OP_READ);
                        }
                    } else if(key.isWritable()) {
                        SocketChannel channel = (SocketChannel) key.channel(); // prendo la socket relativa al canale pronto (proprio come fatto prima) catsandola stavolta come connection socket (Socket"Channel" class) perche stavolta sono gia connesso e devo solo interagire
                        ByteBuffer output = (ByteBuffer) key.attachment();

                        if (output != null && output.hasRemaining())
                            channel.write(output);

                        if (!output.hasRemaining()) {
                            // Finito di scrivere, torno in ascolto (OP_READ)
                            key.interestOps(SelectionKey.OP_READ);
                            key.attach(null);
                        }
                    }else if (key.isReadable()) { // sono arrivati dei byte dal Sever sul canale
                        SocketChannel server = (SocketChannel) key.channel(); // prendo la socket relativa al canale pronto (proprio come fatto prima) catsandola stavolta come connection socket (Socket"Channel" class) perche stavolta sono gia connesso e devo solo interagire
                        buffer.clear();
                        int bytesRead = server.read(buffer);

                        if (bytesRead == -1) {
                            // ----- DISCONESSIONE DEL SERVER -----
                            System.out.println("Server disconnesso.");
                            key.cancel();
                            shutdownClient(); // graceful
                            return;
                        }

                        if (bytesRead > 0) {
                            buffer.flip(); // Passiamo alla modalità lettura del buffer
                            // ACCUMULO --> converto i byte letti in stringa e li accodo
                            String chunk = new String(buffer.array(), 0, bytesRead, UTF_8);
                            incomingBuffer.append(chunk);

                            // Cerco messaggi terminati da '\n'
                            int terminatoreIndex;
                            while ((terminatoreIndex = incomingBuffer.indexOf("\n")) != -1) {
                                String jsonMessage = incomingBuffer.substring(0, terminatoreIndex); // Estraggo il messaggio pulito (senza il \n)
                                incomingBuffer.delete(0, terminatoreIndex + 1); // Rimuovo il messaggio processato dal buffer

                                mostraRispostaFormattata(jsonMessage);
                            }
                        }
                    }
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static void mostraRispostaFormattata(String jsonMsg) {
        try {
            JsonObject root = JsonParser.parseString(jsonMsg).getAsJsonObject();

            // ----- GESTIONE STATO LOGGED (Nuova Logica) -----
            if (root.has("responseCode")) {
                int code = root.get("responseCode").getAsInt();

                // 1. GESTIONE SUCCESSO (200)
                if (code == 200) {
                    // Cerco di capire che operazione è andata a buon fine guardando il messaggio
                    if (root.has("message")) {
                        String msg = root.get("message").isJsonPrimitive() ? root.get("message").getAsString() : "";

                        if (msg.contains("Login effettuato")) {
                            isLogged = true;
                        } else if (msg.contains("Logout effettuato")) {
                            isLogged = false;
                            handleLogoutClientSide(); // spengo UDP qui per sicurezza
                        }
                    }
                }

                // 2. GESTIONE SESSIONE SCADUTA / SERVER RIAVVIATO (401)
                // Se il server mi dice "Non sei loggato" (401), io forzo il mio stato a false.
                // --> questo è fondamentale per la consistenza se il server crasha.
                else if (code == 401) {
                    if (isLogged) {
                        System.out.println(">>> [CLIENT] Sessione scaduta o non valida. Effettua nuovamente il login.");
                        isLogged = false;
                        handleLogoutClientSide();
                    }
                }
            }

            // 1. Controllo Errori
            if (root.has("responseCode")) {
                int code = root.get("responseCode").getAsInt();
                if (code != 200) {
                    String errorMsg = "Errore sconosciuto";

                    // Logica di estrazione pulita del messaggio
                    if (root.has("message")) {
                        JsonElement msgElem = root.get("message");
                        if (msgElem.isJsonPrimitive()) {
                            String rawMsg = msgElem.getAsString();
                            // provo a parsare la stringa come json (per togliere {"error":...})
                            try {
                                JsonObject innerObj = JsonParser.parseString(rawMsg).getAsJsonObject();
                                if (innerObj.has("error")) {
                                    errorMsg = innerObj.get("error").getAsString();
                                } else {
                                    errorMsg = rawMsg; // non ha campo error, uso la stringa intera
                                }
                            } catch (Exception e) {
                                errorMsg = rawMsg; // non è JSON, uso la stringa così com'è
                            }
                        } else if (msgElem.isJsonObject()) {
                            JsonObject msgObj = msgElem.getAsJsonObject();
                            if (msgObj.has("error")) errorMsg = msgObj.get("error").getAsString();
                            else errorMsg = msgObj.toString();
                        }
                    } else if (root.has("error")) {
                        errorMsg = root.get("error").getAsString();
                    }

                    System.out.println("!!! ERRORE [" + code + "]: " + errorMsg);
                    return;
                }
            }

            JsonElement msgElem = root.get("message");
            JsonObject gameInfo = null;

            // CASO 1: message è una stringa semplice
            if (msgElem != null && msgElem.isJsonPrimitive()) {
                String msgStr = msgElem.getAsString();
                try {
                    gameInfo = JsonParser.parseString(msgStr).getAsJsonObject();
                } catch (Exception e) {
                    System.out.println(">>> " + msgStr);
                    return;
                }
            } else if (msgElem != null && msgElem.isJsonObject()) {
                gameInfo = msgElem.getAsJsonObject();
            } else {
                gameInfo = root;
            }

            if (gameInfo == null) return;

            // CASO 2: Routing in base ai campi
            if (gameInfo.has("leaderboard")) {
                stampaLeaderboard(gameInfo);
            } else if (gameInfo.has("mistakeHistogram") || gameInfo.has("puzzlesCompleted")) {
                stampaStatistichePersonali(gameInfo);
            } else if (gameInfo.has("giocatoriVittoria") && !gameInfo.has("punteggioMedio")) {
                stampaStatistichePartita(gameInfo);
            } else if (gameInfo.has("punteggioMedio")) {
                stampaStatistichePartitaTerminata(gameInfo);
            } else if (gameInfo.has("paroleRimaste") || root.has("parole") || (root.has("state") && root.get("state").getAsString().equals("attiva"))) {
                stampaInfoPartita(gameInfo);
            } else if (gameInfo.has("soluzioni")) {
                stampaInfoPartitaTerminata(gameInfo);
            } else if (gameInfo.has("message")) {
                System.out.println(">>> " + gameInfo.get("message").getAsString());
            } else {
                if (!root.has("responseCode") && !jsonMsg.contains("200"))
                    System.out.println(">>> [RAW]: " + jsonMsg);
            }

        } catch (JsonSyntaxException e) {
            System.out.println(">>> Messaggio dal server (non JSON): " + jsonMsg);
        }
    }

    private static void stampaLeaderboard(JsonObject root) {
        System.out.println("\n============== CLASSIFICA ==============");

        // Stampo la lista (Top K o Totale)
        JsonArray list = root.getAsJsonArray("leaderboard");
        if (list.size() == 0) {
            System.out.println(" Nessun giocatore in classifica.");
        } else {
            System.out.println(String.format(" %-5s | %-15s | %s", "RANK", "USERNAME", "SCORE"));
            System.out.println(" -------------------------------------");
            for (JsonElement e : list) {
                JsonObject p = e.getAsJsonObject();
                System.out.println(String.format(" %-5d | %-15s | %d",
                        p.get("rank").getAsInt(),
                        p.get("username").getAsString(),
                        p.get("score").getAsInt()));
            }
        }

        // Stampo info utente specifico (se richiesto)
        if (root.has("requestedUser")) {
            JsonObject user = root.getAsJsonObject("requestedUser");
            System.out.println("\n --- Focus Utente Richiesto ---");
            System.out.println(" Username : " + user.get("username").getAsString());
            System.out.println(" Posizione: " + user.get("rank").getAsInt());
            System.out.println(" Punteggio: " + user.get("score").getAsInt());
        } else if (root.has("message")) {
            System.out.println("\n [INFO]: " + root.get("message").getAsString());
        }

        System.out.println("========================================\n");
    }

    private static void stampaStatistichePersonali(JsonObject root) {
        System.out.println("\n============== STATISTICHE PERSONALI ==============");

        int played = root.has("puzzlesCompleted") ? root.get("puzzlesCompleted").getAsInt() : 0;
        double winRate = root.has("winRatePercentage") ? root.get("winRatePercentage").getAsDouble() : 0.0;
        double lossRate = root.has("lossRatePercentage") ? root.get("lossRatePercentage").getAsDouble() : 0.0;
        int currStreak = root.has("currentStreak") ? root.get("currentStreak").getAsInt() : 0;
        int maxStreak = root.has("maxStreak") ? root.get("maxStreak").getAsInt() : 0;
        int perfect = root.has("perfectPuzzles") ? root.get("perfectPuzzles").getAsInt() : 0;

        System.out.printf(" %-17s: %-5d | %-16s: %-6.1f%%%n", "Partite Giocate", played, "Win Rate", winRate);
        System.out.printf(" %-17s: %-5d | %-16s: %-6.1f%%%n", "Perfect Puzzles", perfect, "Loss Rate", lossRate);
        System.out.printf(" %-17s: %-5d | %-16s: %-6d%n", "Streak Corrente", currStreak, "Max Streak", maxStreak);

        System.out.println("---------------------------------------------------");

        if (root.has("mistakeHistogram")) {
            System.out.println(" DISTRIBUZIONE PARTITE:");
            JsonArray histo = root.getAsJsonArray("mistakeHistogram");

            // L'array ha 6 elementi: [Win0, Win1, Win2, Win3, Lost4, Timeout]
            String[] labels = {
                    "0 Errori (Vinta)",
                    "1 Errore (Vinta)",
                    "2 Errori (Vinta)",
                    "3 Errori (Vinta)",
                    "4 Errori (Persa)",
                    "Timeout (N.F.)  "
            };

            for (int i = 0; i < histo.size(); i++) {
                int count = histo.get(i).getAsInt();
                String label = (i < labels.length) ? labels[i] : "Altro";
                System.out.printf(" %-16s | %s (%d)%n", label, generaBarra(count), count);
            }
        }
        System.out.println("===================================================\n");
    }

    public static void stampaInfoPartitaTerminata(JsonObject root) {
        System.out.println("\n==================== INFO PARTITA TERMINATA ====================");

        if (root.has("gameId")) System.out.println(" ID Partita : " + root.get("gameId").getAsInt());

        if (root.has("numeroProposteCorrette")) {
            System.out.println(" Numero proposte corrette : " + root.get("numeroProposteCorrette").getAsInt());
        }

        if (root.has("numeroErroriCommessi")) {
            System.out.println(" Numero errori commessi : " + root.get("numeroErroriCommessi").getAsInt());
        }

        if (root.has("punteggioOttenuto")) {
            System.out.println(" Punteggio ottenuto : " + root.get("punteggioOttenuto").getAsInt());
        }

        // Soluzioni dei raggruppamenti
        if (root.has("soluzioni")) {
            JsonArray soluzioni = root.getAsJsonArray("soluzioni");

            System.out.println("\n[SOLUZIONI DELLA PARTITA]");
            for (JsonElement elem : soluzioni) {
                JsonObject gruppo = elem.getAsJsonObject();

                String categoria = gruppo.get("categoria").getAsString();
                JsonArray parole = gruppo.getAsJsonArray("parole");

                System.out.println("Categoria: " + categoria);

                for (JsonElement p : parole) {
                    System.out.println("\t- " + p.getAsString());
                }
            }
        }
        System.out.println("======================================================\n");
    }

    private static void stampaStatistichePartita(JsonObject root) {
        System.out.println("\n==================== STATISTICHE PARTITA ====================");

        if (root.has("gameId")) System.out.println(" ID Partita : " + root.get("gameId").getAsInt());

        if (root.has("state")) {
            System.out.println(" Stato : " + root.get("state").getAsString());
        }

        if (root.has("tempoRimanente")) {
            System.out.println(" Tempo Rimanente : " + root.get("tempoRimanente").getAsString() + " min");
        }

        if (root.has("giocatoriAttivi")) {
            System.out.println(" Giocatori Attivi : " + root.get("giocatoriAttivi").getAsInt());
        }
        if (root.has("giocatoriConclusi")) {
            System.out.println(" Giocatori Conclusi : " + root.get("giocatoriConclusi").getAsInt());
        }
        if (root.has("giocatoriVittoria")) {
            System.out.println(" Giocatori Vincitori : " + root.get("giocatoriVittoria").getAsInt());
        }

        System.out.println("======================================================\n");
    }

    private static void stampaStatistichePartitaTerminata(JsonObject root) {
        System.out.println("\n==================== STATISTICHE PARTITA TERMINATA ====================");

        if (root.has("gameId")) System.out.println(" ID Partita : " + root.get("gameId").getAsInt());

        if (root.has("state")) {
            System.out.println(" Stato : " + root.get("state").getAsString());
        }

        if (root.has("partecipantiTotali")) {
            System.out.println(" Partecipanti totali : " + root.get("partecipantiTotali").getAsInt());
        }

        if (root.has("giocatoriConclusi")) {
            System.out.println(" Giocatori Conclusi : " + root.get("giocatoriConclusi").getAsInt());
        }
        if (root.has("giocatoriVittoria")) {
            System.out.println(" Giocatori Vincitori : " + root.get("giocatoriVittoria").getAsInt());
        }

        if (root.has("punteggioMedio")) {
            System.out.println(" Punteggio medio dei partecipanti : " + root.get("punteggioMedio").getAsInt());
        }

        System.out.println("======================================================\n");
    }

    // Helper per creare una barra grafica (es: "*****")
    private static String generaBarra(int n) {
        if (n <= 0) return "";
        StringBuilder sb = new StringBuilder();
        // Disegna un * per ogni unità (fino a un max di ad esempio 20 per non rompere la riga)
        int limit = Math.min(n, 20);
        for (int i = 0; i < limit; i++) {
            sb.append(" *");
        }
        if (n > 20) sb.append(" +"); // Indica che ce ne sono di più
        return sb.toString();
    }

    private static void stampaGrigliaParole(JsonArray wordsArray) {
        if (wordsArray == null || wordsArray.size() == 0) {
            System.out.println("(Nessuna parola da mostrare)");
            return;
        }

        System.out.println("----------------------------------------------------------------");
        for (int i = 0; i < wordsArray.size(); i++) {
            // Reminder lab II: %-18s significa: stampa una stringa occupando 18 spazi, allineata a sinistra
            String parola = wordsArray.get(i).getAsString();
            System.out.printf("%-18s", parola);

            // Ogni 4 parole, va a capo
            if ((i + 1) % 4 == 0) {
                System.out.println();
                System.out.println(); // Una riga vuota extra per spaziare meglio verticalmente
            }
        }
        // Se l'ultima riga non era completa, va a capo per pulizia
        if (wordsArray.size() % 4 != 0) System.out.println();
        System.out.println("----------------------------------------------------------------\n");
    }

    private static void stampaInfoPartita(JsonObject root) {
        System.out.println("\n==================== INFO PARTITA ====================");

        if (root.has("gameId")) System.out.println(" ID Partita      : " + root.get("gameId").getAsInt());

        // Tempo Rimanente (può arrivare come stringa formattata o numero)
        if (root.has("tempoRimanente")) {
            System.out.println(" Tempo Rimanente : " + root.get("tempoRimanente").getAsString() + " min");
        }

        if (root.has("punteggioCorrente")) {
            System.out.println(" Punteggio       : " + root.get("punteggioCorrente").getAsInt());
        }
        if (root.has("erroriCommessi")) {
            System.out.println(" Errori          : " + root.get("erroriCommessi").getAsInt() + "/4");
        }

        // Gruppi Indovinati
        if (root.has("gruppiIndovinati")) {
            JsonArray gruppi = root.getAsJsonArray("gruppiIndovinati");
            if (gruppi.size() > 0) {
                System.out.println("\n [CATEGORIE INDOVINATE]:");
                for (JsonElement g : gruppi) {
                    System.out.println(" * " + g.getAsString());
                }
            }
        }

        // Griglia Parole
        if (root.has("paroleRimaste")) {
            System.out.println("\n [PAROLE RIMASTE]:");
            stampaGrigliaParole(root.getAsJsonArray("paroleRimaste"));
        } else if (root.has("parole")) {
            System.out.println("\n [PAROLE]:");
            stampaGrigliaParole(root.getAsJsonArray("words"));
        }

        System.out.println("======================================================\n");
    }

    private static void startUDP() {
        // Avvio il client UDP
        if (udpThread != null && udpThread.isAlive()) return; // Già attivo
        udpListenerInstance = new ClientUDP(SERVER_IP, SERVER_UDP_PORT);
        CLIENT_UDP_PORT = udpListenerInstance.getLocalPort(); // Recupero la porta UDP assegnata al Client --> append al messaggio verso il Server
        System.out.println(">>> Client UDP attivo sulla porta: " + CLIENT_UDP_PORT);
        udpThread = new Thread(udpListenerInstance); // creo il threa e gli passo il Runnable
        udpThread.start(); // lo avvio
    }

    private static void gestisciCmd(String cmd, ByteBuffer buffer, SelectionKey key) {
        String jsonToSend = null;
        if (cmd != null) {

            // ----- COMANDI PRE-LOGIN (Login, Register, Help) -----

            if (cmd.startsWith("login")) {
                if (isLogged) {
                    System.out.println(">>> [CLIENT] Sei già loggato! Fai logout prima.");
                    return; // NON INVIO NULLA AL SERVER
                }
                String[] parts = cmd.split(" ");
                if (parts.length == 3) {
                    if (CLIENT_UDP_PORT == -1 || udpThread == null || !udpThread.isAlive()) {
                        startUDP();
                    }
                    jsonToSend = prepareJsonLogin(parts);
                }else{
                    System.out.println(">>> Formato Login errato. Usa: login username password");
                }
            }else if (cmd.startsWith("register")) {
                if (isLogged) {
                    System.out.println(">>> [CLIENT] Sei già loggato. Non puoi registrarti ora.");
                    return;
                }
                String[] parts = cmd.split(" ");
                if (parts.length == 3) {
                    jsonToSend = prepareJsonRegister(parts);
                }else{
                    System.out.println(">>> Formato Register errato. Usa: register username password");
                }
            }else if(cmd.startsWith("updateCredential")) {
                String[] parts = cmd.split(" ");
                if (parts.length == 5) jsonToSend = prepareJsonUpdateCredential(parts);
                else System.out.println(">>> Formato errato.");
            }else if(cmd.startsWith("help")) {
                // Help è sempre permesso
                jsonToSend = prepareJsonHelp(null);

            }
            // ----- COMANDI POST-LOGIN (Richiedono isLogged == true) -----
            else {
                // Se provo a fare qualsiasi altra cosa (logout, play, stats) ma non sono loggato:
                if (!isLogged) {
                    System.out.println(">>> [CLIENT] Devi effettuare il LOGIN prima di usare questo comando!");
                    return; // BLOCCO TUTTO QUI
                }

                // Se passo il controllo, procedo con la logica normale
                if (cmd.equals("logout")) {
                    JsonObject req = new JsonObject();
                    req.addProperty("operation", "logout");
                    jsonToSend = req.toString();
                    // Nota: handleLogoutClientSide lo chiamo SOLO quando il server mi risponde 200 OK
                    // oppure posso chiamarlo qui se voglio essere ottimista, ma meglio aspettare la conferma.
                }else if(cmd.startsWith("submitProposal")) {
                    String[] parts = cmd.split(" ");
                    if (parts.length == 5) jsonToSend = prepareJsonProposal(parts);
                    else System.out.println(">>> Formato errato.");
                }else if(cmd.startsWith("requestGameInfo")) {
                    String[] parts = cmd.split(" ");
                    if (parts.length == 2) jsonToSend = prepareJsonGameInfo(parts);
                    else System.out.println(">>> Formato errato.");
                }else if(cmd.startsWith("requestGameStats")) {
                    String[] parts = cmd.split(" ");
                    if (parts.length == 2) jsonToSend = prepareJsonGameStats(parts);
                    else System.out.println(">>> Formato errato.");
                }else if(cmd.startsWith("requestLeaderboard")) {
                    String[] parts = cmd.split(" ");
                    if (parts.length == 3) jsonToSend = prepareJsonLeaderboard(parts);
                    else System.out.println(">>> Formato errato.");
                }else if(cmd.startsWith("requestPlayerStats")) {
                    jsonToSend = prepareJsonPlayerStats(null);
                }else{
                    System.out.println(">>> Comando sconosciuto client-side: " + cmd);
                }
            }

            // Invio effettivo (invariato)
            if (jsonToSend != null) {
                String jsonWithTerminator = jsonToSend + "\n";
                buffer.clear();
                buffer.put(jsonWithTerminator.getBytes(UTF_8));
                buffer.flip();
                key.interestOps(SelectionKey.OP_WRITE);
                key.attach(buffer);
            }
        }
    }

    private static String prepareJsonLogin(String[] cmd) {
        JsonObject req = new JsonObject();
        req.addProperty("operation", "login");
        req.addProperty("username", cmd[1]);
        req.addProperty("psw", cmd[2]);
        req.addProperty("udpPort", CLIENT_UDP_PORT); // aggiunta mia rispetto alla richiesta del progetto

        return req.toString();
    }

    private static String prepareJsonRegister(String[] cmd) {
        JsonObject req = new JsonObject();
        req.addProperty("operation", "register");
        req.addProperty("username", cmd[1]);
        req.addProperty("psw", cmd[2]);

        return req.toString();
    }

    private static String prepareJsonUpdateCredential(String[] cmd) {
        JsonObject req = new JsonObject();
        req.addProperty("operation", "updateCredential");
        req.addProperty("oldUsername", cmd[1]);
        req.addProperty("newUsername", cmd[2]);
        req.addProperty("oldPsw", cmd[3]);
        req.addProperty("newPsw", cmd[4]);

        return req.toString();
    }


    private static String prepareJsonProposal(String[] cmd) {
        // Costruisco il JSON manualmente
        JsonObject req = new JsonObject();
        req.addProperty("operation", "submitProposal");

        JsonArray wordsArr = new JsonArray(); // creo l'array di parole
        wordsArr.add(cmd[1]);
        wordsArr.add(cmd[2]);
        wordsArr.add(cmd[3]);
        wordsArr.add(cmd[4]);
        req.add("words", wordsArr); // Aggiungo l'array all'oggetto

        return req.toString();
    }

    private static String prepareJsonGameInfo(String[] cmd) {
        JsonObject req = new JsonObject();
        req.addProperty("operation", "requestGameInfo");
        req.addProperty("gameId", cmd[1]);

        return req.toString();
    }

    private static String prepareJsonGameStats(String[] cmd) {
        JsonObject req = new JsonObject();
        req.addProperty("operation", "requestGameStats");
        req.addProperty("gameId", cmd[1]);

        return req.toString();
    }

    private static String prepareJsonLeaderboard(String[] cmd) {
        // Sintassi attesa: requestLeaderboard [username|-] [limit|-]
        // Esempi:
        // requestLeaderboard - -       (Tutti)
        // requestLeaderboard - 10      (Top 10)
        // requestLeaderboard andrea -  (Tutti + Andrea)
        // requestLeaderboard andrea 5  (Top 5 + Andrea)

        JsonObject req = new JsonObject();
        req.addProperty("operation", "requestLeaderboard");

        // cmd[0]=requestLeaderboard, cmd[1]=username/-, cmd[2]=limit/-

        // Gestione Username
        String usernameParam = cmd[1];
        if (!usernameParam.equals("-")) {
            req.addProperty("username", usernameParam);
        }

        // Gestione Limit
        String limitParam = cmd[2];
        if (!limitParam.equals("-")) {
            try {
                int k = Integer.parseInt(limitParam);
                req.addProperty("limit", k);
            } catch (NumberFormatException e) {
                System.out.println(">>> Errore: Il limite deve essere un numero intero.");
                return null; // Ritorna null così gestisciCmd non invia nulla
            }
        }

        return req.toString();
    }

    private static String prepareJsonPlayerStats(String[] cmd) {
        JsonObject req = new JsonObject();
        req.addProperty("operation", "requestPlayerStats");

        return req.toString();
    }
    private static String prepareJsonHelp(String[] cmd) {
        JsonObject req = new JsonObject();
        req.addProperty("operation", "help");

        return req.toString();
    }

    private static void handleLogoutClientSide() {
        System.out.println("[Client] Logout richiesto: disattivo ascolto UDP...");
        if (udpListenerInstance != null) {
            udpListenerInstance.stop(); // metodo in ClientUDP
        }

        try {
            if (udpThread != null) udpThread.interrupt();
        }catch (Exception e) {}

        // Resetto le variabili per permettere un futuro login
        udpListenerInstance = null;
        udpThread = null;
        CLIENT_UDP_PORT = -1;
        // N.B.: non chiudo TCP!
    }

    // Chiusura graceful
    private static void shutdownClient() {
        System.out.println(">>> Chiusura applicazione in corso...");
        isConnected = false;

        // Fermo Console (sblocca System.in)
        //if (consoleProducerInstance != null) consoleProducerInstance.stop();

        // Chiudo selettore
        try { if (selector != null) selector.close(); } catch (IOException e) {}

        // Fermo UDP
        if (udpListenerInstance != null) udpListenerInstance.stop();

        // Force exit per sicurezza su thread appesi
        System.exit(0);
    }
}
