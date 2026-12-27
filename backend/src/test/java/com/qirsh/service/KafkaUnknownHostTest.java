package com.qirsh.service;

import org.springframework.test.context.TestPropertySource;

import com.qirsh.IntegrationTest;

/** The ".invalid" ending is reserved, so this name never exists. */
@IntegrationTest
@TestPropertySource(properties = "KAFKA_SERVERS=kafka.invalid:9092")
class KafkaUnknownHostTest extends KafkaUnavailableTestSupport {
}
