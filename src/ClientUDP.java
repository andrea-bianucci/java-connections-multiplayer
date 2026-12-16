

import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.Iterator;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

public class ClientUDP implements Runnable {
    /*
        ----- ATTRIBUTI -----
    */
    private String SERVER_IP;
    private int SERVER_PORT;
    private int LOCAL_PORT;
    private DatagramChannel datagramChannel;
    private Selector selector;

    /*
        ----- COSTRUTTORE -----
    */
    public ClientUDP(String ip, int port) {
        this.SERVER_IP = ip;
        this.SERVER_PORT = port;

        // FACCIO IL BIND SUBITO, nel costruttore --> così la porta è disponibile immediatamente
        try {
            this.datagramChannel = DatagramChannel.open();
            this.datagramChannel.configureBlocking(false);
            this.datagramChannel.bind(new InetSocketAddress(0)); // Bind su una porta effimera (0)
            this.LOCAL_PORT = this.datagramChannel.socket().getLocalPort(); // Salvo la porta!
            this.selector = Selector.open();
            this.datagramChannel.register(selector, SelectionKey.OP_READ);
            System.out.println(">>> Client UDP in ascolto su porta locale: " + LOCAL_PORT);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /*
        ----- METODI DELLA CLASSE -----
    */
    @Override
    public void run() {
        try {
            ByteBuffer buffer = ByteBuffer.allocate(8192); // 8KB voglio stare sicuro di riuscire a leggere tutto il messaggio --> ne potrebbero arrivare di lunghi

            while (!Thread.currentThread().isInterrupted()) {
                try {
                    // Si blocca finché non c'è roba da leggere o il thread viene chiuso
                    if (selector.select() == 0) continue;
                } catch (java.nio.channels.ClosedSelectorException e) {
                    // --- FIX: CATTURA L'ECCEZIONE DI CHIUSURA ---
                    // Il selettore è stato chiuso volontariamente (da stop()), esco dal loop pulitamente.
                    break;
                } catch (IOException e) {
                    // Gestisce altri errori IO
                    break;
                }

                // anche se sto gestendo un solo canale devo fare comunque questi due passi
                Set<SelectionKey> keys = selector.selectedKeys();
                Iterator<SelectionKey> it = keys.iterator();

                while (it.hasNext()) { // finché ci sono chiavi da iterare
                    SelectionKey key = it.next();
                    it.remove(); // Pulizia solita

                    if (key.isReadable()) { // sono arrivati dei byte dal Sever sul canale
                        DatagramChannel server = (DatagramChannel) key.channel(); // prendo la socket relativa al canale pronto (proprio come fatto prima) catsandola a DatagramChannel class

                        buffer.clear(); // pulisco il buffer prima di leggere
                        SocketAddress sender = server.receive(buffer); // .receive() restituisce l'indirizzo del mittente, altrimenti null se non c'è nulla (ma qui siamo in isReadable)

                        if (sender != null) {
                            buffer.flip(); // Preparo alla lettura

                            String messaggio = new String(buffer.array(), 0, buffer.limit(), UTF_8); // conversione da Buffer a Stringa

                            // Visualizzazione formattata
                            System.out.println("\n>>> [NOTIFICA UDP]: " + messaggio);
                        }
                    }
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
            stop();
        }
    }

    public void stop() {
        try {
            if (selector != null) selector.close();
            if (datagramChannel != null) datagramChannel.close();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /*
        ----- GETTERS & SETTERS -----
    */
    public int getLocalPort(){
        return LOCAL_PORT;
    }
}
