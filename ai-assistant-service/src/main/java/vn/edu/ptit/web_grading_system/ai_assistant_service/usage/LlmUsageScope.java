package vn.edu.ptit.web_grading_system.ai_assistant_service.usage;

/**
 * Binds an {@link LlmUsage} to the current thread so the observation handler can attribute
 * provider calls to the agent run or explanation that made them.
 *
 * <p>Only the thread that starts a model call needs the binding: the handler copies the
 * accumulator into the call's observation, and follow-up calls (Spring AI's internal tool
 * loop) find it through their parent observation.
 */
public final class LlmUsageScope implements AutoCloseable {

    private static final ThreadLocal<LlmUsage> CURRENT = new ThreadLocal<>();

    private final LlmUsage previous;
    private final LlmUsage usage;

    private LlmUsageScope(LlmUsage usage) {
        this.previous = CURRENT.get();
        this.usage = usage;
        CURRENT.set(usage);
    }

    public static LlmUsageScope open() {
        return new LlmUsageScope(new LlmUsage());
    }

    public static LlmUsage current() {
        return CURRENT.get();
    }

    public LlmUsage usage() {
        return usage;
    }

    @Override
    public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }
}
