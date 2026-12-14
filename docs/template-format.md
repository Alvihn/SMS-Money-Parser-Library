# Template format

Every message format the parser knows is one entry in
[`src/main/resources/parser-templates.json`](../src/main/resources/parser-templates.json).
Adding a provider usually means adding templates there and samples in
[`template-samples.json`](../src/main/resources/template-samples.json), with no code change.

Both files are described by JSON Schemas in [`schema/`](../schema), so most editors will
complete and check the fields for you. The Kotlin library, the Python port and the
JavaScript port all read the same two files.

## A template

```json
{
  "id": "ke.mpesa.received",
  "country": "KE",
  "provider": "Safaricom M-PESA (Kenya)",
  "account": "MPESA",
  "senderIds": [
    "MPESA",
    "M-PESA"
  ],
  "kind": "P2P_RECEIVE",
  "direction": "CREDIT",
  "currency": "KES",
  "pattern": "(?:Congratulations!? )?(?<tid>[A-Z0-9]{10}) Confirmed\\.? ?You have received Ksh\\.? ?(?<amount>{NUM}) from (?<counterparty>.+?)(?: (?<counterpartyRef>\\+?\\d[\\d*Xx]{5,13}\\d))? on (?<date>\\d{1,2}/\\d{1,2}/\\d{2,4} at \\d{1,2}:\\d{2} ?[AP]M)\\.? ?New M-PESA balance is Ksh\\.? ?(?<balance>{NUM})",
  "dateFormat": "d/M/yy 'at' h:mm a",
  "extraDateFormats": [
    "d/M/yy 'at' h:mma",
    "d/M/yyyy 'at' h:mm a",
    "d/M/yyyy 'at' h:mma"
  ],
  "notes": "The message scammers copy most: only trust it from the MPESA sender ID.",
  "source": "Wording from the parsepesa rule comments (MIT, pub.dev 2.1.2). Masked numbers per Safaricom's March 2026 change."
}
```

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | Unique, lower case, `country.provider.kind` by convention. Never reuse an id. |
| `account` | yes | The wallet or bank account the message is about, such as `MPESA` or `MTN_MOMO`. |
| `kind` | yes | One of the `TransactionKind` values listed below. |
| `direction` | yes | `DEBIT` (money leaves the account) or `CREDIT` (money arrives). |
| `pattern` | yes | A regular expression, explained below. |
| `senderIds` | no | The SMS sender names this format really comes from. See "Sender trust". |
| `country` | no | ISO 3166 two-letter code. Used by `SmsParser.forCountries`. |
| `provider` | no | Human-readable provider name, shown in `COVERAGE.md`. |
| `currency` | no | Currency of `amount` when the message doesn't print one. Default `UGX`. |
| `accountCurrency` | no | Currency the account is kept in, when it differs from the amount's. A USD card charged to a UGX account sets `currency` to `USD` and `accountCurrency` to `UGX`. |
| `dateFormat` | no | Java `DateTimeFormatter` pattern for the `date` group. |
| `extraDateFormats` | no | More patterns to try when a provider prints dates in several ways. |
| `notes` | no | Anything a maintainer should know, such as "no date: use the SMS timestamp". |
| `source` | no | Where the wording came from. Every new template needs one. |
| `origin`, `version` | no | Set by the tooling for templates a user drafted on their own phone. |

## Patterns

- Matching starts at the beginning of the message (a `^` is added for you) and ignores case.
- Before matching, the message is normalised: runs of spaces and line breaks become one
  space, and a space is added after `.` `:` `,` when a letter follows (`1,500.Tax` becomes
  `1,500. Tax`). Write the pattern for the normalised text.
- `{NUM}` stands for an amount such as `1,250,000.50`. It also accepts masked digits like
  `07XXXXX123`, which is why masked phone numbers never leak into names.
- Named groups that the parser understands:

