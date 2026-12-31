package io.github.sanducc.attendance.config;

import static io.github.sanducc.attendance.support.JobTriggerTestTokens.AUDIENCE;
import static io.github.sanducc.attendance.support.JobTriggerTestTokens.SERVICE_ACCOUNT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.sanducc.attendance.support.JobTriggerTestTokens;
import io.github.sanducc.attendance.support.MutableClock;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * The production way to get the signing keys (a JWK set over HTTP, see {@link JobTriggerTokens#jwkSetDecoder}),
 * against a local server instead of Google's. The claim checks are in {@link JobTriggerTokensTest}.
 */
class JobTriggerJwkSetTest {

    private static final JobTriggerTestTokens TOKENS = JobTriggerTestTokens.generate();
    private static final JobTriggerTestTokens OTHER_KEY = JobTriggerTestTokens.generate();

    private final MutableClock clock = new MutableClock();
    private final Instant now = clock.instant();
    private final AtomicInteger fetches = new AtomicInteger();
    private volatile String jwkSet = TOKENS.publicJwkSet();
    private volatile int status = 200;
    private HttpServer server;
    private JwtDecoder decoder;

    @BeforeEach
    void startKeyServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/certs", exchange -> {
            fetches.incrementAndGet();
            byte[] body = jwkSet.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        URI certs = URI.create("http://" + server.getAddress().getAddress().getHostAddress() + ":"
                + server.getAddress().getPort() + "/certs");
        decoder = JobTriggerTokens.withValidation(JobTriggerTokens.jwkSetDecoder(certs), AUDIENCE, SERVICE_ACCOUNT,
                clock);
    }

    @AfterEach
    void stopKeyServer() {
        server.stop(0);
    }

    @Test
    void fetchesTheKeysOnFirstUseAndCachesThem() {
        assertThat(fetches).hasValue(0);

        assertThat(decoder.decode(TOKENS.valid(now)).getClaimAsString("email")).isEqualTo(SERVICE_ACCOUNT);
        assertThat(decoder.decode(TOKENS.valid(now))).isNotNull();

        assertThat(fetches).hasValue(1);
    }

    @Test
    void picksUpARotatedKey() {
        decoder.decode(TOKENS.valid(now));
        jwkSet = OTHER_KEY.publicJwkSet();

        assertThat(decoder.decode(OTHER_KEY.valid(now))).isNotNull();
    }

    @Test
    void rejectsUnknownKeysAndOtherAlgorithms() {
        assertThatThrownBy(() -> decoder.decode(OTHER_KEY.valid(now))).isInstanceOf(BadJwtException.class);
        assertThatThrownBy(() -> decoder.decode(JobTriggerTestTokens.hmacSigned(now)))
                .isInstanceOf(BadJwtException.class);
        assertThatThrownBy(() -> decoder.decode(JobTriggerTestTokens.unsigned(now)))
                .isInstanceOf(BadJwtException.class);
    }

    @Test
    void unavailableKeysAreAServerProblemNotABadToken() {
        status = 503;

        assertThatThrownBy(() -> decoder.decode(TOKENS.valid(now)))
                .isInstanceOf(JwtException.class)
                .isNotInstanceOf(BadJwtException.class);
    }
}
