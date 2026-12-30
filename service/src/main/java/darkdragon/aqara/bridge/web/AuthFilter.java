package darkdragon.aqara.bridge.web;

import darkdragon.aqara.bridge.config.BridgeProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.Set;

@Component
public class AuthFilter implements WebFilter {

    // Protect alternate paths WebFlux can decode or strip matrix parameters from.
    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/health", "/actuator", "/actuator/health", "/actuator/info"
    );

    private final BridgeProperties bridgeProperties;

    public AuthFilter(BridgeProperties bridgeProperties) {
        this.bridgeProperties = bridgeProperties;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (PUBLIC_PATHS.contains(exchange.getRequest().getPath().pathWithinApplication().value())) {
            return chain.filter(exchange);
        }

        var authorization = exchange.getRequest().getHeaders().get(HttpHeaders.AUTHORIZATION);
        String expected = "Bearer " + bridgeProperties.getBridgeToken();
        if (authorization != null && authorization.size() == 1 && expected.equals(authorization.get(0))) {
            return chain.filter(exchange);
        }

        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        return exchange.getResponse().setComplete();
    }
}
