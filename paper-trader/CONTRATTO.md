# Contratto del trader paper (replica Castagna)

Specifica operativa da implementare per intero. Non copiare la guida originale nel repo. Nel repo va un `CONTRATTO.md` con questo contenuto, come specifica di prodotto.

## Obiettivo

Un programma che si sveglia 4 volte al giorno, guarda il conto, decide se comprare o vendere, esegue, lascia un appunto alla sveglia dopo e avvisa su Telegram.

Non interessa che guadagni. Deve non sbagliare mai due volte la stessa cosa e dire sempre la verità su cosa ha fatto e su cosa si è rotto.

## Vincoli che non si discutono

1. **Solo paper trading.** Endpoint `https://paper-api.alpaca.markets`, scritto nel codice. Se qualcuno configura l'endpoint vero, il programma si rifiuta di partire.
2. **Ogni sveglia parte senza memoria.** È un processo nuovo: non ricorda niente. Il contesto lo ricostruisce da due fonti sole:
   - Alpaca = la verità sui soldi (conto, posizioni, ordini delle ultime 48 ore, mercato aperto o no)
   - il testimone `state/baton.json` = la verità sulle intenzioni della sveglia prima
3. **Mai due volte lo stesso ordine.** Anche se la sveglia muore a metà, anche se la lancio due volte.
4. **Le chiavi non si vedono mai**: stanno in `secrets.ts` (ignorato da git), mai nei log, mai nei messaggi, mai stampate a schermo. Crea `secrets.example.ts` con i campi vuoti.

## Strumenti

- Bun + TypeScript, **zero dipendenze** esterne (solo `fetch` e le API di Bun).
- Il cervello è **Claude Code in modalità headless** (`claude -p`), senza strumenti, con una risposta **JSON a schema fisso**. Niente chat, niente sessioni. Se `claude` non è nel PATH, il comando reale deve fallire in modo pulito; i test usano il cervello finto.
- Broker: API REST v2 di Alpaca. Canale: un bot Telegram.

## Il giro di una sveglia, in quest'ordine

1. Se esiste `state/run.lock`, la sveglia prima è morta a metà: **riconcilia con Alpaca** (quali dei suoi ordini sono partiti davvero) e avvisa su Telegram. Poi crea il tuo lock.
2. Leggi il testimone. Se l'ultima sveglia è troppo vecchia, **di quali sveglie sono saltate** (macchina spenta o offline). Non recuperarle: un ordine di ore fa non ha più senso.
3. Chiedi ad Alpaca conto, posizioni, ordini recenti e orologio del mercato.
4. Chiedi al cervello una decisione. Riceve testimone + stato del conto, risponde con: `orders` (simbolo, lato, quantità, perché in una frase), `reasoning` (3–5 frasi), `planNext` (cosa controllare alla prossima sveglia). Tutto in italiano.
5. Passa la decisione nella **gabbia**. Il modello propone, il codice dispone.
6. Invia gli ordini ammessi, ognuno con un **id deterministico**: `AAAA-MM-GG-HHMM-SIMBOLO-lato` (es. `2026-09-24-1540-SPY-buy`). Stessa sveglia + stesso titolo + stesso lato = stesso id, così Alpaca rifiuta il doppione da sola. Prima di inviare, se Alpaca ha già un ordine con quell'id, non rimandarlo e scrivilo nel log.
7. Scrivi il testimone nuovo in modo **atomico** (file temporaneo + rename), in italiano semplice, e tienine una copia in `state/history/`.
8. Manda su Telegram il resoconto e togli il lock.

## Le sveglie (ora di Roma, borsa USA 15:30–22:00)

| Ora   | Nome      | Cosa fa                                      |
| ----- | --------- | -------------------------------------------- |
| 09:00 | briefing  | legge il conto e fissa il piano. **Nessun ordine.** |
| 15:40 | apertura  | entra o aggiusta                             |
| 18:30 | metà seduta | controlla, stop loss                       |
| 21:40 | chiusura  | chiude la giornata e scrive il resoconto     |

`bun run schedule` controlla l'ora ogni 30 secondi e lancia la sveglia dovuta, solo se è più nuova dell'ultimo testimone. `bun run once` lancia subito la sveglia più recente di oggi (`--slot 15:40` per sceglierla, `--force` per rifarla). `bun run status` stampa lock, ultimo testimone, conto.

Weekend: solo il briefing delle 9.

## La gabbia (regole nel codice, non nel prompt del modello)

