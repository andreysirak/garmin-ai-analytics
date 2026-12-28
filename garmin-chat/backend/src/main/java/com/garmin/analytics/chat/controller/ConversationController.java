package com.garmin.analytics.chat.controller;

import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.Conversation;
import com.garmin.analytics.chat.model.HistoryPage;
import com.garmin.analytics.chat.service.ConversationService;
import com.garmin.analytics.chat.service.GarminChatService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/conversations")
public class ConversationController {
  private static final String OWNER = "chatOwner";
  private final ConversationService conversations;
  private final GarminChatService chat;

  public ConversationController(ConversationService conversations, GarminChatService chat) {
    this.conversations = conversations;
    this.chat = chat;
  }

  @ModelAttribute
  void preventCaching(HttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store");
  }

  @GetMapping
  public List<Conversation> list(HttpServletRequest request) {
    if (request.getSession(false) == null && request.getRequestedSessionId() == null) {
      return List.of();
    }
    return conversations.list(owner(request));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public Conversation create(HttpServletRequest request) {
    var session = request.getSession();
    if (session.getAttribute(OWNER) == null) {
      session.setAttribute(OWNER, UUID.randomUUID());
    }
    return conversations.create(owner(request));
  }

  @GetMapping("/{id}/messages")
  public HistoryPage history(HttpServletRequest request, @PathVariable UUID id,
      @RequestParam(required = false) @Positive Long before,
      @RequestParam(defaultValue = "20") @Positive @Max(50) int limit) {
    return conversations.history(owner(request), id, before == null ? Long.MAX_VALUE : before, limit);
  }

  @PostMapping("/{id}/messages")
  public ChatAnswer send(HttpServletRequest request, @PathVariable UUID id,
      @Valid @RequestBody Submission body) {
    return chat.answer(owner(request), id, body.requestId(), body.message());
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(HttpServletRequest request, @PathVariable UUID id) {
    conversations.delete(owner(request), id);
  }

  private UUID owner(HttpServletRequest request) {
    var session = request.getSession(false);
    if (session == null || !(session.getAttribute(OWNER) instanceof UUID owner)) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
          "Browser session missing or expired. Start a new chat.");
    }
    return owner;
  }

  public record Submission(@NotNull UUID requestId, @NotBlank @Size(max = 8000) String message) {}
}
