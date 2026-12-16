package com.rerag.service.ingest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the HTTP parser adapter only when parser settings are present. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ParserProperties.class)
public class ParserClientConfig {

    @Bean
    @ConditionalOnMissingBean(ParserClient.class)
    @ConditionalOnProperty(prefix = "rerag.parser", name = {"base-url", "token"})
    public ParserClient parserClient(ParserProperties properties) {
        return new HttpParserClient(properties.baseUrl(), properties.token(),
                properties.connectTimeout(), properties.readTimeout());
    }
}
