# Changelog

All notable changes to this project are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- Kenya (Safaricom M-PESA), Ghana (MTN MoMo, Telecel Cash), Nigeria (Access Bank, GTBank
  debit alerts) and India (bank ECS debits), alongside the existing Uganda formats.
- `SmsParser.default()` and `SmsParser.forCountries(...)`.
- Account currency on every transaction, and ledger totals per currency.
- `ReplayCheck` for duplicates, reused transaction IDs, stale or future-dated messages and
  balances that don't follow.
- Masked phone numbers (`0722***712`) go to `counterpartyRef` instead of the name.
- Expected values for every sample, checked by the tests.
- Command-line helper: `parse`, `draft`, `anonymise`, `check`, `coverage`.
- Generated `COVERAGE.md`.
- JSON Schema for templates and samples.
- Python and JavaScript ports that read the same template file, checked in CI.
- Maven publishing setup for JitPack.

### Changed
- Package renamed to `dev.alvihn.smsparser`.
- `LedgerLine` fields renamed from `amountUgx` and friends to `amount`, `fees`, `tax`,
  `balanceAfter`, with a `currency` field.
- `Timestamps.resolve` uses the device's time zone by default instead of Kampala's.
