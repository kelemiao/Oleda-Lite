package cn.oleda.find;

/** Decides which transient feedback is worth putting in the chat HUD. */
public final class ChatFeedback {
	public enum Level {
		COMPLETION,
		PROGRESS,
		PROMPT,
		WARNING,
		ERROR,
		SAFETY
	}

	private ChatFeedback() {
	}

	public static boolean shouldShow(boolean commandInitiated, Level level) {
		return commandInitiated || level != Level.COMPLETION && level != Level.PROGRESS;
	}
}
