package org.dflib.jjava.jupyter.kernel;

import org.dflib.jjava.jupyter.channels.ShellReplyEnvironment;
import org.dflib.jjava.jupyter.messages.Message;
import org.dflib.jjava.jupyter.messages.MessageType;
import org.dflib.jjava.jupyter.messages.publish.PublishError;
import org.dflib.jjava.jupyter.messages.reply.ErrorReply;
import org.dflib.jjava.jupyter.messages.request.ExecuteRequest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Test helper: sends one cell through {@link BaseKernel#handleExecuteRequest} the way the shell channel does and
 * records what the kernel publishes and replies. Lives in the kernel package to reach the protected handler.
 */
public class CellExecution {

    private static final Pattern ANSI_ESCAPE = Pattern.compile("\u001B\\[[;\\d]*m");

    private final List<Message<?>> published = new ArrayList<>();
    private final List<Message<?>> replied = new ArrayList<>();
    private Throwable escaped;

    private CellExecution() {
    }

    public static CellExecution run(BaseKernel kernel, String code) {
        CellExecution execution = new CellExecution();
        CapturingEnv env = new CapturingEnv(execution);
        Message<ExecuteRequest> request = new Message<>(null, MessageType.EXECUTE_REQUEST,
                new ExecuteRequest(code, false, false, Collections.emptyMap(), false, false));

        try {
            kernel.handleExecuteRequest(env, request);
        } catch (Throwable t) {
            // like the shell channel, which only logs what escapes a handler: the client gets no reply
            execution.escaped = t;
        } finally {
            env.resolveDeferrals();
        }
        return execution;
    }

    /**
     * Returns what escaped the execute handler, or null if it handled the request.
     */
    public Throwable getEscaped() {
        return escaped;
    }

    /**
     * Returns the traceback of the published error without ANSI styles, or null if no error was published.
     */
    public List<String> getTraceback() {
        return published.stream()
                .map(Message::getContent)
                .filter(c -> c instanceof PublishError)
                .map(c -> ((PublishError) c).getStacktrace().stream()
                        .map(line -> ANSI_ESCAPE.matcher(line).replaceAll(""))
                        .collect(Collectors.toList()))
                .findFirst()
                .orElse(null);
    }

    public boolean isErrorReplied() {
        return replied.stream().anyMatch(m -> m.getContent() instanceof ErrorReply);
    }

    private static class CapturingEnv extends ShellReplyEnvironment {

        private final CellExecution execution;

        CapturingEnv(CellExecution execution) {
            super(null, null, null, null);
            this.execution = execution;
        }

        @Override
        public void publish(Message<?> msg) {
            execution.published.add(msg);
        }

        @Override
        public void reply(Message<?> msg) {
            execution.replied.add(msg);
        }

        @Override
        public ShellReplyEnvironment defer() {
            // captures send immediately, so defer-then-send collapses to send
            return this;
        }
    }
}
