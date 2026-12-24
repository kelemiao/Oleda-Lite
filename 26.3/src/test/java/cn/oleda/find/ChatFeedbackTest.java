package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChatFeedbackTest {

	@Test
	void suppressesBackgroundCompletionAndProgressMessages() {
		assertFalse(ChatFeedback.shouldShow(false, ChatFeedback.Level.COMPLETION));
		assertFalse(ChatFeedback.shouldShow(false, ChatFeedback.Level.PROGRESS));
	}

	@Test
	void keepsBackgroundPromptsWarningsErrorsAndSafetyMessages() {
		assertTrue(ChatFeedback.shouldShow(false, ChatFeedback.Level.PROMPT));
		assertTrue(ChatFeedback.shouldShow(false, ChatFeedback.Level.WARNING));
		assertTrue(ChatFeedback.shouldShow(false, ChatFeedback.Level.ERROR));
		assertTrue(ChatFeedback.shouldShow(false, ChatFeedback.Level.SAFETY));
	}

	@Test
	void keepsAllFeedbackForCommandInitiatedActions() {
		for (ChatFeedback.Level level : ChatFeedback.Level.values()) {
			assertTrue(ChatFeedback.shouldShow(true, level), level.name());
		}
	}
}
