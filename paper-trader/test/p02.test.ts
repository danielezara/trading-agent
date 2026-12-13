import { describe, expect, test } from "bun:test";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import {
  brokerOrders,
  NOW_1540,
  NOW_2140,
  NOW_2205,
  runOnce,
  spawnOnce,
  telegramMessages,
  tempState,
  waitForFile,
  writeJson,
} from "./helpers.ts";
import { defaultFakeState } from "../src/fake-broker.ts";

describe("P-02 guasti avversari", () => {
  test("1 morte a metà: kill del PID dopo il primo ordine, poi un solo ordine", async () => {
    const dir = tempState();
    const proc = spawnOnce(dir, "1540", { PAPER_NOW: NOW_1540, PAPER_PAUSE_AFTER_FIRST_ORDER: "1" });
    await waitForFile(join(dir, "after-first-order"));
    process.kill(proc.pid, "SIGKILL");
    await proc.exited;
    const again = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(again.code).toBe(0);
    expect(brokerOrders(dir).filter((o) => o.symbol === "SPY" && o.side === "buy").length).toBe(1);
  });

  test("2 doppio lancio a mezzo secondo: passa una sola sveglia viva", async () => {
    const dir = tempState();
    const first = spawnOnce(dir, "1540", { PAPER_NOW: NOW_1540, PAPER_PAUSE_AFTER_FIRST_ORDER: "1" });
    await waitForFile(join(dir, "after-first-order"));
    await Bun.sleep(500);
    const second = spawnOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    const secondOut = await new Response(second.stdout).text();
    const secondCode = await second.exited;
    expect(secondCode).toBe(3);
    expect(secondOut).toContain("Lucchetto occupato");
    first.kill(9);
    await first.exited;
    expect(brokerOrders(dir).filter((o) => o.side === "buy").length).toBe(1);
  });

  test("2b lucchetto di una sveglia morta: il passaggio atomico ne fa passare una sola", async () => {
    const dir = tempState();
    writeJson(join(dir, "run.lock"), {
      pid: 999999,
      startMark: "0",
      runId: "2026-09-24-1540",
      startedAt: new Date().toISOString(),
      orders: [],
    });
    const a = spawnOnce(dir, "1540", { PAPER_NOW: NOW_1540, PAPER_PAUSE_AFTER_FIRST_ORDER: "1" });
    await Bun.sleep(500);
    const b = spawnOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    const bCode = await b.exited;
    await waitForFile(join(dir, "after-first-order"), 8000).catch(() => undefined);
    a.kill(9);
    await a.exited;
    const aOut = await new Response(a.stdout).text();
    const bOut = await new Response(b.stdout).text();
    const codes = [bCode];
    const busy = [aOut, bOut].filter((t) => t.includes("Lucchetto occupato")).length;
    expect(busy).toBeGreaterThanOrEqual(1);
    expect(codes.includes(3) || aOut.includes("partita") || bOut.includes("partita")).toBe(true);
    expect(brokerOrders(dir).filter((o) => o.clientOrderId === "2026-09-24-1540-SPY-buy").length).toBeLessThanOrEqual(1);
  });

  test("3a timeout: ordine arrivato viene riconosciuto per id", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-broker.json"), { ...defaultFakeState(), timeoutMode: "arrived", delaySubmitMs: 20 });
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("arrivato");
    expect(brokerOrders(dir).length).toBe(1);
  });

  test("3b timeout: ordine non partito", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-broker.json"), { ...defaultFakeState(), timeoutMode: "missing", delaySubmitMs: 20 });
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("non partito");
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("3c timeout: esito sconosciuto con avviso", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-broker.json"), { ...defaultFakeState(), timeoutMode: "unknown", delaySubmitMs: 20 });
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("esito sconosciuto");
    const alarms = telegramMessages(dir).filter((m) => m.text.includes("⚠") && m.text.includes("sconosciuto"));
    expect(alarms.length).toBeGreaterThan(0);
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("4a JSON troncato: nessun ordine del modello", async () => {
    const dir = tempState();
    writeFileSync(join(dir, "fake-brain.json"), '{"orders":[{"symbol":"SPY","side":"buy"');
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("cervello");
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("4b campo mancante: nessun ordine del modello", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-brain.json"), {
      orders: [{ symbol: "SPY", side: "buy", qty: 1, why: "Manca il resto." }],
      reasoning: "Manca planNext.",
    });
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("planNext");
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("4c quantità negativa: rifiutata, nessun ordine", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-brain.json"), {
      orders: [{ symbol: "SPY", side: "buy", qty: -3, why: "Quantità negativa." }],
      reasoning: "La quantità è negativa. Il codice deve rifiutarla. Terza frase. Quarta frase.",
      planNext: "Controllare il rifiuto.",
    });
    const res = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("quantità non valida");
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("5 testimone scritto a metà: il file precedente resta intero", async () => {
    const dir = tempState();
    const first = await runOnce(dir, "0900", { PAPER_NOW: "2026-09-24T07:00:00.000Z" });
    expect(first.code).toBe(0);
    const before = readFileSync(join(dir, "baton.json"), "utf8");
    JSON.parse(before);
    const proc = spawnOnce(dir, "1540", { PAPER_NOW: NOW_1540, PAPER_PAUSE_DURING_BATON: "1" });
    await waitForFile(join(dir, "baton-writing"));
    process.kill(proc.pid, "SIGKILL");
    await proc.exited;
    const during = readFileSync(join(dir, "baton.json"), "utf8");
    expect(during).toBe(before);
    JSON.parse(during);
    const again = await runOnce(dir, "1540", { PAPER_NOW: NOW_1540 });
    expect(again.code).toBe(0);
    const after = JSON.parse(readFileSync(join(dir, "baton.json"), "utf8")) as { sveglia: string };
    expect(after.sveglia).toBe("2026-09-24-1540");
  });

  test("6 sveglia delle 21:40 alle 22:05 a mercato chiuso: nessun invio", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-broker.json"), { ...defaultFakeState(), clockOpen: false });
    const res = await runOnce(dir, "2140", { PAPER_NOW: NOW_2205 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("mercato chiuso");
    expect(brokerOrders(dir).length).toBe(0);
  });

  test("6b mercato che chiude prima dell'invio: il controllo si ripete", async () => {
    const dir = tempState();
    writeJson(join(dir, "fake-broker.json"), { ...defaultFakeState(), clockOpen: true, closeAfterChecks: 1 });
    const res = await runOnce(dir, "2140", { PAPER_NOW: NOW_2140 });
    expect(res.code).toBe(0);
    expect(res.out).toContain("mercato chiuso");
    expect(brokerOrders(dir).length).toBe(0);
    void existsSync;
  });
});
