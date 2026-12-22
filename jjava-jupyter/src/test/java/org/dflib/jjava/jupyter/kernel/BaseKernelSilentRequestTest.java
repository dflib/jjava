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
import org.dflib.jjava.jupyter.messages.publish.PublishExecuteInput;
import org.dflib.jjava.jupyter.messages.publish.PublishExecuteResult;
import org.dflib.jjava.jupyter.messages.publish.PublishStatus;
import org.dflib.jjava.jupyter.messages.reply.ExecuteReply;
import org.dflib.jjava.jupyter.messages.request.ExecuteRequest;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Requests that a frontend makes for itself should neither show up in the notebook nor affect its numbering.
 */
public class BaseKernelSilentRequestTest {

    private final TestKernel kernel = new TestKernel();
    private final CapturingEnv env = new CapturingEnv();

    @Test
    public void silentRequestPublishesOnlyStatus() {
        assertEquals(1, execute(true, false));
        assertEquals(List.of(PublishStatus.class, PublishStatus.class), publishedTypes());
    }

    @Test
    public void otherRequestPublishesInputAndResult() {
        assertEquals(1, execute(false, true));
        // the idle status is captured when it's deferred
        assertEquals(List.of(PublishStatus.class, PublishStatus.class, PublishExecuteInput.class, PublishExecuteResult.class),
                publishedTypes());
    }

    @Test
    public void onlyStoredRequestsUseUpAnExecutionCount() {
        assertEquals(1, execute(true, true));
        assertEquals(1, execute(false, false));
        assertEquals(1, execute(false, true));
        assertEquals(2, execute(false, true));
    }

    private int execute(boolean silent, boolean storeHistory) {
        env.replied.clear();
        kernel.handleExecuteRequest(env, new Message<>(null, MessageType.EXECUTE_REQUEST,
                new ExecuteRequest("1 + 1", silent, storeHistory, Collections.emptyMap(), false, false)));
        env.resolveDeferrals();
        return ((ExecuteReply) env.replied.get(0)).getExecutionCount();
    }

    private List<Class<?>> publishedTypes() {
        return env.published.stream().map(Object::getClass).collect(Collectors.toList());
    }

    private static class TestKernel extends BaseKernel {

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
            return null;
        }

        @Override
        public ReplacementOptions complete(String code, int at) {
            return null;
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
