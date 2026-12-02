package com.fraud.platform.customer_service.outbox;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class RabbitConfig {

    public static final String EVENTS_EXCHANGE = "fraud.events";

    @Bean
    TopicExchange fraudEvents() {
        return new TopicExchange(EVENTS_EXCHANGE, true, false);   // durable, sans suppression automatique
    }
}