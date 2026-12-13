import { SLOTS, type SlotHhmm } from "./config.ts";

export type RomeNow = {
  date: string;
  hour: number;
  minute: number;
  second: number;
  weekday: number;
  weekend: boolean;
  hhmm: string;
};

const WEEKDAY: Record<string, number> = {
  Sun: 0,
  Mon: 1,
  Tue: 2,
  Wed: 3,
  Thu: 4,
  Fri: 5,
  Sat: 6,
};

export function nowDate(): Date {
  const raw = process.env.PAPER_NOW;
  if (raw && raw.trim() !== "") return new Date(raw);
  return new Date();
}

export function romeNow(at: Date = nowDate()): RomeNow {
  const fmt = new Intl.DateTimeFormat("en-GB", {
    timeZone: "Europe/Rome",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
    weekday: "short",
  });
  const parts = Object.fromEntries(fmt.formatToParts(at).map((p) => [p.type, p.value]));
  const weekday = WEEKDAY[parts.weekday ?? "Mon"] ?? 1;
  const hour = Number(parts.hour);
  const minute = Number(parts.minute);
  return {
    date: `${parts.year}-${parts.month}-${parts.day}`,
    hour,
    minute,
    second: Number(parts.second),
    weekday,
    weekend: weekday === 0 || weekday === 6,
    hhmm: `${String(hour).padStart(2, "0")}${String(minute).padStart(2, "0")}`,
  };
}

export function normalizeSlot(raw: string): SlotHhmm | null {
  const digits = raw.replace(":", "").trim();
  const padded = digits.padStart(4, "0");
  const found = SLOTS.find((s) => s.hhmm === padded);
  return found ? found.hhmm : null;
}

export function slotMeta(hhmm: string) {
  return SLOTS.find((s) => s.hhmm === hhmm) ?? SLOTS[0];
}

export function slotsForDay(weekend: boolean) {
  return weekend ? SLOTS.filter((s) => s.hhmm === "0900") : [...SLOTS];
}

export function runId(date: string, hhmm: string): string {
  return `${date}-${hhmm}`;
}

export function orderId(date: string, hhmm: string, symbol: string, side: string): string {
  return `${date}-${hhmm}-${symbol.toUpperCase()}-${side.toLowerCase()}`;
}

/** Confronta due id sveglia AAAA-MM-GG-HHMM. */
export function slotNewer(a: string, b: string): boolean {
  return a > b;
}

export function minutesOf(hhmm: string): number {
  return Number(hhmm.slice(0, 2)) * 60 + Number(hhmm.slice(2));
}

export function addDays(date: string, days: number): string {
  const [y, m, d] = date.split("-").map(Number);
  const utc = new Date(Date.UTC(y!, m! - 1, d! + days));
  const yyyy = utc.getUTCFullYear();
  const mm = String(utc.getUTCMonth() + 1).padStart(2, "0");
  const dd = String(utc.getUTCDate()).padStart(2, "0");
  return `${yyyy}-${mm}-${dd}`;
}

export function weekdayOf(date: string): number {
  const [y, m, d] = date.split("-").map(Number);
  return new Date(Date.UTC(y!, m! - 1, d!)).getUTCDay();
}

export function isWeekendDate(date: string): boolean {
  const w = weekdayOf(date);
  return w === 0 || w === 6;
}

export type PlannedSlot = { date: string; hhmm: string; id: string };

export function nextSlotAfter(date: string, hhmm: string): PlannedSlot {
  const weekend = isWeekendDate(date);
  const today = slotsForDay(weekend);
  const later = today.find((s) => s.hhmm > hhmm);
  if (later) return { date, hhmm: later.hhmm, id: runId(date, later.hhmm) };
  let cursor = addDays(date, 1);
  for (let i = 0; i < 8; i++) {
    const slots = slotsForDay(isWeekendDate(cursor));
    const first = slots[0]!;
    return { date: cursor, hhmm: first.hhmm, id: runId(cursor, first.hhmm) };
  }
  return { date: cursor, hhmm: "0900", id: runId(cursor, "0900") };
}

/** Sveglie previste strettamente tra l'ultimo testimone e la sveglia corrente. */
export function missedSlots(lastId: string, currentDate: string, currentHhmm: string): PlannedSlot[] {
  const match = /^(\d{4}-\d{2}-\d{2})-(\d{4})$/.exec(lastId);
  if (!match) return [];
  let date = match[1]!;
  let hhmm = match[2]!;
  const out: PlannedSlot[] = [];
  const currentId = runId(currentDate, currentHhmm);
  for (let i = 0; i < 40; i++) {
    const next = nextSlotAfter(date, hhmm);
    if (next.id >= currentId) break;
    out.push(next);
    date = next.date;
    hhmm = next.hhmm;
  }
  return out;
}

export function mostRecentSlot(at: Date = nowDate()): { date: string; hhmm: SlotHhmm } {
  const rome = romeNow(at);
  const nowMin = rome.hour * 60 + rome.minute;
  const todaySlots = slotsForDay(rome.weekend);
  const passed = todaySlots.filter((s) => minutesOf(s.hhmm) <= nowMin);
  if (passed.length > 0) {
    return { date: rome.date, hhmm: passed[passed.length - 1]!.hhmm };
  }
  let cursor = addDays(rome.date, -1);
  for (let i = 0; i < 8; i++) {
    const slots = slotsForDay(isWeekendDate(cursor));
    const last = slots[slots.length - 1]!;
    return { date: cursor, hhmm: last.hhmm };
  }
  return { date: rome.date, hhmm: "0900" };
}

/** Sveglia dovuta adesso: l'ultima il cui orario è già passato oggi. */
export function dueSlot(at: Date = nowDate()): { date: string; hhmm: SlotHhmm } | null {
  const rome = romeNow(at);
  const nowMin = rome.hour * 60 + rome.minute;
  const todaySlots = slotsForDay(rome.weekend);
  const passed = todaySlots.filter((s) => minutesOf(s.hhmm) <= nowMin);
  if (passed.length === 0) return null;
  return { date: rome.date, hhmm: passed[passed.length - 1]!.hhmm };
}
