"""Reference Python port of sms-money-parser-library's core: the same templates, the same results.

Only the parsing step is ported (sender trust, templates, fields, dates). The ledger, transfer
matching, replay checks and format discovery live in the Kotlin library.

    from smsparser import SmsParser
    p = SmsParser.default()
    r = p.parse("MPESA", "TLA1B2C3D4 Confirmed.You have received Ksh1,500.00 from ...")
    if r["parsed"]:
        print(r["amount"], r["currency"], r["counterparty"])

Runs offline on Python 3.8+ with the standard library only.
"""
import json
import os
import re
import sys
from datetime import datetime
from decimal import Decimal, InvalidOperation

NUM = r"(?:\d(?:[\d,]*\d)?(?:\.\d+)?|[0-9Xx*]*\d[0-9Xx*]*)"
KNOWN_GROUPS = {"amount", "currency", "fee", "tax", "counterparty", "counterpartyRef", "tid", "balance",
                "date", "foreignAmount", "foreignCurrency"}
_HERE = os.path.dirname(os.path.abspath(__file__))
# Next to this file when copied into another project, otherwise the repository's copy.
RESOURCES = _HERE if os.path.exists(os.path.join(_HERE, "parser-templates.json")) else \
    os.path.join(_HERE, "..", "..", "src", "main", "resources")
_PHONE = re.compile(r"^\+?[\d\s-]{7,16}$")
_MONTHS = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]


def normalize(body):
    """Same as SmsParser.normalize: a space after . : , when a letter follows, then single spaces."""
    text = re.sub(r"([.:,])(?=[A-Za-z])", r"\1 ", body)
    return re.sub(r"\s+", " ", text).strip()


def looks_like_phone_number(sender):
    s = sender.strip()
    return bool(_PHONE.match(s)) and sum(c.isdigit() for c in s) >= 7


def _java_date_regex(fmt):
    """Turns a java.time pattern such as "d/M/yy 'at' h:mm a" into a regex with named fields."""
    out, i = [], 0
    while i < len(fmt):
        c = fmt[i]
        if c == "'":
            j = fmt.index("'", i + 1)
            out.append(re.escape(fmt[i + 1:j]))
            i = j + 1
            continue
        if c.isalpha():
            j = i
            while j < len(fmt) and fmt[j] == c:
                j += 1
            n, i = j - i, j
            out.append({
                ("y", 4): r"(?P<y>\d{4})", ("y", 2): r"(?P<yy>\d{2})",
                ("M", 4): r"(?P<mon>[A-Za-z]+)", ("M", 3): r"(?P<mon>[A-Za-z]{3})",
                ("M", 2): r"(?P<m>\d{2})", ("M", 1): r"(?P<m>\d{1,2})",
                ("d", 2): r"(?P<d>\d{2})", ("d", 1): r"(?P<d>\d{1,2})",
                ("H", 2): r"(?P<H>\d{2})", ("H", 1): r"(?P<H>\d{1,2})",
                ("h", 2): r"(?P<h>\d{2})", ("h", 1): r"(?P<h>\d{1,2})",
                ("m", 2): r"(?P<mi>\d{2})", ("s", 2): r"(?P<s>\d{2})", ("a", 1): r"(?P<a>[AaPp][Mm])",
            }[(c, n)])
            continue
        out.append(re.escape(c))
        i += 1
    return re.compile("^" + "".join(out) + "$")


def _parse_date(value, fmt):
    m = _java_date_regex(fmt).match(value)
    if not m:
        return None
    g = m.groupdict()
    year = int(g["y"]) if g.get("y") else 2000 + int(g["yy"])
    if g.get("mon"):
        name = g["mon"].lower()
        month = next((k + 1 for k, n in enumerate(_MONTHS) if name.startswith(n)), None)
        if month is None:
            return None
    else:
        month = int(g["m"])
    hour, minute, second = 0, 0, 0
    has_time = any(g.get(k) for k in ("H", "h"))
    if g.get("H"):
        hour = int(g["H"])
    if g.get("h"):
        hour = int(g["h"]) % 12 + (12 if g["a"].lower() == "pm" else 0)
    if g.get("mi"):
        minute = int(g["mi"])
    if g.get("s"):
        second = int(g["s"])
    try:
        dt = datetime(year, month, int(g["d"]), hour, minute, second)
    except ValueError:
        return None
    return dt.date().isoformat(), (dt.strftime("%H:%M:%S") if has_time else None)


def _money(value, field):
    if value is None:
        return None
    try:
        return Decimal(value.replace(",", ""))
    except InvalidOperation:
        raise ValueError("%s '%s' is not a number" % (field, value))


