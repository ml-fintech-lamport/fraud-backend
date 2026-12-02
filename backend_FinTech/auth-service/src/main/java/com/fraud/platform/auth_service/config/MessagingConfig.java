package com.fraud.platform.auth_service.config;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class MessagingConfig {

    public static final String EXCHANGE = "fraud.events";

    /** Durable, topic. Doit rester identique à la définition de l'équipe (topologie RabbitMQ). */
    @Bean
    TopicExchange fraudEventsExchange() {
        return new TopicExchange(EXCHANGE, true, false);
    }
}