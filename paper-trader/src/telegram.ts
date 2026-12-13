import { appendFileSync, mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { telegramLogPath } from "./paths.ts";
import { maskText, type Secrets } from "./secrets.ts";
import { logLine } from "./logger.ts";

export type TelegramMode = { fake: boolean; secrets: Secrets; masks: string[] };

export async function sendTelegram(mode: TelegramMode, runId: string, text: string): Promise<void> {
  const body = maskText(`run ${runId}\n${text}`, mode.masks);
  if (mode.fake) {
    const path = telegramLogPath();
    mkdirSync(dirname(path), { recursive: true });
    appendFileSync(path, JSON.stringify({ runId, text: body, at: new Date().toISOString() }) + "\n");
    return;
  }
  const token = mode.secrets.TELEGRAM_BOT_TOKEN;
  const chat = mode.secrets.TELEGRAM_CHAT_ID;
  if (!token || !chat) {
    logLine(runId, "Telegram non configurato: messaggio non inviato.");
    return;
  }
  try {
    const res = await fetch(`https://api.telegram.org/bot${token}/sendMessage`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ chat_id: chat, text: body }),
    });
    if (!res.ok) logLine(runId, `Telegram non ha risposto correttamente (${res.status}). La sveglia continua.`);
  } catch {
    logLine(runId, "Telegram non risponde. La sveglia continua.");
  }
}
