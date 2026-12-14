## What this changes

<!-- One or two sentences. For a new format: provider, country and kind of message. -->

## Where the wording comes from

<!-- Your own phone (anonymised), the provider's published pages, or another open-source project (name and licence). -->

## Checklist

- [ ] Every sample is made up or anonymised: no real names, phone numbers, balances or transaction IDs.
- [ ] Each new template has `country`, `provider`, `senderIds` (or a note saying they're unconfirmed) and `source`.
- [ ] Each new sample has `expected` values.
- [ ] `./gradlew test` passes and `./gradlew coverage` was run.
- [ ] `python3 ports/python/smsparser.py --check` and `node ports/js/check.mjs` pass.
