package com.garmin.analytics.chat.service;

import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.Conversation;
import com.garmin.analytics.chat.model.HistoryPage;
import java.util.List;
import java.util.UUID;

/** Chat entry point for an owned conversation. */
public interface GarminChatService {
  Conversation create(UUID owner);
  List<Conversation> list(UUID owner);
  HistoryPage history(UUID owner, UUID conversationId, long before, int limit);
  void delete(UUID owner, UUID conversationId);
  ChatAnswer answer(UUID owner, UUID conversationId, String question);
}
