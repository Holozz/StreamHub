package com.streamhub.live;

import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.listener.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class RoomSubscriptionsTest {
    @Test void onlyOccupiedRoomsAreSubscribedAndRejoinCancelsRemoval() {
        var container=mock(RedisMessageListenerContainer.class); when(container.isListening()).thenReturn(true);
        var listener=mock(RedisRoomEventListener.class);
        @SuppressWarnings("unchecked") ObjectProvider<RedisRoomEventListener> provider=mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(listener);
        var subscriptions=new RoomSubscriptions(container,provider,"events","room",0,new SimpleMeterRegistry());
        subscriptions.retain(10);subscriptions.retain(10);subscriptions.release(10);subscriptions.removeIdle();
        verify(container,times(1)).addMessageListener(listener,new ChannelTopic("events:{10}"));
        verify(container,never()).removeMessageListener(eq(listener),any(ChannelTopic.class));
        subscriptions.release(10);subscriptions.retain(10);subscriptions.removeIdle();
        verify(container,never()).removeMessageListener(eq(listener),any(ChannelTopic.class));
        subscriptions.release(10);subscriptions.removeIdle();
        verify(container).removeMessageListener(listener,new ChannelTopic("events:{10}"));
    }
}
