package org.wwss.msm.ui.terminal;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommandParserTest {
    @Test
    void parsesCommandAndArgs() {
        CommandParser.ParsedCommand command = CommandParser.parse("  start   3 ");
        assertEquals("start", command.name());
        assertEquals(List.of("3"), command.args());
    }

    @Test
    void lowercasesCommandAndSupportsQuotes() {
        CommandParser.ParsedCommand command = CommandParser.parse("ATTACH \"my server\"");
        assertEquals("attach", command.name());
        assertEquals(List.of("my server"), command.args());
    }

    @Test
    void emptyLineParsesToEmptyCommand() {
        assertEquals("", CommandParser.parse("   ").name());
        assertEquals("", CommandParser.parse(null).name());
    }
}
