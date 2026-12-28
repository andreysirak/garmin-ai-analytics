package com.garmin.analytics.chat.service;

import com.garmin.analytics.chat.model.Conversation;
import com.garmin.analytics.chat.model.HistoryPage;
import com.garmin.analytics.chat.repository.ConversationRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.SessionService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(transactionManager = "chatTransactionManager")
public class ConversationService {
  private final ConversationRepository repository;
  private final SessionService sessions;

  public ConversationService(ConversationRepository repository, SessionService sessions) {
    this.repository = repository;
    this.sessions = sessions;
  }

  public Conversation create(UUID owner) {
    UUID id = UUID.randomUUID();
    sessions.create(CreateSessionRequest.builder().id(id.toString()).build());
    return repository.create(owner, id);
  }

  public List<Conversation> list(UUID owner) {
    return repository.list(owner);
  }

  public HistoryPage history(UUID owner, UUID id, long before, int limit) {
    requireOwned(owner, id);
    var turns = repository.history(id, before, limit + 1);
    boolean more = turns.size() > limit;
    var page = more ? turns.subList(0, limit) : turns;
    return new HistoryPage(page.reversed(), more ? page.getLast().sequence() : null,
        repository.busy(id));
  }

  public void delete(UUID owner, UUID id) {
    requireIdle(owner, id);
    sessions.delete(id.toString());
  }

  public void begin(UUID owner, UUID id, UUID requestId) {
    requireIdle(owner, id);
    if (!repository.start(id, requestId)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "Request already submitted. Reload history to check the result.");
    }
  }

  public void complete(UUID id, UUID requestId) {
    repository.complete(id, requestId);
  }

  public void fail(UUID id, UUID requestId) {
    repository.discardIncomplete(id, requestId);
  }

  private void requireOwned(UUID owner, UUID id) {
    if (!repository.lockOwned(owner, id)) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Chat unavailable for this session.");
    }
  }

  private void requireIdle(UUID owner, UUID id) {
    requireOwned(owner, id);
    if (repository.busy(id)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "A request is still pending. Reload history before continuing.");
    }
  }
}
