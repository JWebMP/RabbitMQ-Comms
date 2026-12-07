package com.jwebmp.rabbit.implementations;

import com.google.inject.Guice;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.rabbitmq.RabbitMQClient;
import io.vertx.rabbitmq.RabbitMQOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "jwebmp.rabbit.test.port", matches = "[0-9]+")
class RabbitPublishToGroupTest {
    @Test
    void routesGroupMessagesAndResumesAfterThePublisherReconnects() throws Exception {
        Vertx vertx = Vertx.vertx();
        var options = new RabbitMQOptions()
                .setHost("127.0.0.1")
                .setPort(Integer.getInteger("jwebmp.rabbit.test.port"))
                .setUser("guest")
                .setPassword("guest")
                .setReconnectAttempts(0);
        RabbitMQClient publisher = RabbitMQClient.create(vertx, options);
        RabbitMQClient subscriber = RabbitMQClient.create(vertx, options);
        String group = "__vertx_orders_" + UUID.randomUUID();
        String unrelatedGroup = group + "_other";
        String queue = group + "_queue";
        try {
            var injector = Guice.createInjector(binder -> binder.bind(RabbitMQClient.class).toInstance(publisher));
            var bridge = injector.getInstance(RabbitPublishToGroup.class);
            assertFalse(bridge.publish(group, "disconnected"));

            var pendingGroup = bridge.onAddToGroup(group);
            await(publisher.start());
            assertTrue(pendingGroup.get(10, TimeUnit.SECONDS), "Group declaration must complete on connection");
            await(subscriber.start());
            await(subscriber.queueDeclare(queue, false, true, true).mapEmpty());
            await(subscriber.queueBind(queue, group, ""));

            var messages = new LinkedBlockingQueue<String>();
            var consumer = await(subscriber.basicConsumer(queue));
            consumer.handler(message -> messages.add(message.body().toString()));

            assertTrue(bridge.publish(group, "{\"status\":\"accepted\"}"));
            assertEquals("{\"status\":\"accepted\"}", messages.poll(10, TimeUnit.SECONDS));
            assertTrue(bridge.publish(unrelatedGroup, "other group"));
            assertNull(messages.poll(200, TimeUnit.MILLISECONDS), "An unrelated exchange must not reach this group");

            await(publisher.stop());
            assertFalse(bridge.publish(group, "disconnected"));
            await(publisher.start());
            assertTrue(bridge.publish(group, "{\"status\":\"shipped\"}"));
            assertEquals("{\"status\":\"shipped\"}", messages.poll(10, TimeUnit.SECONDS));

            assertTrue(bridge.onRemoveFromGroup(group).get(10, TimeUnit.SECONDS));
            assertTrue(bridge.onRemoveFromGroup(unrelatedGroup).get(10, TimeUnit.SECONDS));
            await(consumer.cancel());
        } finally {
            try {
                await(Future.all(publisher.stop(), subscriber.stop()).mapEmpty());
            } finally {
                await(vertx.close());
            }
        }
    }

    private static <T> T await(Future<T> operation) throws Exception {
        return operation.toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
}
