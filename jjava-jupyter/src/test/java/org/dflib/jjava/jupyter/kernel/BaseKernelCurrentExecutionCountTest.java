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
import org.dflib.jjava.jupyter.messages.request.ExecuteRequest;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class BaseKernelCurrentExecutionCountTest {

    @Test
    public void isTheCountOfTheExecuteRequestDuringEvaluation() {
        RecordingKernel kernel = new RecordingKernel();

        execute(kernel, "first");
        execute(kernel, "second");

        assertEquals(List.of(1, 2), kernel.evalCounts);
    }

    @Test
    public void isTheCountOfTheExecuteRequestWhileTheErrorIsFormatted() {
        RecordingKernel kernel = new RecordingKernel();

        execute(kernel, "first");
        execute(kernel, RecordingKernel.FAIL);

        assertEquals(List.of(2), kernel.formatErrorCounts);
    }

    @Test
    public void isNoExecutionCountOutsideOfAnExecuteRequest() {
        RecordingKernel kernel = new RecordingKernel();
        assertEquals(BaseKernel.NO_EXECUTION_COUNT, kernel.getCurrentExecutionCount());

        kernel.evalBuilder("startup").eval();
        assertEquals(List.of(BaseKernel.NO_EXECUTION_COUNT), kernel.evalCounts);

        execute(kernel, "ok");
        assertEquals(BaseKernel.NO_EXECUTION_COUNT, kernel.getCurrentExecutionCount());

        execute(kernel, RecordingKernel.FAIL);
        assertEquals(BaseKernel.NO_EXECUTION_COUNT, kernel.getCurrentExecutionCount());
    }

    private static void execute(BaseKernel kernel, String code) {
        NoOpEnv env = new NoOpEnv();
        kernel.handleExecuteRequest(env, new Message<>(null, MessageType.EXECUTE_REQUEST,
                new ExecuteRequest(code, false, false, Collections.emptyMap(), false, false)));
        env.resolveDeferrals();
    }

    private static class RecordingKernel extends BaseKernel {

        static final String FAIL = "fail";

        final List<Integer> evalCounts = new ArrayList<>();
        final List<Integer> formatErrorCounts = new ArrayList<>();

        RecordingKernel() {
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
            evalCounts.add(getCurrentExecutionCount());
            if (FAIL.equals(source)) {
                throw new RuntimeException("boom");
            }
            return null;
        }

        @Override
        protected List<String> formatError(Throwable e) {
            formatErrorCounts.add(getCurrentExecutionCount());
            return super.formatError(e);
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

    private static class NoOpEnv extends ShellReplyEnvironment {

        NoOpEnv() {
            super(null, null, null, null);
        }

        @Override
        public void publish(Message<?> msg) {
        }

        @Override
        public void reply(Message<?> msg) {
        }

        @Override
        public ShellReplyEnvironment defer() {
            return this;
        }
    }
}
