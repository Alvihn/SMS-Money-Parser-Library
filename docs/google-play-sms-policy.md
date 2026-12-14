# Google Play and SMS permissions

Google Play restricts `READ_SMS` and `RECEIVE_SMS`. Normally only an app set as the phone's
default SMS app may request them. Play lists a few exceptions, and one of them covers what
this library is for.

This is a summary to help you plan, written from Google's policy page as it read in
December 2026. The policy itself decides; read it before you submit:
[Use of SMS or Call Log permission groups](https://support.google.com/googleplay/android-developer/answer/10208820).

## The exception that applies

The policy lists **SMS-based money management** (apps that "track and manage budget") as a
permitted use for `READ_SMS`, `RECEIVE_SMS`, `RECEIVE_MMS` and `RECEIVE_WAP_PUSH`, without
being the default SMS app. A budgeting or expense app built on this library fits there, as
long as reading payment messages is a core feature of the app and not a side feature.

## What Play asks of you

- **Declare the permissions** in Play Console with the Permissions Declaration Form, and
  submit it again whenever the way you use them changes.
- **Explain before asking.** Play's User Data policy requires a prominent disclosure and
  consent before the system prompt. [`SmsPermission.kt`](../examples/android/SmsPermission.kt)
  shows one way.
- **Have a privacy policy** that says what you read and what you do with it.
- **Don't take non-financial messages.** The policy says budgeting apps "may not exfiltrate
  or share non-financial or personal SMS history". Messages the parser returns as `Unparsed`
  with `UNKNOWN_SENDER` and `looksFinancial = false` are ordinary SMS: drop them.
- **Never sell the data**, directly or through an SDK.

## How the library helps

- It runs on the phone and makes no network calls, so nothing is uploaded unless your app
  uploads it.
- It separates money messages from everything else: `Parsed` and `looksFinancial` tell you
  what's financial, so you can keep only that.
- Its output is structured (amount, date, counterparty), so you can store the transaction and
  discard the message text if you don't need it.

## If you only need a one-time code

For reading a verification code, Play points to the SMS Retriever API and the SMS User
Consent API instead, which need no SMS permission. This library isn't meant for that.
