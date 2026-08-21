package com.aquarius.terminal.logback;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import com.aquarius.event.console.ConsoleLogEvent;

import static com.aquarius.Globals.EVENT_BUS;

public class TerminalConsoleAppender extends ConsoleAppender<ILoggingEvent> {
    @Override
    protected void append(ILoggingEvent event) {
        var ansi = new String(this.encoder.encode(event));
        EVENT_BUS.post(new ConsoleLogEvent(event, ansi));
    }
}
