package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.netty.channel.ChannelOption;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.json.Jackson2JsonEncoder;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.sunbird.serve.identity.api.IdentityException;
import org.sunbird.serve.identity.api.IdentityOperationException;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** Reads and writes User records in the user registry (Serve RC). */
public class RcUserClient {

    private static final String ENTITY = "Users";

    private final WebClient webClient;
    private final RcWindowedFetcher fetcher;

    public RcUserClient(String baseUrl, String fetchStart, int fetchWindowSize, int fetchMaxRequests) {
        this(baseUrl, fetchStart, fetchWindowSize, fetchMaxRequests, false);
    }

    /**
     * @param wiretap true logs every request and response body at DEBUG (names, email, mobile).
     *                Off by default; enable only for short, controlled diagnosis.
     */
    public RcUserClient(String baseUrl, String fetchStart, int fetchWindowSize, int fetchMaxRequests, boolean wiretap) {
        this(buildWebClient(baseUrl, wiretap), fetchStart, fetchWindowSize, fetchMaxRequests);
    }

    RcUserClient(WebClient webClient, String fetchStart, int fetchWindowSize, int fetchMaxRequests) {
        this.webClient = webClient;
        this.fetcher = new RcWindowedFetcher(webClient, fetchStart, fetchWindowSize, fetchMaxRequests);
    }

    private static WebClient buildWebClient(String baseUrl, boolean wiretap) {
        // Connection pool: max 20 connections, pending queue max 100
        ConnectionProvider provider = ConnectionProvider.builder("identity-rc-pool")
                .maxConnections(20)
                .pendingAcquireMaxCount(100)
                .pendingAcquireTimeout(Duration.ofSeconds(30))
                .build();

        HttpClient httpClient = HttpClient.create(provider)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10000)
                .responseTimeout(Duration.ofSeconds(60))
                .wiretap(wiretap);

        // RC rejects null fields: omit nulls when serialising requests
        ObjectMapper rcObjectMapper = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);

        ExchangeStrategies strategies = ExchangeStrategies.builder()
                .codecs(configurer -> configurer.defaultCodecs()
                        .jackson2JsonEncoder(new Jackson2JsonEncoder(rcObjectMapper)))
                .build();

        return WebClient.builder()
                .baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .exchangeStrategies(strategies)
                .build();
    }

    /** Empty if the registry answers 404 or with an empty body. */
    public Optional<JsonNode> get(String userId) {
        try {
            JsonNode node = webClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/" + ENTITY + "/{id}").build(userId))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block();
            return Optional.ofNullable(node);
        } catch (WebClientResponseException.NotFound e) {
            return Optional.empty();
        } catch (RuntimeException e) {
            throw wrap("read", e);
        }
    }

    /** @return the new User's osid, or null if the response did not contain one */
    public String create(ObjectNode body) {
        try {
            JsonNode response = webClient.post()
                    .uri("/" + ENTITY)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block();
            JsonNode osid = response == null ? null : response.path("result").path(ENTITY).path("osid");
            return osid == null || osid.isMissingNode() || osid.isNull() ? null : osid.asText();
        } catch (RuntimeException e) {
            throw wrap("create", e);
        }
    }

    public void update(String userId, ObjectNode body) {
        try {
            webClient.put()
                    .uri(uriBuilder -> uriBuilder.path("/" + ENTITY + "/{id}").build(userId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .toBodilessEntity()
                    .block();
        } catch (RuntimeException e) {
            throw wrap("update", e);
        }
    }

    public void delete(String userId) {
        try {
            webClient.delete()
                    .uri(uriBuilder -> uriBuilder.path("/" + ENTITY + "/{id}").build(userId))
                    .retrieve()
                    .toBodilessEntity()
                    .block();
        } catch (RuntimeException e) {
            throw wrap("delete", e);
        }
    }

    /** Every User, read in date windows because the registry caps a response at 2000 records. */
    public List<JsonNode> fetchAll() {
        return fetcher.fetchAll(ENTITY);
    }

    private static RuntimeException wrap(String what, RuntimeException e) {
        if (e instanceof IdentityException) {
            return e;
        }
        if (e instanceof WebClientResponseException w) {
            return new IdentityOperationException(w.getStatusCode().value(), "User registry " + what + " failed: " + w.getMessage(), w);
        }
        return new IdentityOperationException(500, "User registry " + what + " failed: " + e.getMessage(), e);
    }
}
