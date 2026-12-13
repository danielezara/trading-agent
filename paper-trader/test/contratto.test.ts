import { describe, expect, test } from "bun:test";
import { readFileSync, writeFileSync, existsSync } from "node:fs";
import { join } from "node:path";
import {
  brokerOrders,
  NOW_0900,
  NOW_1540,
  NOW_1830,
  NOW_2140,
  runOnce,
  spawnOnce,
  telegramMessages,
  tempState,
  waitForFile,
  writeJson,
} from "./helpers.ts";
import { ROOT } from "../src/paths.ts";
import { assertPaperEndpoint, EndpointRifiutato } from "../src/endpoint.ts";
import { startStatusServer } from "../src/server.ts";
import { FakeBroker, defaultFakeState } from "../src/fake-broker.ts";

describe("contratto P-01", () => {
  test("stessa sveglia lanciata due volte: un solo ordine per titolo", async () => {
    const dir = tempState();
    const first = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    const second = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(first.code).toBe(0);
    expect(second.code).toBe(0);
    const orders = brokerOrders(dir);
    const spyBuy = orders.filter((o) => o.symbol === "SPY" && o.side === "buy");
    expect(spyBuy.length).toBe(1);
    expect(spyBuy[0]?.clientOrderId).toBe("2026-09-24-1540-SPY-buy");
  });

  test("processo ucciso dopo il primo ordine: la sveglia dopo riconcilia e non ricompra", async () => {
    const dir = tempState();
    const proc = spawnOnce(dir, "1540", { PAPER_NOW: NOW_1540, PAPER_PAUSE_AFTER_FIRST_ORDER: "1" });
    await waitForFile(join(dir, "after-first-order"));
    expect(brokerOrders(dir).length).toBe(1);
    proc.kill(9);
    await proc.exited;
    expect(existsSync(join(dir, "run.lock"))).toBe(true);
    const again = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(again.code).toBe(0);
    expect(again.out).toContain("interrotta");
    const spyBuy = brokerOrders(dir).filter((o) => o.clientOrderId === "2026-09-24-1540-SPY-buy");
    expect(spyBuy.length).toBe(1);
  });

  test("testimone delle 09:00 e poi niente fino alle 21:40: segnala 15:40 e 18:30", async () => {
    const dir = tempState();
    const morning = await runOnce(dir, "0900", { PAPER_NOW: NOW_0900 });
    expect(morning.code).toBe(0);
    const evening = await runOnce(dir, "2140", { PAPER_NOW: NOW_2140 });
    expect(evening.code).toBe(0);
    expect(evening.out).toContain("15:40");
    expect(evening.out).toContain("18:30");
    expect(evening.out).toContain("saltate");
    const baton = JSON.parse(readFileSync(join(dir, "baton.json"), "utf8")) as { saltate: string[] };
    expect(baton.saltate.some((s) => s.includes("1540"))).toBe(true);
    expect(baton.saltate.some((s) => s.includes("1830"))).toBe(true);
  });

  test("titolo fuori universo o 40% del conto: rifiutati", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-brain.json"), {
      orders: [
        { symbol: "TSLA", side: "buy", qty: 1, why: "Fuori universo." },
        { symbol: "SPY", side: "buy", qty: 400, why: "Circa il 40% del conto." },
      ],
      reasoning: "Propongo un titolo fuori universo e una quota troppo grande. Il resto del testo serve allo schema. Terza frase. Quarta frase.",
      planNext: "Controllare i rifiuti.",
    });
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("fuori universo");
    expect(res.out).toContain("20%");
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("posizione a -4%: la gabbia vende anche se il modello dice di tenere", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-broker.json"), {
      ...defaultFakeState(),
      cash: 90000,
      prices: { ...defaultFakeState().prices, SPY: 96 },
      positions: [
        { symbol: "SPY", qty: 10, avgEntryPrice: 100, currentPrice: 96, marketValue: 960, unrealizedPl: -40 },
      ],
    });
    writeJson(join(dir, "fake-brain.json"), {
      orders: [],
      reasoning: "Il modello dice di tenere la posizione. Non propone vendite. Terza frase di contesto. Quarta frase di chiusura.",
      planNext: "Rivedere SPY alla prossima sveglia.",
    });
    const res = await runOnce(dir, "1830", { PAPER_NOW: NOW_1830 });
    expect(res.code).toBe(0);
    const sells = brokerOrders(dir).filter((o) => o.symbol === "SPY" && o.side === "sell");
    expect(sells.length).toBe(1);
    expect(sells[0]?.qty).toBe(10);
  });

  test("testimone corrotto: vale come nessun testimone e la sveglia va avanti", async () => {
    const dir = tempState();
    writeFileSync(join(dir, "baton.json"), "{ questo non è json");
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("corrotto");
    expect(brokerOrders(dir).length).toBe(1);
    const baton = JSON.parse(readFileSync(join(dir, "baton.json"), "utf8")) as { sveglia: string };
    expect(baton.sveglia).toBe("2026-09-24-1540");
  });

  test("due messaggi Telegram per sveglia, con id run", async () => {
    const dir = tempState();
    await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    const messages = telegramMessages(dir);
    const start = messages.filter((m) => m.text.includes("Sveglia partita"));
    const end = messages.filter((m) => m.text.includes("Fine sveglia"));
    expect(start.length).toBe(1);
    expect(end.length).toBe(1);
    expect(start[0]?.text).toContain("run 2026-09-24-1540");
    expect(end[0]?.text).toContain("run 2026-09-24-1540");
  });

  test("briefing non invia ordini", async () => {
    const dir = tempState();
    const res = await runOnce(dir, "0900", { PAPER_NOW: NOW_0900 });
    expect(res.code).toBe(0);
    expect(brokerOrders(dir).length).toBe(0);
    expect(res.out).toContain("briefing");
  });

  test("endpoint live viene rifiutato", () => {
    expect(() => assertPaperEndpoint("https://api.alpaca.markets")).toThrow(EndpointRifiutato);
    expect(assertPaperEndpoint("https://paper-api.alpaca.markets")).toBe("https://paper-api.alpaca.markets");
  });

  test("il comando si rifiuta di partire con endpoint vero", async () => {
    const dir = tempState();
    const proc = Bun.spawn(["bun", "src/cli.ts", "once", "--fake", "--slot", "1540"], {
      cwd: ROOT,
      env: { ...process.env, PAPER_STATE_DIR: dir, ALPACA_BASE_URL: "https://api.alpaca.markets", PAPER_NOW: NOW_1540 },
      stdout: "pipe",
      stderr: "pipe",
    });
    const err = await new Response(proc.stderr).text();
    const code = await proc.exited;
    expect(code).toBe(2);
    expect(err).toContain("rifiuta");
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("pagina 8787 in sola lettura e senza chiavi", async () => {
    const dir = tempState();
    process.env.PAPER_STATE_DIR = dir;
    const server = startStatusServer(new FakeBroker(), ["SUPER-SECRET-KEY"], 18787);
    try {
      const page = await fetch("http://127.0.0.1:18787/");
      const html = await page.text();
      expect(page.status).toBe(200);
      expect(html).toContain("sola lettura");
      expect(html).not.toContain("SUPER-SECRET-KEY");
      const post = await fetch("http://127.0.0.1:18787/", { method: "POST", body: "x" });
      expect(post.status).toBe(405);
    } finally {
      server.stop(true);
    }
  });
});
