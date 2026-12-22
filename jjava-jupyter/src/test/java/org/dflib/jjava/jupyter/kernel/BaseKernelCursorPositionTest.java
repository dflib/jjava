package org.dflib.jjava.jupyter.kernel;

import org.dflib.jjava.jupyter.channels.ShellReplyEnvironment;
import org.dflib.jjava.jupyter.kernel.comm.CommManager;
import org.dflib.jjava.jupyter.kernel.display.DisplayData;
import org.dflib.jjava.jupyter.kernel.display.Renderer;
import org.dflib.jjava.jupyter.kernel.magic.MagicTranspiler;
import org.dflib.jjava.jupyter.kernel.magic.MagicsRegistry;
import org.dflib.jjava.jupyter.kernel.magic.MagicsResolver;
import org.dflib.jjava.jupyter.kernel.util.StringStyler;
import org.dflib.jjava.jupyter.messages.Message;
import org.dflib.jjava.jupyter.messages.MessageType;
import org.dflib.jjava.jupyter.messages.reply.CompleteReply;
import org.dflib.jjava.jupyter.messages.request.CompleteRequest;
import org.dflib.jjava.jupyter.messages.request.InspectRequest;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Jupyter counts cursor positions in Unicode code points, while kernels get and return String indexes.
 */
public class BaseKernelCursorPositionTest {

    private final TestKernel kernel = new TestKernel();
    private final CapturingEnv env = new CapturingEnv();

    // each apple is one code point, and two Java chars
    private static final String APPLE = "\uD83C\uDF4E";

    @Test
    public void completeConvertsPositions() {
        CompleteReply reply = complete(APPLE + APPLE + " ab " + APPLE, 5);
        assertEquals(7, kernel.completedAt);
        assertEquals(3, reply.getCursorStart());
        assertEquals(5, reply.getCursorEnd());
    }

    @Test
    public void completeKeepsPositionsWithoutSupplementaryCharacters() {
        CompleteReply reply = complete("x = ab", 6);
        assertEquals(6, kernel.completedAt);
        assertEquals(4, reply.getCursorStart());
        assertEquals(6, reply.getCursorEnd());
    }

    @Test
    public void positionPastTheEndIsTheEnd() {
        complete(APPLE + "ab", 100);
        assertEquals(4, kernel.completedAt);
    }

    @Test
    public void inspectConvertsPosition() {
        kernel.handleInspectRequest(env, new Message<>(null, MessageType.INSPECT_REQUEST, new InspectRequest(APPLE + " ab", 4, 0)));
        assertEquals(5, kernel.inspectedAt);
    }

    private CompleteReply complete(String code, int cursorPos) {
        kernel.handleCompleteRequest(env, new Message<>(null, MessageType.COMPLETE_REQUEST, new CompleteRequest(code, cursorPos)));
        return (CompleteReply) env.replied.get(0);
    }

    private static class TestKernel extends BaseKernel {

        int completedAt;
        int inspectedAt;

        TestKernel() {
            super("test", "0",
                    new LanguageInfo.Builder("test").build(),
                    Collections.emptyList(),
                    null,
                    new JupyterIO(StandardCharsets.UTF_8),
                    new CommManager(),
                    new Renderer(),
                    new MagicsResolver("%", "%%", new MagicTranspiler()),
                    new MagicsRegistry(),
                    false,
                    new StringStyler.Builder().build());
        }

        @Override
        protected Object doEval(String source) {
            return source;
        }

        @Override
        public DisplayData inspect(String code, int at, boolean extraDetail) {
            inspectedAt = at;
            return null;
        }

        @Override
        public ReplacementOptions complete(String code, int at) {
            completedAt = at;
            return new ReplacementOptions(List.of("abc"), at - 2, at);
        }

        @Override
        public String isComplete(String code) {
            return IS_COMPLETE_MAYBE;
        }
    }

    private static class CapturingEnv extends ShellReplyEnvironment {

        final List<Object> published = new ArrayList<>();
        final List<Object> replied = new ArrayList<>();

        CapturingEnv() {
            super(null, null, null, null);
        }

        @Override
        public void publish(Message<?> msg) {
            published.add(msg.getContent());
        }

        @Override
        public void reply(Message<?> msg) {
            replied.add(msg.getContent());
        }

        @Override
        public ShellReplyEnvironment defer() {
            // captures send immediately, so defer-then-send collapses to send
            return this;
        }
    }
}
