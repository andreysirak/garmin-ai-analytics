package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.Conversation;
import com.garmin.analytics.chat.model.HistoryPage;
import com.garmin.analytics.chat.model.HistoryPage.Turn;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GarminChatServiceImpl implements GarminChatService {
  private final ChatClient chatClient;
  private final SessionService sessions;

  public GarminChatServiceImpl(ChatClient garminChatClient, SessionService sessions) {
    this.chatClient = garminChatClient;
    this.sessions = sessions;
  }

  @Override
  public Conversation create(UUID ownerId) {
    var session = sessions.create(CreateSessionRequest.builder()
        .metadata(SessionAttributes.PRINCIPAL_NAME, ownerId.toString()).build());
    return conversation(session, List.of());
  }

  @Override
  public List<Conversation> list(UUID ownerId) {
    return sessions.findByMetadata(SessionAttributes.PRINCIPAL_NAME, ownerId.toString()).stream()
        .map(session -> conversation(session, sessions.getEvents(session.id())))
        .sorted(Comparator.comparing(Conversation::updatedAt).reversed()
            .thenComparing(Conversation::id))
        .toList();
  }

  @Override
  public HistoryPage history(UUID ownerId, UUID conversationId, long before, int limit) {
    requireOwner(ownerId, conversationId);
    var events = sessions.getEvents(conversationId.toString());
    var turns = new ArrayList<Turn>();
    for (int i = 0; i < events.size(); i++) {
      var event = events.get(i);
      if (!event.hasMessage() || event.isSynthetic()) {
        continue;
      }
      if (event.getMessage() instanceof UserMessage user) {
        turns.add(new Turn(i + 1L, user.getText(), null));
      } else if (event.getMessage() instanceof AssistantMessage assistant
          && !assistant.hasToolCalls() && assistant.getText() != null
          && !assistant.getText().isBlank() && !turns.isEmpty()) {
        var turn = turns.getLast();
        turns.set(turns.size() - 1, new Turn(turn.sequence(), turn.question(), assistant.getText()));
      }
    }
    var earlier = turns.stream().filter(turn -> turn.sequence() < before).toList();
    int start = Math.max(0, earlier.size() - limit);
    return new HistoryPage(earlier.subList(start, earlier.size()),
        start > 0 ? earlier.get(start).sequence() : null, false);
  }

  @Override
  public void delete(UUID ownerId, UUID conversationId) {
    requireOwner(ownerId, conversationId);
    sessions.delete(conversationId.toString());
  }

  @Override
  @Transactional(propagation = Propagation.NEVER)
  public ChatAnswer answer(UUID ownerId, UUID conversationId, String question) {
    requireOwner(ownerId, conversationId);
    var response = chatClient.prompt()
        .advisors(SessionAdvisors.session(conversationId.toString()))
        .user(question)
        .call()
        .chatResponse();
    if (response == null || response.getResults().size() != 1) {
      throw new IllegalStateException("Expected one assistant answer");
    }
    var result = response.getResult();
    String reason = result.getMetadata().getFinishReason();
    String answer = result.getOutput().getText();
    if (answer == null || answer.isBlank() || result.getOutput().hasToolCalls()
        || ToolCallLimitExceededException.FINISH_REASON.equals(reason)
        || ToolExecutionResult.FINISH_REASON.equals(reason)) {
      throw new IllegalStateException("Missing final answer");
    }
    return new ChatAnswer(answer, null, null);
  }

  private Session requireOwner(UUID ownerId, UUID conversationId) {
    var session = sessions.findById(conversationId.toString());
    if (session == null || !ownerId.toString().equals(SessionAttributes.principalName(session))) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Chat unavailable for this session.");
    }
    return session;
  }

  private Conversation conversation(Session session, List<SessionEvent> events) {
    String title = "New chat";
    Instant updatedAt = session.createdAt();
    boolean titled = false;
    for (var event : events) {
      if (!event.hasMessage() || event.isSynthetic()) {
        continue;
      }
      if (!titled && event.getMessage() instanceof UserMessage user) {
        title = user.getText().trim().codePoints().limit(64)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString();
        titled = true;
      }
      updatedAt = event.getTimestamp();
    }
    return new Conversation(UUID.fromString(session.id()), title, session.createdAt(), updatedAt);
  }
}
