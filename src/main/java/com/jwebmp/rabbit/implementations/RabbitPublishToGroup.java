package com.jwebmp.rabbit.implementations;

import com.guicedee.client.services.websocket.GuicedWebSocketOnAddToGroup;
import com.guicedee.client.services.websocket.GuicedWebSocketOnPublish;
import com.guicedee.client.services.websocket.GuicedWebSocketOnRemoveFromGroup;
import io.vertx.core.buffer.Buffer;
import io.vertx.rabbitmq.RabbitMQClient;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import lombok.extern.java.Log;

import io.vertx.core.Future;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

@Log
@Singleton
public class RabbitPublishToGroup
        implements GuicedWebSocketOnAddToGroup<RabbitPublishToGroup>,
                GuicedWebSocketOnRemoveFromGroup<RabbitPublishToGroup>,
                GuicedWebSocketOnPublish<RabbitPublishToGroup> {

    @Inject
    private RabbitMQClient client;

    @Inject
    void setup() {
        if (client.isConnected()) {
            declare("Everyone").onFailure(error -> log.log(Level.WARNING, "Could not declare Everyone", error));
        }
        client.addConnectionEstablishedCallback(ready -> declare("Everyone").onComplete(ready));
    }

    private Future<Void> declare(String groupName) {
        boolean temporary = groupName.startsWith("__vertx");
        return client.exchangeDeclare(groupName, "fanout", !temporary, temporary);
    }

    @Override
    public CompletableFuture<Boolean> onAddToGroup(String groupName) {
        if (!client.isConnected()) {
            var result = new CompletableFuture<Boolean>();
            client.addConnectionEstablishedCallback(ready -> declare(groupName).onComplete(declared -> {
                result.complete(declared.succeeded());
                ready.handle(declared);
            }));
            return result;
        }
        return declare(groupName).map(true).otherwise(false).toCompletionStage().toCompletableFuture();
    }

    @Override
    public boolean publish(String groupName, String message) {
        if (!client.isConnected()) return false;
        try {
            return declare(groupName).compose(ignored -> client.basicPublish(groupName, "", Buffer.buffer(message)))
                    .map(true).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception failure) {
            log.log(Level.WARNING, "Could not publish to group [" + groupName + "]", failure);
            return false;
        }
    }

    @Override
    public CompletableFuture<Boolean> onRemoveFromGroup(String groupName) {
        if (!groupName.startsWith("__vertx")) return CompletableFuture.completedFuture(true);
        return client.exchangeDelete(groupName).map(true).otherwise(false).toCompletionStage().toCompletableFuture();
    }
}
