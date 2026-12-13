# Trader paper

Programma standalone in Bun e TypeScript, senza dipendenze esterne. Si sveglia quattro volte al giorno, legge il conto paper, decide, passa la decisione nella gabbia e lascia un testimone alla sveglia dopo.

La specifica è in `CONTRATTO.md`.

## Avvio

```bash
cd paper-trader
bun install
bun test
bun run once --fake --slot 1540
bun run status --fake
bun run demo:1
```

Senza `--fake` servono `secrets.ts` (copia da `secrets.example.ts`) e `claude` nel PATH. L'endpoint è solo `https://paper-api.alpaca.markets`. Qualsiasi altro endpoint fa rifiutare l'avvio.

```bash
bun run once --slot 1540
bun run once --slot 1540 --force
bun run schedule
bun run reconcile --fake
bun run demo:2
bun run demo:3
bun run demo:4
bun run demo:5
```

`bun run schedule` apre una pagina in sola lettura su http://127.0.0.1:8787.

## Limiti

- Il broker finto usa prezzi di prova, non quotazioni reali.
- Senza chiavi e senza rete si lavora solo con `--fake`.
- Se `claude` non è installato, il comando reale fallisce in modo pulito.
- La pagina di stato ascolta solo su localhost.
- Il programma non opera sul conto live e non inventa prezzi di mercato.
