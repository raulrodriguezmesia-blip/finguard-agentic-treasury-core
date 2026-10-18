package com.airwallex.finguard;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jinitializer.Initializable;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.web.client.RestClient;

@SpringBootApplication
@EnableJpaAuditing
public class FinGuardApplication {
    public static void main(String[] args) {
        SpringApplication.run(FinGuardApplication.class, args);
    }

    @Bean
    public RestClient airwallexClient() {
        return RestClient.builder()
            .baseUrl(System.getenv().getOrDefault("AIRWALLEX_API_BASE_URL", "https://api.sandbox.airwallex.com"))
            .build();
    }
}
