package com.streamhub.gateway;

import java.net.URI;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "streamhub.copilot.enabled", havingValue = "true")
class CopilotRoutes {
    private static final Set<String> PATHS = Set.of("/api/v1/live/chat", "/api/v1/live/chat/stream");

    @Bean
    RouteLocator liveCopilot(RouteLocatorBuilder builder, @Value("${streamhub.copilot.uri}") URI uri) {
        if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !uri.getPath().isEmpty()) {
            throw new IllegalArgumentException("Configure an HTTP(S) origin without a path");
        }
        return builder.routes()
                .route("live-copilot", r -> r.order(-10)
                        .predicate(exchange -> HttpMethod.POST.equals(exchange.getRequest().getMethod())
                                && PATHS.contains(exchange.getRequest().getURI().getRawPath()))
                        .metadata("connect-timeout", 3000)
                        .metadata("response-timeout", 60000)
                        .uri(uri.toString()))
                .build();
    }
}
