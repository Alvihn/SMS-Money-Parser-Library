# sms-money-parser-library

A library that turns mobile money and bank SMS into clean, structured transactions, on the
device, with no network calls. Add it to your Android, Kotlin or Java app as a dependency, or
use the Python and JavaScript versions.

```
"TLA1B2C3D4 Confirmed.You have received Ksh1,500.00 from JOHN KAMAU 0722***712 on 14/3/26 at 9:41 AM New M-PESA balance is Ksh3,250.50."

  kind            P2P_RECEIVE, CREDIT
  amount          1500.00 KES
  counterparty    JOHN KAMAU
  counterpartyRef 0722***712
  providerTxnId   TLA1B2C3D4
  balanceAfter    3250.50
  date            2026-03-14 09:41
```

Built for expense trackers, budgeting apps, bookkeeping tools for small shops, and anyone
who needs to read payment messages reliably in markets where SMS is the receipt.

[![Tests](https://github.com/Alvihn/sms-money-parser-library/actions/workflows/test.yml/badge.svg)](https://github.com/Alvihn/sms-money-parser-library/actions/workflows/test.yml)
Licence: MIT

## What it covers

52 message formats from 14 providers in 5 countries, each with sample messages and the values
the parser must pull out of them. The full list is in [COVERAGE.md](COVERAGE.md).

| Country | Providers |
|---|---|
| Uganda | MTN MoMo, Airtel Money, bank and card alerts, NSSF, UEDCL electricity |
| Kenya | Safaricom M-PESA: send, receive, paybill, till, withdraw, airtime |
| Ghana | MTN MoMo, Telecel Cash, including the E-levy |
| Nigeria | Access Bank and GTBank debit alerts |
| India | Bank ECS debits |

Your provider missing? [Send an anonymised message](CONTRIBUTING.md); most formats need no code.

## Why this one

- **It doesn't trust look-alike messages.** Anyone can send an SMS that copies M-PESA's
  wording. A message only counts when it comes from the provider's own sender ID. Copies from
  other senders come back as `UNVERIFIED_SENDER`, flagged when the sender is an ordinary phone
  number, which is the usual sign of a scam.
- **It catches replays and edits.** `ReplayCheck` flags forwarded old messages, reused
  transaction IDs, future-dated messages and balances that don't follow from the last one.
- **Masked numbers are handled.** `0722***712` goes to `counterpartyRef`, never into the
  person's name.
- **Fees, taxes and balances are separate fields**, including Ghana's E-levy and negative
  balances on overdrawn bank accounts.
- **Several countries and currencies at once.** Every transaction carries its currency and its
  account's currency, and totals are kept per currency.
- **Nothing leaves the phone.** No server, no API key, no AI fallback that uploads your
  messages.
- **Every format is tested in public.** Each sample states its expected amount, fee, balance,
  date and counterparty, and CI fails on any difference.
- **Same results in Kotlin, Java, Python and JavaScript**, from one shared template file.

## Install

### Kotlin or Java (Android or JVM), through JitPack

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}

// build.gradle.kts
dependencies {
    implementation("com.github.Alvihn:sms-money-parser-library:0.1.0")
}
```

Needs Java 17 or newer, which every current Android Gradle setup has.

### Python or JavaScript

The ports aren't on PyPI or npm yet. Copy [`ports/python/smsparser.py`](ports/python/smsparser.py)
or [`ports/js/smsparser.mjs`](ports/js/smsparser.mjs) together with
[`src/main/resources/parser-templates.json`](src/main/resources/parser-templates.json).
Python needs only the standard library (3.8+); JavaScript needs Node 18+ or any modern browser.

## Quick start

### Kotlin

```kotlin
val parser = SmsParser.forCountries("KE")   // or SmsParser.default() for every country

when (val result = parser.parse(sender, body)) {
    is ParseResult.Parsed -> {
        val t = result.transaction
        println("${t.direction} ${t.amount} ${t.currency} ${t.counterparty} fee ${t.fee}")
    }
    is ParseResult.Unparsed -> when (result.reason) {
        ParseResult.Reason.UNVERIFIED_SENDER ->
            println("Looks like ${result.matchedTemplateId} but from an untrusted sender")
        else -> if (result.looksFinancial) println("A money message we can't read yet")
    }
}
```

### Java

```java
SmsParser parser = SmsParser.forCountries("KE");   // SmsParser.defaultParser() for every country
ParseResult result = parser.parse(sender, body);
if (result instanceof ParseResult.Parsed parsed) {
    ParsedTransaction t = parsed.getTransaction();
    System.out.println(t.getAmount() + " " + t.getCurrency());
}
```

### Python

```python
from smsparser import SmsParser

parser = SmsParser.for_countries("GH")
r = parser.parse("MobileMoney", body)
if r["parsed"]:
    print(r["amount"], r["currency"], r["fee"], r["tax"])
```

### JavaScript

```js
import { SmsParser } from "./smsparser.mjs";

const parser = await SmsParser.forCountries("KE");
const r = parser.parse("MPESA", body);
if (r.parsed) console.log(r.amount, r.currency, r.counterparty);
```

## Building an Android app with it

[`examples/android`](examples/android) has copy-ready snippets: the manifest, asking for SMS
permission with an explanation first, a receiver for new messages, a one-off inbox import, and
an intake class that combines sender trust, replay checks and a review inbox.

Google Play only allows SMS permissions for a few kinds of app. Budgeting and money management
apps are one of them, with conditions. See [the Play policy guide](docs/google-play-sms-policy.md).

## Beyond parsing

The Kotlin library also has the pieces an expense app needs next:

| Piece | What it does |
|---|---|
| `ReplayCheck` | Flags duplicates, replays, edited copies and balances that don't follow. |
| `TimestampResolver` | One rule for when a transaction happened, with flags for delays and swapped day/month. |
| `FormatClusterer`, `TemplateSuggester` | Learn new formats from the user's own inbox and draft templates for them. |
| `TemplateRegistry` | Bundled templates plus ones confirmed on the phone, saved as JSON. |
| `TemplateGuard` | Stops a new template from breaking existing ones. |
| `Ledger`, `TransferMatcher` | Expense, income or transfer between the user's own accounts, with a reason for each. |
| `BalanceCheck` | Spots missing messages from gaps in the balance. |

[How it works](docs/how-it-works.md) explains each one.

## Command-line helper

```sh
./gradlew cli --args="parse MPESA 'TLA1B2C3D4 Confirmed. You have received ...'"
./gradlew cli --args="parse --file messages.tsv"          # one "SENDER<TAB>message" per line
./gradlew cli --args="anonymise --file messages.tsv"      # before sharing anything
./gradlew cli --args="draft MPESA --file messages.tsv"    # propose templates for unknown formats
./gradlew cli --args="check"                              # run every sample
```

Everything runs on your machine.

## Adding a provider

Formats live in one JSON file, described in [the template format guide](docs/template-format.md)
and checked by a [JSON Schema](schema/parser-templates.schema.json). Read
[CONTRIBUTING.md](CONTRIBUTING.md), and never share a real message: the anonymiser replaces
names, numbers and balances for you.

## Security

The parser reads what the SMS says; it can't prove money moved. Treat a parsed message as a
record, and never release goods or credit on an SMS alone. To report a way around sender
trust or replay checks, see [SECURITY.md](SECURITY.md).

## Licence

[MIT](LICENSE)


[![](https://jitpack.io/v/Alvihn/sms-money-parser-library.svg)](https://jitpack.io/#Alvihn/sms-money-parser-library)

