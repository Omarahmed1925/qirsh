package com.qirsh.service;

import org.springframework.test.context.TestPropertySource;

import com.qirsh.IntegrationTest;

@IntegrationTest
@TestPropertySource(properties = "KAFKA_SERVERS=127.0.0.1:1")
class KafkaClosedPortTest extends KafkaUnavailableTestSupport {
}
