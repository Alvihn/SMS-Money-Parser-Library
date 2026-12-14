package dev.alvihn.smsparser;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** The README's Java example, kept compiling. */
class JavaInteropTest {

    @Test
    void parsesFromJava() {
        SmsParser parser = SmsParser.forCountries("KE");
        ParseResult result = parser.parse("MPESA",
                "TLA1B2C3D4 Confirmed.You have received Ksh1,500.00 from JOHN KAMAU 0722***712 on 14/3/26 at 9:41 AM New M-PESA balance is Ksh3,250.50.");

        ParseResult.Parsed parsed = assertInstanceOf(ParseResult.Parsed.class, result);
        ParsedTransaction t = parsed.getTransaction();
        assertEquals(0, new BigDecimal("1500.00").compareTo(t.getAmount()));
        assertEquals("KES", t.getCurrency());
        assertEquals("0722***712", t.getCounterpartyRef());
    }

    @Test
    void replayCheckAndTimesFromJava() {
        SmsParser parser = SmsParser.defaultParser();
        ParsedTransaction t = ((ParseResult.Parsed) parser.parse("MPESA",
                "TLA1B2C3D4 Confirmed.You have received Ksh1,500.00 from JOHN KAMAU 0722***712 on 14/3/26 at 9:41 AM New M-PESA balance is Ksh3,250.50.")).getTransaction();
        java.time.Instant at = java.time.Instant.parse("2026-03-14T06:42:00Z");
        ReplayCheck check = new ReplayCheck();
        java.util.List<ReplayCheck.Seen> seen = java.util.List.of(ReplayCheck.Seen.of(t, at));
        assertEquals(ReplayCheck.Signal.EXACT_DUPLICATE, check.check(t, at, seen).get(0).getSignal());
        assertEquals(TimeSource.MESSAGE, TimestampResolver.resolve(t, at, java.time.ZoneId.of("Africa/Nairobi")).getSource());
        assertEquals(0, TemplateRegistry.load().getUser().size());
    }

    @Test
    void defaultParserIsReachableFromJava() {
        assertEquals(SmsParser.defaultParser().getTemplates().size(), SmsParser.fromClasspath("/parser-templates.json").getTemplates().size());
    }
}
