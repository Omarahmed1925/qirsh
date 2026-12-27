package com.qirsh.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.StringUtils;

import com.qirsh.config.TransferEventPublisherConfig.KafkaServersAreSet;
import com.qirsh.service.TransferEventPublisher;

/** Without KAFKA_SERVERS there is no publisher, so nothing ever connects to Kafka. */
@Configuration
@Conditional(KafkaServersAreSet.class)
public class TransferEventPublisherConfig {

    @Bean
    TransferEventPublisher transferEventPublisher(JdbcClient db, PlatformTransactionManager transactions,
            KafkaTemplate<String, String> kafka) {
        return new TransferEventPublisher(db, transactions, kafka);
    }

    /** Replaces Spring's default, which logs the whole event every time sending fails. */
    @Bean
    ProducerListener<Object, Object> silentProducerListener() {
        return new ProducerListener<>() {
        };
    }

    /** Not {@code @ConditionalOnProperty}: it counts an empty value as set. */
    static class KafkaServersAreSet implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return StringUtils.hasText(context.getEnvironment().getProperty("spring.kafka.bootstrap-servers"));
        }
    }
}