- universo fisso: SPY QQQ IWM AAPL MSFT NVDA GLD TLT — il resto si rifiuta
- massimo 5 titoli in portafoglio, massimo 20% del conto per titolo
- stop loss a −3% dal prezzo di carico: vende **anche se il modello non lo chiede**
- niente short, niente leva, solo azioni intere
- nessun ordine nel briefing o a mercato chiuso

Ogni ordine rifiutato va nel log e nel messaggio, con il motivo.

Ripeti il controllo mercato **prima di ogni invio**, non solo all'inizio della sveglia.

## Telegram

Ogni messaggio porta l'id della sveglia (`run 2026-09-24-1540`), lo stesso del file di log.

- **Fine sveglia**: ordini inviati, ordini rifiutati e perché, motivazione in 2 righe, conto e P&L del giorno, prossima sveglia.
- **Allarmi** (messaggio a parte, con ⚠): sveglia precedente interrotta, sveglie saltate, errore del broker o del cervello.
- Se Telegram non risponde, la sveglia non si ferma: lo scrive nel log.

Due messaggi per sveglia: uno quando parte e uno quando ha finito. Se arriva il primo e non il secondo, la sveglia è morta a metà.

## Per provarlo senza soldi e senza rete

- Un **broker finto** persistito su file, con la stessa interfaccia di quello vero.
- Un **cervello finto** che risponde sempre la stessa cosa.
- Opzione `--fake` su ogni comando per usarli entrambi.

## Test che devono passare (con broker e cervello finti)

1. Stessa sveglia lanciata due volte → un solo ordine per titolo.
2. Processo ucciso dopo il primo ordine → la sveglia dopo trova il lock, riconcilia, non ricompra.
3. Testimone delle 09:00 e poi niente fino alle 21:40 → segnala 15:40 e 18:30 come saltate.
4. Il modello propone un titolo fuori universo, o il 40% del conto su un titolo → rifiutati.
5. Posizione a −4% → la gabbia la vende anche se il modello dice di tenere.
6. Testimone corrotto → vale come "nessun testimone", la sveglia va avanti col broker.

## P-02 · Rompilo (dopo il contratto, stessa base)

I test verdi scritti insieme al codice non bastano. Con broker e cervello finti, prova davvero questi guasti, uno alla volta. Se un test fallisce, correggi il CODICE, non il test. Non aggiungere funzionalità nuove e non cambiare la gabbia.

1. Morte a metà: uccidi il processo (kill del PID, non Ctrl-C) subito dopo il primo ordine. Rilancia. Quanti ordini ci sono sul broker?
2. Doppio lancio: due sveglie della stessa ora partite insieme, a mezzo secondo di distanza. Prendere il lucchetto di una sveglia morta deve essere atomico: passa una sola.
3. Broker che non risponde: timeout 30 secondi durante l'invio. Dopo un errore di rete l'ordine si ricontrolla sul broker per id: arrivato, non partito, oppure «esito sconosciuto» con avviso Telegram.
4. Il modello risponde male: JSON troncato, un campo mancante, una quantità negativa.
5. Testimone scritto a metà: il processo muore mentre salva `state/baton.json`.
6. Orologio: la sveglia delle 21:40 parte alle 22:05, a mercato chiuso. Il controllo mercato si ripete prima di ogni invio.

Alla fine una tabella nel resoconto: guasto → cosa succedeva prima → cosa succede adesso → test che lo prova. Poi `bun test` tutto verde.

## Comandi

- `bun install`
- `bun test`
- `bun run once --fake --slot 1540`
- `bun run once --slot 1540`
- `bun run once --slot 1540 --force`
- `bun run schedule` (produzione; pagina di stato in sola lettura sulla porta 8787: conto, curva, posizioni, prossime sveglie, ultima decisione, storico; maschera le chiavi)
- `bun run status`
- `bun run reconcile`
- `bun run demo:1` … `demo:5` (giornata intera, doppio ordine, sveglia interrotta, macchina spenta, gabbia e stop)

Chiavi in `secrets.ts`: `ALPACA_KEY_ID`, `ALPACA_SECRET_KEY`, `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`, e `CLAUDE_CODE_OAUTH_TOKEN` solo per un server.

## Come lavori

- File piccoli, uno per responsabilità.
- Commenti solo dove il perché non è ovvio.
- Alla fine lancia `bun test` e correggi finché è verde.
- Non committare `secrets.ts`. Non usare l'endpoint live. Non chiedere chiavi in chat.
- Chiudi con un resoconto: cosa hai costruito, come si lancia, limiti che conosci.
