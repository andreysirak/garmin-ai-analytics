package com.garmin.analytics.chat.model;

import java.util.List;

public record HistoryPage(List<Turn> turns, Long nextBefore, boolean busy) {
  public record Turn(long sequence, String question, String answer) {}
}
