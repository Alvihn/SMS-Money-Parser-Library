# Contributing

Thank you for helping. The most useful thing you can send is a message format the parser
doesn't know yet, from a provider in your country.

## The one rule: no real messages

Never paste a real SMS into an issue, a pull request or a test. Real messages carry names,
phone numbers, balances and transaction IDs. Anonymise them first, on your own computer:

```sh
# my-messages.tsv: one message per line, "SENDER<TAB>message text"
./gradlew cli --args="anonymise --file my-messages.tsv"
```

The anonymiser swaps names, numbers, IDs and balances for made-up ones, and keeps a swap only
if the message still has the same shape. Read every line before you share it anyway: a name
in an unusual place can slip through. Nothing leaves your machine.

## Adding a format

1. **Check it's missing.** `./gradlew cli --args="parse <SENDER> '<message>'"` prints what the
   parser makes of it. `COVERAGE.md` lists every provider covered today.
2. **Draft a template.** Put a few anonymised messages of the same kind in a file and run
   `./gradlew cli --args="draft <SENDER> --file my-messages.tsv"`. It groups messages by format
   and proposes a pattern for each group. Tidy it up using [the template format guide](docs/template-format.md).
3. **Add it** to `src/main/resources/parser-templates.json`, next to the same provider's other
   templates. Fill in `country`, `provider`, `senderIds` and `source`.
4. **Add samples** to `src/main/resources/template-samples.json`, each with its `expected`
   values. Two or three per template, covering the variations you've seen (with and without
   fees, masked and plain numbers).
5. **Run the checks:**

   ```sh
   ./gradlew test                 # library, samples, overlaps, schema
   ./gradlew coverage             # regenerates COVERAGE.md
   python3 ports/python/smsparser.py --check
   node ports/js/check.mjs
   ```

6. Open a pull request. Say where the wording comes from: your own phone (anonymised), the
   provider's published help pages, or another open-source project (name it and its licence).

If you can't write the template yourself, open a **New message format** issue instead and
paste the anonymised messages. Someone will turn them into a template.

## Sender IDs matter

A template only produces a trusted result when the message comes from one of its
`senderIds`. Please tell us the exact sender name your phone shows (for example `MPESA`,
`MobileMoney`, `T-CASH`). If you're not sure, leave `senderIds` empty and say so; the template
will still be useful to apps that confirm the sender themselves.

## Code changes

- Kotlin, targeting Java 17. Keep the library free of Android and network dependencies.
- If you change how parsing works, change the Python and JavaScript ports the same way.
  CI runs all three against the same samples.
- Add a test for every bug you fix.

## Licence

By contributing you agree that your contribution is released under the MIT licence in
[`LICENSE`](LICENSE).
