package com.garmin.analytics.chat.service;

import com.garmin.analytics.chat.model.ChatAnswer;
import java.util.UUID;

/** Chat entry point for an owned conversation. */
public interface GarminChatService {
  ChatAnswer answer(UUID owner, UUID conversation, UUID requestId, String question);
}
