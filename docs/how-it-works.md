# How it works

A tour of the pieces beyond plain parsing. For the template file itself see
[the template format guide](template-format.md).

## Learning new formats (`FormatDiscovery.kt`)

Bundled templates will never cover everything, so the app learns formats from your own inbox:

1. **Spot money.** Every SMS that no template parses gets `looksFinancial` set if it mentions an
   amount (`UGX 10`, `1000 shs`). This checks all senders, because new formats often come from a
   sender ID you have never seen. Promos like "300MB free" are ignored.
   A money message from a sender no template lists is **never counted**, even when its wording
   matches a template: it comes back as `UNVERIFIED_SENDER` with `matchedTemplateId`. Anyone can
   send an SMS that copies MTN's wording, so the review screen asks you. If it really was your
   provider under a new sender ID, `TemplateRegistry.withSenderAdded` trusts that sender for that
   template and the next re-parse back-fills its messages. When `senderIsPhoneNumber` is set,
   treat it as a scam: providers never send from personal numbers, and they can't be trusted.
2. **Group by format.** `FormatClusterer` groups those messages by their fixed wording, so 30
   bundle messages become one item in the review inbox, not 30. Pass it a `NearMissFinder` and
   each group that looks like a reworded version of an existing template says so (see below).
3. **Draft a template.** `TemplateSuggester` lines the messages in a group up against each other.
   Words that match everywhere become fixed text, the parts that change become slots, and each
   slot gets a guessed role (amount, fee, balance, counterparty, date, transaction ID). It also
   guesses the kind (bundle, withdrawal, receive, ...) and direction.
4. **Confirm.** The review screen shows `DraftTemplate.describe()`. You fix any wrong role or kind,
   `failures()` checks the template against every message in the group, and on success it is
   saved into `TemplateRegistry` as a user template (stored on the phone as JSON).
5. **Re-parse the backlog.** Because raw messages are always kept, re-running the parser over
   unparsed rows back-fills everything the new template covers.

More samples make better drafts. From one message the suggester can't tell which details are
optional; the MTN bank receive has a stray " ." that the interest payout lacks, so a template
drafted from one fails on the other. Drafted from both, it handles both. In the app, let a draft
keep collecting similar messages and offer "redraft" when a new one fails.

User templates are tried before bundled ones, and one with the same id replaces the bundled
template, so you can fix a format a provider has changed without shipping a new build.

### When a provider rewords a message (`NearMiss.kt`)

If MTN renames "New balance:" or drops the fee line, the old template stops matching and the
message would look like a brand-new format. `NearMissFinder.closest` compares it with every stored
template sample and, when one shares most of its opening wording, returns the template id and the
words added and removed ("Looks like a changed version of mtn.receive. Now also says: your is.").
`redraft` then builds a draft from that template's old samples plus the new message, so it fits
both. Check the roles on the review screen (a reworded slot can lose its guess), then save it with
the same id: the template is replaced, its version goes up and the affected rows re-parse.

## Safety rails for a data set that keeps changing

**Your edits survive re-parsing.** A stored transaction is two halves: `ParsedTransaction` (from a
template, regenerated freely) and `UserOverrides` (category, classification, label, note,
excluded). `Reparser.plan` never receives overrides, so it cannot overwrite them. Each row records
the template id and version that produced it; rows whose template hasn't changed are skipped, and a
row whose template stops matching comes back as `Lost` with its old values rather than being deleted.
In Room: two tables keyed by message id, or override columns your re-parse `UPDATE` leaves out.

**Templates can't break each other.** Every template keeps sample messages
(`template-samples.json` for the bundled ones; store user ones alongside the template). Before
saving, `TemplateGuard.check` re-runs them all. A sample that would move to another template, or a
template failing its own samples, blocks the save; a sample matching two templates is a warning.

**Some messages are notices, not money.** A withdrawal approval request ("You have requested a
withdrawal ... authorize the transaction") and UEDCL's own token receipt are parsed so you can see
them, but their kinds (`WITHDRAWAL_REQUEST`, `BILL_RECEIPT`) are notice-only: the ledger excludes
them from totals and never asks you to review them. The money is counted from the message that
actually moved it (the "You have withdrawn" SMS, or your wallet's payment message).

**One timestamp rule.** Store the SMS arrival time for every message. `TimestampResolver` uses the
message's own date and time when it has both, borrows the arrival time for date-only messages, and
falls back to arrival when there's no date. It flags messages more than a day from arrival, times
after arrival, numeric dates that make more sense with day and month swapped, and transaction IDs
whose order disagrees with their times (some card providers do this).

## How money is counted (`Ledger.kt`)

Every transaction becomes EXPENSE, INCOME or TRANSFER (between your own accounts, counted in
neither). Fees always count as spending, even on a transfer. Decisions are made in this order,
and each carries a reason the app can show:

1. **You** set it: always wins.
2. **Transfer match**: a debit in one of your accounts and a credit of the same amount in another,
   the credit no more than 30 minutes after (5 minutes of clock skew allowed). High confidence
   when it's the only candidate and either the message names your other account or they're within
   10 minutes; otherwise it's a suggestion. Rejected pairs are never proposed again.
3. **Cash withdrawal**: a transfer to your Cash account.
4. **Own account named**: a credit whose sender is one of your accounts ("from PEARL BANK") is a
   transfer even when the debit SMS is missing. Add your own phone numbers as account aliases to
   catch sends between two of your own mobile money lines.
5. **Interest** is income.
6. **Kind defaults**: sends, merchant payments, bill payments, card purchases, airtime and bundles are
   expenses; receives are income. Notice-only kinds are never counted. Bank debits without a match, deposits from unknown accounts and card top-ups are
   flagged for review.

USD card charges on a UGX card cost their balance change, not the printed dollar amount,
because the exchange rate and fees only show in the balance. They are ordered by transaction ID
when the card's printed times are unreliable.

Totals are per currency: `Ledger.totals` refuses to add up lines in different currencies unless
you name one, and `Ledger.totalsByCurrency` gives one total for each.

## Things to check for your own provider

- **Confirm sender IDs.** A template is only trusted for the sender names in its `senderIds`.
  If your phone shows a different name, messages come back as `UNVERIFIED_SENDER` until you add
  it with `TemplateRegistry.withSenderAdded`, and please tell us so the bundled list improves.
- **Day and month.** A date like `06-07-2026` could be either way round. Each template says
  which, and `TimestampResolver` flags dates that make more sense swapped.
- **Some formats have no date or no ID.** Store the SMS arrival time with every message, and
  expect a hash of the message as the de-duplication key when there's no transaction ID.
