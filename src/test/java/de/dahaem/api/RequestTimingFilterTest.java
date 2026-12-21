package de.dahaem.api;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestTimingFilterTest {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger("timing");

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    private void run(long slowMs) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/recipes");
        request.setQueryString("q=secret");
        request.addHeader("X-Internal-Token", "token-value");
        new RequestTimingFilter(slowMs).doFilter(request, new MockHttpServletResponse(), (req, res) -> { });
    }

    @Test
    void logsMethodPathStatusAndDurationButNothingElse() throws Exception {
        run(0);
        assertEquals(1, appender.list.size());
        String line = appender.list.get(0).getFormattedMessage();
        assertTrue(line.startsWith("GET /api/recipes -> 200 in "), line);
        assertFalse(line.contains("secret") || line.contains("token-value"), line);
    }

    @Test
    void fastRequestsAreNotLoggedAndNegativeSwitchesItOff() throws Exception {
        run(60_000);
        run(-1);
        assertEquals(0, appender.list.size());
    }
}