class SmsParser:
    def __init__(self, templates):
        self.templates = list(templates)
        self._compiled = []
        for t in self.templates:
            pattern = "^" + t["pattern"].replace("{NUM}", NUM).replace("(?<", "(?P<").replace("(?P<=", "(?<=").replace("(?P<!", "(?<!")
            self._compiled.append((t, re.compile(pattern, re.IGNORECASE | re.ASCII)))

    @classmethod
    def default(cls):
        with open(os.path.join(RESOURCES, "parser-templates.json"), encoding="utf-8") as f:
            return cls(json.load(f))

    @classmethod
    def for_countries(cls, *countries):
        wanted = {c.upper() for c in countries}
        return cls([t for t in cls.default().templates if (t.get("country") or "").upper() in wanted])

    def parse(self, sender, body):
        """Only templates registered for this sender can return a parsed transaction."""
        mine = [c for c in self._compiled if any(s.lower() == sender.lower() for s in c[0].get("senderIds", []))]
        if mine:
            return self._try(mine, sender, body)
        text = normalize(body)
        match = next((c for c in self._compiled if c[1].search(text)), None)
        if match is None:
            return {"parsed": False, "reason": "NO_TEMPLATE_MATCHED"}
        return {"parsed": False, "reason": "UNVERIFIED_SENDER", "matchedTemplateId": match[0]["id"],
                "senderIsPhoneNumber": looks_like_phone_number(sender)}

    def parse_ignoring_sender(self, body):
        return self._try(self._compiled, "?", body)

    def parse_sample(self, sample):
        return self.parse_ignoring_sender(sample["body"]) if not sample["sender"].strip() else self.parse(sample["sender"], sample["body"])

    def _try(self, candidates, sender, body):
        text = normalize(body)
        for t, rx in candidates:
            m = rx.search(text)
            if m:
                try:
                    return self._build(t, m, sender, body)
                except ValueError as e:
                    return {"parsed": False, "reason": "FIELD_ERROR", "detail": "%s: %s" % (t["id"], e)}
        return {"parsed": False, "reason": "NO_TEMPLATE_MATCHED"}

    def _build(self, t, m, sender, body):
        groups = {k: (v.strip() or None) if v is not None else None for k, v in m.groupdict().items()}
        amount = _money(groups.get("amount"), "amount")
        if amount is None:
            raise ValueError("amount is required")
        date = time = None
        if groups.get("date"):
            formats = [t.get("dateFormat")] + t.get("extraDateFormats", [])
            parsed = next((r for r in (_parse_date(groups["date"], f) for f in formats if f) if r), None)
            if parsed is None:
                raise ValueError("date '%s' does not fit %s" % (groups["date"], formats))
            date, time = parsed
        counterparty = groups.get("counterparty")
        if counterparty is not None:
            counterparty = counterparty.rstrip(". ,") or None
        currency = groups.get("currency") or t.get("currency", "UGX")
        return {
            "parsed": True,
            "templateId": t["id"],
            "country": t.get("country"),
            "account": t["account"],
            "sender": sender,
            "kind": t["kind"],
            "direction": t["direction"],
            "amount": amount,
            "currency": currency,
            "accountCurrency": t.get("accountCurrency") or t.get("currency", "UGX"),
            "fee": _money(groups.get("fee"), "fee") or Decimal(0),
            "tax": _money(groups.get("tax"), "tax") or Decimal(0),
            "balanceAfter": _money(groups.get("balance"), "balance"),
            "counterparty": counterparty,
            "counterpartyRef": groups.get("counterpartyRef"),
            "providerTxnId": groups.get("tid"),
            "date": date,
            "time": time,
            "extras": {k: v for k, v in groups.items() if k not in KNOWN_GROUPS and v is not None},
        }


def mismatches(expected, t):
    """Same rules as SampleExpectation.mismatches in the Kotlin library."""
    out = []
    for name, got in (("amount", t["amount"]), ("fee", t["fee"]), ("tax", t["tax"]), ("balance", t["balanceAfter"])):
        want = expected.get(name)
        if want is not None and (got is None or Decimal(want) != got):
            out.append("%s: expected %s, got %s" % (name, want, got))
    for name, got in (("currency", t["currency"]), ("tid", t["providerTxnId"]), ("counterparty", t["counterparty"]),
                      ("counterpartyRef", t["counterpartyRef"]), ("date", t["date"]),
                      ("time", (t["time"] or "")[:5] or None)):
        want = expected.get(name)
        if want is not None and want != got:
            out.append("%s: expected '%s', got '%s'" % (name, want, got))
    return out


def check():
    """Runs every bundled sample and its expected values; exit code 1 on any failure."""
    parser = SmsParser.default()
    with open(os.path.join(RESOURCES, "template-samples.json"), encoding="utf-8") as f:
        samples = json.load(f)
    bad = 0
    for s in samples:
        r = parser.parse_sample(s)
        if not r["parsed"]:
            problems = ["not parsed: " + r["reason"]]
        elif r["templateId"] != s["templateId"]:
            problems = ["went to " + r["templateId"]]
        else:
            problems = mismatches(s.get("expected") or {}, r)
        if problems:
            bad += 1
            print("%s: %s\n  %s" % (s["templateId"], "; ".join(problems), s["body"]))
    print("Python port: %d of %d samples pass." % (len(samples) - bad, len(samples)))
    return 1 if bad else 0


if __name__ == "__main__":
    if sys.argv[1:] == ["--check"]:
        sys.exit(check())
    if len(sys.argv) >= 3:
        result = SmsParser.default().parse(sys.argv[1], " ".join(sys.argv[2:]))
        print(json.dumps(result, default=str, indent=2, ensure_ascii=False))
        sys.exit(0 if result["parsed"] else 1)
    print("usage: smsparser.py --check | smsparser.py <sender> <message>", file=sys.stderr)
    sys.exit(2)
