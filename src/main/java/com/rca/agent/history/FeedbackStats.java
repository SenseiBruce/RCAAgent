package com.rca.agent.history;

/**
 * How saved analyses have been reviewed.
 *
 * @param total saved analyses held
 * @param reviewed analyses that have a review
 * @param correct reviews marked correct
 * @param partial reviews marked partly correct
 * @param wrong reviews marked wrong
 * @param accuracy share of reviewed analyses marked correct, counting partly correct as half, from
 *     0 to 1; {@code null} until at least one analysis is reviewed
 */
public record FeedbackStats(
    int total, int reviewed, int correct, int partial, int wrong, Double accuracy) {

  static FeedbackStats of(int total, int correct, int partial, int wrong) {
    int reviewed = correct + partial + wrong;
    Double accuracy = reviewed == 0 ? null : (correct + partial * 0.5) / reviewed;
    return new FeedbackStats(total, reviewed, correct, partial, wrong, accuracy);
  }
}
