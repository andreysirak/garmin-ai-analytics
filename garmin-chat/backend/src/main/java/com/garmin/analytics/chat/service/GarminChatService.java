package com.garmin.analytics.chat.service;

import com.garmin.analytics.chat.model.ChatAnswer;
import java.util.UUID;

/** Chat entry point for a single user question. */
public interface GarminChatService {

  ChatAnswer answer(String question);

  ChatAnswer answer(UUID owner, UUID conversation, UUID requestId, String question);
}
