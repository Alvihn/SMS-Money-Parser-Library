// Reference JavaScript port of sms-money-parser-library's core: the same templates, the same results.
//
// Only the parsing step is ported (sender trust, templates, fields, dates). The ledger, transfer
// matching, replay checks and format discovery live in the Kotlin library.
//
//   import { SmsParser } from "./smsparser.mjs";
//   const p = SmsParser.fromTemplates(templatesJson);   // or SmsParser.default() in Node
//   const r = p.parse("MPESA", "TLA1B2C3D4 Confirmed.You have received Ksh1,500.00 from ...");
//
// Money comes back as strings ("1500.00") so nothing is lost to floating point.
// Works in Node 18+ and in browsers and React Native (pass the templates in yourself there).

export const NUM = String.raw`(?:\d(?:[\d,]*\d)?(?:\.\d+)?|[0-9Xx*]*\d[0-9Xx*]*)`;
const KNOWN_GROUPS = new Set(["amount", "currency", "fee", "tax", "counterparty", "counterpartyRef", "tid", "balance",
  "date", "foreignAmount", "foreignCurrency"]);
const MONTHS = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];

/** Same as SmsParser.normalize: a space after . : , when a letter follows, then single spaces. */
export function normalize(body) {
  return body.replace(/([.:,])(?=[A-Za-z])/g, "$1 ").replace(/\s+/g, " ").trim();
}

export function looksLikePhoneNumber(sender) {
  const s = sender.trim();
  return /^\+?[\d\s-]{7,16}$/.test(s) && (s.match(/\d/g) || []).length >= 7;
}

const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\\/-]/g, "\\$&");

/** Turns a java.time pattern such as "d/M/yy 'at' h:mm a" into a regex with named fields. */
function javaDateRegex(fmt) {
  const parts = [];
  let i = 0;
  const table = {
    y4: String.raw`(?<y>\d{4})`, y2: String.raw`(?<yy>\d{2})`,
    M4: "(?<mon>[A-Za-z]+)", M3: "(?<mon>[A-Za-z]{3})", M2: String.raw`(?<m>\d{2})`, M1: String.raw`(?<m>\d{1,2})`,
    d2: String.raw`(?<d>\d{2})`, d1: String.raw`(?<d>\d{1,2})`,
    H2: String.raw`(?<H>\d{2})`, H1: String.raw`(?<H>\d{1,2})`, h2: String.raw`(?<h>\d{2})`, h1: String.raw`(?<h>\d{1,2})`,
    m2: String.raw`(?<mi>\d{2})`, s2: String.raw`(?<s>\d{2})`, a1: "(?<a>[AaPp][Mm])",
  };
  while (i < fmt.length) {
    const c = fmt[i];
    if (c === "'") {
      const j = fmt.indexOf("'", i + 1);
      parts.push(escapeRe(fmt.slice(i + 1, j)));
      i = j + 1;
    } else if (/[A-Za-z]/.test(c)) {
      let j = i;
      while (j < fmt.length && fmt[j] === c) j++;
      const piece = table[c + (j - i)];
      if (!piece) throw new Error(`Unsupported date pattern ${fmt}`);
      parts.push(piece);
      i = j;
    } else {
      parts.push(escapeRe(c));
      i++;
    }
  }
  return new RegExp("^" + parts.join("") + "$");
}

const pad = (n) => String(n).padStart(2, "0");

function parseDate(value, fmt) {
  const m = javaDateRegex(fmt).exec(value);
  if (!m) return null;
  const g = m.groups;
  const year = g.y ? Number(g.y) : 2000 + Number(g.yy);
  let month;
  if (g.mon) {
    const idx = MONTHS.findIndex((n) => g.mon.toLowerCase().startsWith(n));
    if (idx < 0) return null;
    month = idx + 1;
  } else month = Number(g.m);
  const day = Number(g.d);
  let hour = 0;
  const hasTime = Boolean(g.H || g.h);
  if (g.H) hour = Number(g.H);
  if (g.h) hour = (Number(g.h) % 12) + (g.a.toLowerCase() === "pm" ? 12 : 0);
  const check = new Date(Date.UTC(year, month - 1, day));
  if (check.getUTCMonth() !== month - 1 || check.getUTCDate() !== day) return null;
  return {
    date: `${year}-${pad(month)}-${pad(day)}`,
    time: hasTime ? `${pad(hour)}:${pad(g.mi ? Number(g.mi) : 0)}:${pad(g.s ? Number(g.s) : 0)}` : null,
  };
}

function money(value, field) {
  if (value == null) return null;
  const v = value.replace(/,/g, "");
  if (!/^-?\d+(\.\d+)?$/.test(v)) throw new Error(`${field} '${value}' is not a number`);
  return v;
}

export class SmsParser {
  constructor(templates) {
    this.templates = [...templates];
    this.compiled = this.templates.map((t) => ({
      t,
      re: new RegExp("^" + t.pattern.replaceAll("{NUM}", NUM), "i"),
    }));
  }

