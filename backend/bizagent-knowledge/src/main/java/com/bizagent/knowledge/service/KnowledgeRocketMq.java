package com.bizagent.knowledge.service;

import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.SimpleConsumer;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.apache.rocketmq.client.apis.producer.Producer;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** RocketMQ 5 Proxy 的薄适配器，延迟启动以便 Broker 不可用时仍可接收上传。 */
final class KnowledgeRocketMq implements AutoCloseable {
    static final String INGEST = "BizAgentKnowledgeIngest";
    static final String DEAD = "BizAgentKnowledgeIngestDead";
    private final ClientServiceProvider sdk = ClientServiceProvider.loadService();
    private final ClientConfiguration config;
    private Producer producer;
    private SimpleConsumer consumer;

    KnowledgeRocketMq(String endpoint) {
        config = ClientConfiguration.newBuilder().setEndpoints(endpoint).enableSsl(false)
                .setRequestTimeout(Duration.ofSeconds(5)).setMaxStartupAttempts(1).build();
    }

    /** 每次中继最多调用 SDK 一次，重试节奏由持久化 Outbox 控制。 */
    void send(String id, boolean dead) throws ClientException {
        if (producer == null) producer = sdk.newProducerBuilder().setClientConfiguration(config)
                .setTopics(INGEST, DEAD).setMaxAttempts(1).build();
        String topic = dead ? DEAD : INGEST;
        var message = sdk.newMessageBuilder().setTopic(topic).setKeys(id).setBody(id.getBytes(StandardCharsets.US_ASCII)).build();
        producer.send(message);
    }

    /** 一个工作者每次只领取一个消息，业务状态提交后才返回 ACK。 */
    List<MessageView> receive() throws ClientException {
        if (consumer == null) consumer = sdk.newSimpleConsumerBuilder().setClientConfiguration(config)
                .setConsumerGroup("BizAgentKnowledgeWorker").setAwaitDuration(Duration.ofSeconds(5))
                .setSubscriptionExpressions(Map.of(INGEST, FilterExpression.SUB_ALL)).build();
        return consumer.receive(1, Duration.ofSeconds(90));
    }

    void ack(MessageView received) throws ClientException { consumer.ack(received); }

    /** 严格校验消息字节。租户、文件与权限从未进入正文。 */
    static String eventId(MessageView received) {
        var body = received.getBody().asReadOnlyBuffer();
        if (body.remaining() != 36) return null;
        byte[] bytes = new byte[36];
        body.get(bytes);
        String id = new String(bytes, StandardCharsets.US_ASCII);
        return id.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}") ? id : null;
    }

    @Override
    public void close() {
        closeClient(consumer);
        closeClient(producer);
    }

    private void closeClient(Closeable client) {
        if (client == null) return;
        try { client.close(); } catch (IOException ignored) { /* 重启后按持久化任务恢复。 */ }
    }
}
