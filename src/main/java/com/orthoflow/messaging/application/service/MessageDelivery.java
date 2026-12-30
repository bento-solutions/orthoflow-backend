package com.orthoflow.messaging.application.service;

import com.orthoflow.messaging.application.port.ChannelSender;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.messaging.domain.model.MessageStatus;
import com.orthoflow.messaging.domain.model.OutboxMessage;
import com.orthoflow.messaging.infrastructure.MessagingProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * Whether a message put in the outbox can leave this server. Queuing always works, even for a
 * channel the operator never switched on (the sender cancels it later), so a queued message alone
 * is no reason to tell anyone that the patient has been contacted.
 */
@Service
@RequiredArgsConstructor
public class MessageDelivery {

    private final List<ChannelSender> senders;
    private final MessagingProperties properties;

    /** The channel the message goes out on, or empty when nothing will be sent. */
    public Optional<MessageChannel> channelOf(Optional<OutboxMessage> message) {
        return message
                .filter(m -> m.getStatus() != MessageStatus.CANCELLED && m.getStatus() != MessageStatus.FAILED)
                .map(OutboxMessage::getChannel)
                .filter(this::isOpen);
    }

    private boolean isOpen(MessageChannel channel) {
        return properties.getSender().isEnabled()
                && senders.stream().anyMatch(s -> s.channel() == channel && s.enabled());
    }
}
