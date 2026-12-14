# Using sms-money-parser-library in an Android app

These files show the pieces an expense or budgeting app needs. They're snippets to copy, not a
buildable app: drop them into your own project and adjust package names.

| File | What it shows |
|---|---|
| [`build.gradle.kts`](build.gradle.kts) | Adding the library from JitPack |
| [`AndroidManifest.xml`](AndroidManifest.xml) | The permission and the receiver |
| [`SmsPermission.kt`](SmsPermission.kt) | Asking for `RECEIVE_SMS` / `READ_SMS` with an explanation first |
| [`IncomingSmsReceiver.kt`](IncomingSmsReceiver.kt) | Parsing each new message as it arrives |
| [`InboxImport.kt`](InboxImport.kt) | One-off import of messages already in the inbox |
| [`TransactionIntake.kt`](TransactionIntake.kt) | Sender trust, replay checks and the review inbox in one place |

Everything runs on the phone. The library makes no network calls, so no SMS ever leaves the
device unless your own app sends it somewhere.

Before you publish on Google Play, read [the SMS permission guide](../../docs/google-play-sms-policy.md).
Play only allows SMS permissions for a short list of uses, and you have to fill in a
declaration form.
