package dev.alvihn.smsparser

import java.time.Instant

/** The test messages were received in Kampala; resolve them there whatever the machine's zone. */
internal fun resolveInKampala(t: ParsedTransaction, receivedAt: Instant) =
    TimestampResolver.resolve(t, receivedAt, TimestampResolver.KAMPALA)
