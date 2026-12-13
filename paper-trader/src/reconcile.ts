import type { Broker, LockInfo } from "./types.ts";

export type ReconcileRow = {
  clientOrderId: string;
  esito: "partito" | "non partito" | "esito sconosciuto";
};

export async function reconcileOrders(broker: Broker, lock: LockInfo | null): Promise<ReconcileRow[]> {
  const ids = lock?.orders ?? [];
  const rows: ReconcileRow[] = [];
  for (const id of ids) {
    try {
      const found = await broker.getOrderByClientId(id);
      rows.push({ clientOrderId: id, esito: found ? "partito" : "non partito" });
    } catch {
      rows.push({ clientOrderId: id, esito: "esito sconosciuto" });
    }
  }
  if (ids.length === 0 && lock?.runId) {
    try {
      const recent = await broker.ordersSince(48);
      for (const order of recent) {
        if (order.clientOrderId.startsWith(lock.runId)) {
          rows.push({ clientOrderId: order.clientOrderId, esito: "partito" });
        }
      }
    } catch {
      rows.push({ clientOrderId: lock.runId, esito: "esito sconosciuto" });
    }
  }
  return rows;
}

export function reconcileText(rows: ReconcileRow[]): string {
  if (rows.length === 0) return "Nessun ordine della sveglia interrotta risulta inviato.";
  return rows.map((r) => `${r.clientOrderId}: ${r.esito}`).join("; ");
}
