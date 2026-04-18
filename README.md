# Connections – Progetto di Reti e Laboratorio III

## Informazioni Generali

Progetto sviluppato nell’ambito del corso di **Reti e Laboratorio III** (A.A. 2025/2026).  
L’applicazione implementa una versione client-server del gioco *Connections*, basato sull’aggregazione di parole appartenenti allo stesso tema.

---

## 1. Introduzione e Scelte Progettuali

Il sistema realizza un gioco multiplayer accessibile tramite rete, progettato secondo un modello **Client-Server centralizzato**. L’obiettivo principale è garantire una gestione efficiente delle connessioni, supportare più utenti contemporaneamente e mantenere coerenza e robustezza nello scambio dei dati.

L’applicazione è sviluppata in **Java** e utilizza:
- API **NIO (Non-blocking I/O)** per la gestione scalabile delle connessioni TCP
- **DatagramSocket (UDP)** per notifiche asincrone

### Protocollo di Comunicazione

La comunicazione tra client e server avviene tramite messaggi JSON, arricchiti con codici di stato ispirati allo standard HTTP. Questo approccio consente una gestione chiara delle risposte e degli errori, migliorando la robustezza del sistema.

### Gestione dei Dati

Per la gestione di file potenzialmente di grandi dimensioni, viene utilizzata una modalità di lettura sequenziale basata sulla Streaming API. Questo permette di limitare l’utilizzo di memoria e garantire la possibilità di ripristinare lo stato dell’applicazione in caso di interruzioni.

### Sicurezza e Ottimizzazione

Il sistema prevede meccanismi di gestione delle sessioni per garantire la sicurezza, come la terminazione delle sessioni attive in caso di modifica delle credenziali.  
Inoltre, il client mantiene uno stato locale per evitare l’invio di richieste non valide, riducendo il traffico di rete e il carico sul server.

---

## 2. Architettura e Schema dei Thread

Il sistema utilizza un’architettura **ibrida** basata su due canali di comunicazione:

- **TCP** per le operazioni principali (autenticazione, comandi, logica di gioco)
- **UDP** per l’invio di notifiche asincrone ai client

### 2.1 Lato Server

Il server è progettato per gestire un numero variabile di client attraverso un modello concorrente efficiente.

Un thread principale gestisce il ciclo del selector, occupandosi di accettare nuove connessioni e monitorare i canali pronti alla lettura. Le richieste complete vengono poi delegate a un pool dinamico di thread, evitando il blocco del flusso principale.

Sono inoltre presenti task schedulati per:
- la gestione del ciclo di vita delle partite
- il salvataggio periodico dello stato dell’applicazione

### 2.2 Lato Client

Il client è strutturato in modo multithread per separare la gestione della rete dall’interazione con l’utente.

Un thread principale si occupa della comunicazione TCP, mentre un thread dedicato gestisce l’input da console. Un ulteriore thread è responsabile dell’ascolto delle notifiche UDP, permettendo la ricezione asincrona degli aggiornamenti.

---

## 3. Strutture Dati Utilizzate

Il sistema utilizza strutture dati thread-safe per garantire prestazioni elevate in ambienti concorrenti.

Lato server, vengono impiegate mappe concorrenti per gestire utenti e sessioni attive, oltre a strutture ottimizzate per scenari con molte letture e poche scritture.

Lato client, vengono utilizzate code thread-safe per la comunicazione tra thread e buffer per la gestione dello stream di rete.

---

## 4. Sincronizzazione e Concorrenza

La correttezza del sistema è garantita attraverso l’uso di meccanismi di sincronizzazione adeguati.

Le operazioni critiche, come l’accesso ai file, sono protette tramite monitor. Le variabili condivise vengono gestite tramite strutture atomiche o dichiarate come `volatile` per garantire la visibilità tra thread.

---

## 5. Manuale Istruzioni

### Compilazione

```bash
javac -cp ./libraries/gson-2.13.2.jar -d bin src/*.java
```

| Crezione dei .jar |
|:-------------------:|
|cd bin && jar xf ../libraries/gson-2.13.2.jar && cd .. jar cfe ServerMain.jar ServerMain -C bin .|
|cd bin && jar xf ../libraries/gson-2.13.2.jar && cd .. jar cfe ClientMain.jar ClientMain -C bin .|

| ESECUZIONE |
|:-------------------:|
|java -cp bin:./libraries/gson-2.13.2.jar ServerMain|
|java -cp bin:./libraries/gson-2.13.2.jar ClientMain|

## Configurazione

Il server e il client leggono automaticamente i parametri dai rispettivi file di configurazione:

* server_config.properties
* client_config.properties

## Comandi Client

Una volta avviato il client, è possibile interagire tramite console utilizzando comandi testuali per registrazione, autenticazione, invio di proposte e consultazione delle statistiche.

- *register <username> <password>*
- *login <username> <password>*
- *logout*
- *submitProposal <parola1> <parola2> <parola3> <parola4>*
- *requestGameInfo [idPartita]*
- *requestGameStats [idPartita*
- *requestPlayerStats*
- *requestLeaderboard <username|-> <limit|->* (Usa - per omettere un parametro)
- *help* (Mostra la lista dei comandi disponibili)

