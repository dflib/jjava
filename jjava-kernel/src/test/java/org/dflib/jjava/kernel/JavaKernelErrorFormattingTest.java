package org.dflib.jjava.kernel;

import org.dflib.jjava.jupyter.kernel.CellExecution;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * How exceptions thrown by cell code are reported: every failing cell must publish an error with a readable traceback
 * and send an error reply.
 */
public class JavaKernelErrorFormattingTest {

    private JavaKernel kernel;

    @BeforeEach
    public void startKernel() {
        kernel = JavaKernel.builder()
                .name("JavaKernelErrorFormattingTest")
                .extensionsEnabled(false)
                .build();
    }

    @AfterEach
    public void stopKernel() {
        kernel.onShutdown(false);
    }

    @Test
    public void unresolvedReferenceInCauseChainIsReported() {
        executeOk("void usesMissing() { undefinedHelper(); }");

        List<String> traceback = executeFailing(
                "try {",
                "    usesMissing();",
                "} catch (Throwable t) {",
                "    throw new IllegalStateException(\"wrapper\", t);",
                "}");

        assertEquals("java.lang.IllegalStateException: wrapper", traceback.get(0));
        assertContains(traceback,
                "Caused by: jdk.jshell.UnresolvedReferenceException: Unresolved dependencies: method undefinedHelper()");
    }

    @Test
    public void exceptionWithoutMessageIsRenderedWithoutNull() {
        List<String> traceback = executeFailing("throw new UnsupportedOperationException();");

        assertEquals("java.lang.UnsupportedOperationException", traceback.get(0));
    }

    @Test
    public void causeWithoutMessageIsRenderedWithoutNull() {
        List<String> traceback = executeFailing(
                "throw new IllegalStateException(\"outer\", new UnsupportedOperationException());");

        assertEquals("java.lang.IllegalStateException: outer", traceback.get(0));
        assertContains(traceback, "Caused by: java.lang.UnsupportedOperationException");
    }

    @Test
    public void literalNullMessageIsKept() {
        List<String> traceback = executeFailing("throw new IllegalArgumentException(\"null\");");

        assertEquals("java.lang.IllegalArgumentException: null", traceback.get(0));
    }

    @Test
    public void completeCauseChainIsRendered() {
        executeOk(
                "void root() { throw new UnsupportedOperationException(\"root\"); }",
                "void middle() {",
                "    try {",
                "        root();",
                "    } catch (RuntimeException e) {",
                "        throw new IllegalArgumentException(\"middle\", e);",
                "    }",
                "}");

        List<String> traceback = executeFailing(
                "try {",
                "    middle();",
                "} catch (RuntimeException e) {",
                "    throw new IllegalStateException(\"top\", e);",
                "}");

        assertEquals("java.lang.IllegalStateException: top", traceback.get(0));
        int middle = traceback.indexOf("Caused by: java.lang.IllegalArgumentException: middle");
        int root = traceback.indexOf("Caused by: java.lang.UnsupportedOperationException: root");
        assertTrue(0 < middle && middle < root, "Causes missing or out of order:\n" + String.join("\n", traceback));
        assertTrue(traceback.subList(root, traceback.size()).stream().anyMatch(l -> l.startsWith("\tat .root(")),
                "Missing frame of the root cause:\n" + String.join("\n", traceback));
    }

    @Test
    public void exceptionWithCyclicCauseChainIsReported() {
        List<String> traceback = executeFailing(
                "RuntimeException first = new RuntimeException(\"first\");",
                "RuntimeException second = new RuntimeException(\"second\", first);",
                "first.initCause(second);",
                "throw first;");

        assertEquals("java.lang.RuntimeException: first", traceback.get(0));
        assertContains(traceback, "Caused by: java.lang.RuntimeException: second");
    }

    @Test
    public void callOfMethodWithUnresolvedReferenceShowsDependencies() {
        executeOk("void usesMissing() { undefinedHelper(); }");

        List<String> traceback = executeFailing("usesMissing();");

        assertContains(traceback, "Unresolved dependencies:");
        assertContains(traceback, "   - method undefinedHelper()");
        assertTrue(traceback.stream().noneMatch(l -> l.contains("org.dflib.jjava.")),
                "Kernel internals in traceback:\n" + String.join("\n", traceback));
    }

    private void executeOk(String... lines) {
        CellExecution execution = CellExecution.run(kernel, String.join("\n", lines));
        assertNull(execution.getEscaped(), "The execute handler threw");
        assertNull(execution.getTraceback(), "Unexpected error");
    }

    private List<String> executeFailing(String... lines) {
        CellExecution execution = CellExecution.run(kernel, String.join("\n", lines));
        if (execution.getEscaped() != null) {
            fail("The execute handler threw instead of reporting the error, so no reply is sent",
                    execution.getEscaped());
        }

        List<String> traceback = execution.getTraceback();
        assertNotNull(traceback, "No error was published, the cell looked successful");
        assertTrue(execution.isErrorReplied(), "No error reply was sent");
        return traceback;
    }

    private static void assertContains(List<String> traceback, String line) {
        assertTrue(traceback.contains(line),
                "Missing line '" + line + "' in traceback:\n" + String.join("\n", traceback));
    }
}
