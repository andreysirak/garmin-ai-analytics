package com.garmin.analytics.chat.ai.model.exception;

public class ChatModelUnavailableException extends RuntimeException {

  public ChatModelUnavailableException(Throwable cause) {
    super("The chat model is initializing or unavailable. Please retry shortly. "
        + "Check the model-pull Job and Ollama status if this persists.", cause);
  }

  private ChatModelUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }

  public static ChatModelUnavailableException transportTimeout(Throwable cause) {
    return new ChatModelUnavailableException(
        "The local model took too long to respond. Please choose a shorter period "
            + "or retry when the model is less busy.", cause);
  }

  public static ChatModelUnavailableException textGenerationUnsupported() {
    return new ChatModelUnavailableException(
        "The configured chat model does not advertise text generation. "
            + "Check the installed model's capabilities.", null);
  }
}
