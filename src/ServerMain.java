

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class ServerMain {

    /*
        ----- PARAMETRI DI CONFIGUAZIONE (letti da file config) -----
    */
    private static int TCP_PORT;
    private static int UDP_PORT;
    private static String PLAYERS_FILE;
    private static String GAMES_FILE;
    private static long DURATA_PARTITA;
    private static long SAVE_PERIOD; // Frequenza di salvataggio

    /*
        ----- RIFERIMENTO ISTANZE SINGLETON -----
    */
    private static DataManager dm;
    private static GameManager gm;

    /*
        ----- THREAD POOL -----
    */
    // Usiamo CachedThreadPool per gestire i client perché il loro numero non è noto a priori
    private static ExecutorService threadPool = Executors.newCachedThreadPool();


    /*
        ----- MAIN -----
    */
    public static void main(String[] args) {
        System.out.println(">>> Avvio Server Connections...");
        loadConfig(); // carico i dati di configurazione
        dm = DataManager.getInstance();
        gm = GameManager.getInstance();
        int gameToSkip = dm.loadInitData(PLAYERS_FILE); // carico i dati per l'avvio effettivo del gioco
        gm.startGameLoop(GAMES_FILE, gameToSkip, DURATA_PARTITA, SAVE_PERIOD, UDP_PORT); // faccio partire il gioco
        serverLoopTCP(); // entro nel cuore dei compiti del server
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    private static void loadConfig() {
        File file = new File("server_config.properties"); // prendo il riferimento al file
        try (FileReader reader = new FileReader(file)) { // ci apro FileReader sopra --> leggo orientato ai caratteri
            Properties prop = new Properties(); // creo un oggetto Properties
            prop.load(reader); // gli passo il file dove andare a prendere le informazioni --> si crea una sorta di HashMap (chiave:valore)

            // N.B.: getProperty restituisce una String, dobbiamo convertirla in int
            String portTCPString = prop.getProperty("tcp_port"); // Lettura della porta TCP
            String portUDPString = prop.getProperty("udp_port"); // Lettura della porta UDP
            if (portTCPString == null) throw new IOException("[ServerMain]: Parametro 'tcp_port' mancante nel file di configurazione.");
            if (portUDPString == null) throw new IOException("[ServerMain]: Parametro 'udp_port' mancante nel file di configurazione.");

            TCP_PORT = Integer.parseInt(portTCPString);
            UDP_PORT = Integer.parseInt(portUDPString);
            PLAYERS_FILE = prop.getProperty("Connections_Players_file"); // carico il nome del file dei dati dei giocatori
            GAMES_FILE = prop.getProperty("Connections_Data_file"); // carico il nome del file dei dati delle partite
            DURATA_PARTITA = Long.parseLong(prop.getProperty("Durata_Partita")); // carico durata della partita
            SAVE_PERIOD = Long.parseLong(prop.getProperty("Timeout_Salvataggio")); // carico il timeout per il salvatggio periodico

            // Controllo opzionale per vedere se abbiamo letto tutto
            if (PLAYERS_FILE == null || GAMES_FILE == null) throw new IOException("Parametri dei file JSON mancanti nella configurazione.");
            if (SAVE_PERIOD > DURATA_PARTITA) throw new IOException("Il periodo di Timeout non puo essere piu grande della durata della partita");

            System.out.println("Configurazione caricata: Porta " + TCP_PORT);
        }catch (Exception e){
            e.printStackTrace();
        }
    }

    private static void serverLoopTCP() {
        ServerSocketChannel serverChannel;
        Selector selector;
        try {
            serverChannel = ServerSocketChannel.open(); // apro un channel
            ServerSocket ss = serverChannel.socket(); // prendo la socket associata al channel
            InetSocketAddress address = new InetSocketAddress(TCP_PORT); // ricavo indirizzo socket IP+PORTA
            ss.bind(address); // pubblico la socket --> rendo pubblico il servizio
            serverChannel.configureBlocking(false); // setto a non bloccante --> necessario per il multiplexing
            selector = Selector.open(); // apro un selettore
            serverChannel.register(selector, SelectionKey.OP_ACCEPT); // registro il canale sul selettore --> attendo che dei client mi mandino il SYN (OP_ACCEPT nell'Interest Set)

            System.out.println(">>> Server attivo su porta: " + TCP_PORT);

            while(true) {
                selector.select(); // mi metto in attesa BLOCCANTE di richieste
                Set<SelectionKey> selectionKeys = selector.selectedKeys(); // creo un Set di chiavi relative ai canali che hanno un operazione pronta tra quelle del proprio interest set
                Iterator<SelectionKey> iterator = selectionKeys.iterator(); // creo un iteratore sopra il set di chivi per poterle scorrere

                while(iterator.hasNext()){
                    SelectionKey key = iterator.next(); // scansiono le chiavi una per una
                    iterator.remove(); // la elimino dall'iterator per non gestire di nuovo una cosa gia gestita

                    try {
                        if (key.isAcceptable()) { // se l'evento nel ready set è OP_ACCEPT
                            ServerSocketChannel server = (ServerSocketChannel) key.channel(); // prendo la socket relativa al channel castandola in una welcome socket (ServerSocket"Channel" class) per usarla lato server per accettare richieste
                            SocketChannel client = server.accept(); // creo una connection Socket (Socket"Channel" class) per gestire la richiesta di un client --> sarebbe bloccante ma non mi blocco perche se sono qua significa che c'è gia un client che mi vuol mandare una richiesta
                            client.configureBlocking(false); // serve per il multiplexing
                            System.out.println("Accepted connection from " + client);

                            // DELEGO LA LOGICA AL THREAD POOL --> passo SocketChannel per poter rispondere
                            ClientHandler clientHandler = new ClientHandler(client);

                            // Registro per la LETTURA
                            SelectionKey clientKey = client.register(selector, SelectionKey.OP_READ); // registro il canale di questo client sul mio selettore in attesa di dati da leggere
                            clientKey.attach(clientHandler); // lo allego alla chiave

                        }else if (key.isReadable()) {
                            // Recuepero l'handler che ho creato prima
                            ClientHandler handler = (ClientHandler) key.attachment();

                            // Disabilito temporaneamente la OP_READ --> per thread-safeness
                            // --> evito che il selector lanci un altro thread mentre questo sta ancora leggendo
                            // alternativa (key.interestOps() & ~SelectionKey.OP_READ) --> mi sembrava meno ferrea
                            key.interestOps(0);

                            // Passo la chiave all'handler --> gli serve per riattivarsi dopo
                            handler.setSelectionKey(key);

                            // Delego al Thread la gestione
                            threadPool.submit(handler);
                        }
                    } catch (Exception e) {
                        // pulizia se qualcosa va storto con un client
                        key.cancel(); // tolgo il canale dal controllo di quel selettore --> tolgo la registrazione --> dico di smettere di monitorarlo
                        try{
                            key.channel().close(); // chiudo il canale (chiudo la porta di comunicazione)
                        }catch (IOException cex) {}
                    }
                }
            }
        } catch (IOException e) {
            System.err.println("Errore Server: " + e.getMessage());
        } finally {
            // Questo blocco viene eseguito se il while si rompe (raro con CTRL+C, ma per sicurezza)
            stopServer();
        }
    }


    /*
        ----- GESTIONE CHIUSURA SERVER -----
    */
    private static void cleanup() {
        System.out.println("\n>>> Chiusura server in corso...");
        dm.saveData(); // salvataggio dati
        // Chiudiamo sia il pool dei client che lo scheduler dei salvataggi --> shutdown graceful
        // Possiamo usare lo stesso metodo perché entrambi estendono ExecutorService
        shutdown(threadPool);
        System.out.println(">>> Dati salvati e risorse liberate.");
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

    public static void stopServer(){
        cleanup(); // salvo i dati e chiudo il pool
        System.exit(0);
    }

}