  static fromTemplates(templates) {
    return new SmsParser(templates);
  }

  /**
   * Node only: reads parser-templates.json from next to this file when you copied both into
   * your project, otherwise from this repository. In a browser, fetch the JSON yourself and
   * call fromTemplates.
   */
  static async default() {
    const { readFile } = await import("node:fs/promises");
    for (const path of ["./parser-templates.json", "../../src/main/resources/parser-templates.json"]) {
      try {
        return new SmsParser(JSON.parse(await readFile(new URL(path, import.meta.url), "utf8")));
      } catch (e) {
        if (e.code !== "ENOENT") throw e;
      }
    }
    throw new Error("parser-templates.json not found next to smsparser.mjs");
  }

  static async forCountries(...countries) {
    const wanted = new Set(countries.map((c) => c.toUpperCase()));
    const all = await SmsParser.default();
    return new SmsParser(all.templates.filter((t) => wanted.has((t.country || "").toUpperCase())));
  }

  /** Only templates registered for this sender can return a parsed transaction. */
  parse(sender, body) {
    const mine = this.compiled.filter((c) => (c.t.senderIds || []).some((s) => s.toLowerCase() === sender.toLowerCase()));
    if (mine.length) return this.#try(mine, sender, body);
    const text = normalize(body);
    const match = this.compiled.find((c) => c.re.test(text));
    if (!match) return { parsed: false, reason: "NO_TEMPLATE_MATCHED" };
    return { parsed: false, reason: "UNVERIFIED_SENDER", matchedTemplateId: match.t.id, senderIsPhoneNumber: looksLikePhoneNumber(sender) };
  }

  parseIgnoringSender(body) {
    return this.#try(this.compiled, "?", body);
  }

  parseSample(sample) {
    return sample.sender.trim() ? this.parse(sample.sender, sample.body) : this.parseIgnoringSender(sample.body);
  }

  #try(candidates, sender, body) {
    const text = normalize(body);
    for (const { t, re } of candidates) {
      const m = re.exec(text);
      if (!m) continue;
      try {
        return build(t, m, sender);
      } catch (e) {
        return { parsed: false, reason: "FIELD_ERROR", detail: `${t.id}: ${e.message}` };
      }
    }
    return { parsed: false, reason: "NO_TEMPLATE_MATCHED" };
  }
}

function build(t, m, sender) {
  const groups = {};
  for (const [k, v] of Object.entries(m.groups || {})) groups[k] = v == null ? null : v.trim() || null;
  const amount = money(groups.amount, "amount");
  if (amount == null) throw new Error("amount is required");
  let date = null;
  let time = null;
  if (groups.date) {
    const formats = [t.dateFormat, ...(t.extraDateFormats || [])].filter(Boolean);
    const parsed = formats.map((f) => parseDate(groups.date, f)).find(Boolean);
    if (!parsed) throw new Error(`date '${groups.date}' does not fit ${formats.join(" or ")}`);
    ({ date, time } = parsed);
  }
  const counterparty = groups.counterparty ? groups.counterparty.replace(/[., ]+$/, "") || null : null;
  const extras = {};
  for (const [k, v] of Object.entries(groups)) if (!KNOWN_GROUPS.has(k) && v != null) extras[k] = v;
  return {
    parsed: true,
    templateId: t.id,
    country: t.country ?? null,
    account: t.account,
    sender,
    kind: t.kind,
    direction: t.direction,
    amount,
    currency: groups.currency || t.currency || "UGX",
    accountCurrency: t.accountCurrency || t.currency || "UGX",
    fee: money(groups.fee, "fee") ?? "0",
    tax: money(groups.tax, "tax") ?? "0",
    balanceAfter: money(groups.balance, "balance"),
    counterparty,
    counterpartyRef: groups.counterpartyRef ?? null,
    providerTxnId: groups.tid ?? null,
    date,
    time,
    extras,
  };
}

const sameMoney = (a, b) => b != null && Number(a) === Number(b);

/** Same rules as SampleExpectation.mismatches in the Kotlin library. */
export function mismatches(expected, t) {
  const out = [];
  for (const [name, got] of [["amount", t.amount], ["fee", t.fee], ["tax", t.tax], ["balance", t.balanceAfter]]) {
    const want = expected[name];
    if (want != null && !sameMoney(want, got)) out.push(`${name}: expected ${want}, got ${got}`);
  }
  for (const [name, got] of [["currency", t.currency], ["tid", t.providerTxnId], ["counterparty", t.counterparty],
    ["counterpartyRef", t.counterpartyRef], ["date", t.date], ["time", t.time ? t.time.slice(0, 5) : null]]) {
    const want = expected[name];
    if (want != null && want !== got) out.push(`${name}: expected '${want}', got '${got}'`);
  }
  return out;
}
