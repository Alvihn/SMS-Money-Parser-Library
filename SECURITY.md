# Security

## Reporting a problem

If you find a way to make the parser trust a message it shouldn't (a forged sender, a
replayed or edited message, a template that matches look-alike text), please report it
privately through GitHub's **Report a vulnerability** button on the Security tab rather than
in a public issue. Include anonymised messages only.

You can expect a first reply within a week.

## What the parser does and doesn't protect against

The parser runs entirely on the device. It makes no network calls and sends no message
anywhere.

It helps with:

- **Forged senders.** Only templates whose `senderIds` match the message's sender return
  `Parsed`. A matching message from anyone else comes back as `UNVERIFIED_SENDER`, flagged
  when the sender is an ordinary phone number.
- **Replays and edits.** `ReplayCheck` flags exact duplicates, reused transaction IDs, old or
  future-dated messages, and balances that don't follow from the previous message.

It can't help with:

- **Sender ID spoofing at the network level.** In some countries attackers can send SMS that
  show a real provider's sender name. Treat a parsed message as a record of what the user was
  told, not proof that money moved. Never release goods or credit on an SMS alone.
- **A compromised phone.** Anything that can write to the SMS inbox can plant messages.

## Supported versions

Only the latest release gets fixes.