| Group | Becomes |
|---|---|
| `amount` | The money moved. Required in practice. |
| `currency` | The currency printed next to the amount, overriding the template's `currency`. |
| `fee`, `tax` | Charges on top of the amount. Ghana's E-levy goes in `tax`. |
| `balance` | The balance after the transaction. A leading `-` is kept. |
| `counterparty` | The other person or business, as printed. |
| `counterpartyRef` | Their phone, account, till or paybill number, masked or not. |
| `tid` | The provider's transaction ID. Used to spot duplicates and replays. |
| `date` | The date the provider printed. Parsed with `dateFormat`. |
| `foreignAmount`, `foreignCurrency` | The other side of a cross-currency transfer. |

  Any other named group, such as `fxRate` or `account`, is kept in `extras` as text.

- Templates are tried in file order and the first match wins. If two formats share a prefix,
  put the more specific one first or add a lookahead, as `ke.mpesa.sent` does with
  `(?!.* for account )` so paybill messages fall through to `ke.mpesa.paybill`.

## Sender trust

Anyone can send an SMS that looks like a payment. The parser only returns `Parsed` when the
message's sender is one of the template's `senderIds`. Otherwise you get
`Unparsed(reason = UNVERIFIED_SENDER)` with the template that would have matched, and
`senderIsPhoneNumber = true` when the sender was an ordinary phone number, which is the usual
sign of a fake.

When the real sender ID of a format isn't confirmed yet (some Nigerian and Indian bank
alerts), leave `senderIds` empty. Those templates never produce `Parsed` on their own. An app
that has seen the real sender on a user's phone can trust it with
`TemplateRegistry.withSenderAdded(templateId, sender)`.

## Samples

Every template needs at least one sample, and every sample states what the parser must pull
out of it:

```json
{
  "templateId": "ke.mpesa.received",
  "sender": "MPESA",
  "body": "TLA1B2C3D4 Confirmed.You have received Ksh1,500.00 from JOHN KAMAU 0722***712 on 14/3/26 at 9:41 AM New M-PESA balance is Ksh3,250.50. Earn interest daily on Ziidi MMF.",
  "expected": {
    "amount": "1500.00",
    "balance": "3250.50",
    "tid": "TLA1B2C3D4",
    "counterparty": "JOHN KAMAU",
    "counterpartyRef": "0722***712",
    "date": "2026-03-14",
    "time": "09:41"
  }
}
```

Use made-up names, numbers and balances only. `./gradlew cli --args="anonymise --file my-messages.tsv"`
replaces them for you and checks that each message still parses.

The test suite fails when:

- a sample doesn't parse with its own template, or parses with different values than `expected`;
- a sample is matched by a different template that comes earlier in the file;
- two templates overlap;
- `COVERAGE.md` is out of date (run `./gradlew coverage`);
- the templates or samples don't match the JSON Schema.

## Transaction kinds

`P2P_SEND`, `P2P_RECEIVE`, `MERCHANT_PAYMENT`, `BILL_PAYMENT`, `CASH_WITHDRAWAL`,
`CASH_DEPOSIT`, `WALLET_DEPOSIT`, `AIRTIME_PURCHASE`, `BUNDLE_PURCHASE`,
`INTERNATIONAL_SEND`, `INTERNATIONAL_RECEIVE`, `BANK_DEBIT`, `BANK_CREDIT`, `SALARY`,
`CARD_TOPUP`, `CARD_PURCHASE`, `CARD_WITHDRAWAL`, `MTN_DEPOSIT`, `AIRTEL_DEPOSIT`,
`AIRTEL_MONEY`, `MTN_MOMO`, `NSSF_DEPOSIT`, `NSSF_WITHDRAWAL`.

Three kinds record a message without counting it in totals: `WITHDRAWAL_REQUEST` (an approval
prompt, no money has moved yet), `BILL_RECEIPT` (the biller's copy of a payment the wallet
already reported) and `UNCLASSIFIED` (a draft whose kind hasn't been chosen).
