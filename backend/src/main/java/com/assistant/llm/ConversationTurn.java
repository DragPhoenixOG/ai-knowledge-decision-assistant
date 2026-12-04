package com.assistant.llm;

/**
 * One earlier exchange in the visitor's chat: what they asked and what they were told. The
 * client sends these back with each question (the server keeps no conversation state), so they
 * are untrusted: the prompts use them only to understand a follow-up question, never as a source.
 */
public record ConversationTurn(String question, String answer) {
}
