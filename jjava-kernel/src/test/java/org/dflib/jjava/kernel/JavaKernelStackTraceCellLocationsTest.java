package org.dflib.jjava.kernel;

import org.dflib.jjava.jupyter.kernel.CellExecution;
import org.dflib.jjava.kernel.magics.LoadMagic;
import org.dflib.jjava.kernel.magics.TimeMagic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stack frames of cell code with {@link JavaKernelBuilder#stackTraceCellLocations(boolean)} enabled: they show the
 * cell's execution count and the line within the cell instead of the snippet ID and the line within the snippet.
 */
public class JavaKernelStackTraceCellLocationsTest {

    // a frame that still refers to a snippet, on the given line of it
    private static final String SNIPPET_FRAME = "\tat \\.\\(#\\d+:%d\\)";

    private JavaKernel kernel;

    @BeforeEach
    public void startKernel() {
        kernel = startKernel(true);
    }

    @AfterEach
    public void stopKernel() {
        kernel.onShutdown(false);
    }

    @Test
    public void framesReferToSnippetsByDefault() {
        kernel.onShutdown(false);
        kernel = startKernel(false);

        List<String> traceback = executeFailing(
                "int zero = 0;",
                "int result = 1 / zero;");

        assertAnyMatches(traceback, String.format(SNIPPET_FRAME, 1));
        assertNoneMatches(traceback, ".*\\(\\[\\d+\\]:\\d+\\).*");
    }

    @Test
    public void framesReferToTheCell() {
        List<String> traceback = executeFailing(
                "int zero = 0;",
                "int result = 1 / zero;");

        assertContains(traceback, "\tat .([1]:2)");
    }

    @Test
    public void framesOfEarlierCellsReferToThoseCells() {
        executeOk(
                "class Helper {",
                "    static int divide(int x) {",
                "        return 10 / x;",
                "    }",
                "}");
        executeOk(
                "",
                "int compute(int x) {",
                "    return Helper.divide(x);",
                "}");

        List<String> traceback = executeFailing(
                "/* header */",
                "",
                "compute(0);");

        assertContains(traceback, "\tat Helper.divide([1]:3)");
        assertContains(traceback, "\tat .compute([2]:3)");
        assertContains(traceback, "\tat .([3]:3)");
    }

    @Test
    public void linesBetweenStatementsAreCounted() {
        List<String> traceback = executeFailing(
                "int one = 1;  int two = 2;",
                "// a comment",
                "",
                "/* a block",
                "   comment */",
                "void fail() {",
                "    int local = one;",
                "    throw new IllegalStateException(\"fail\");",
                "}",
                "",
                "fail();");

        assertContains(traceback, "\tat .fail([1]:8)");
        assertContains(traceback, "\tat .([1]:11)");
    }

    @Test
    public void windowsLineBreaksAreCounted() {
        List<String> traceback = executeFailing("int zero = 0;\r\n\r\nint result = 1 / zero;");

        assertContains(traceback, "\tat .([1]:3)");
    }

    @Test
    public void carriageReturnsAreCounted() {
        // javac takes a single "\r" for a line break, too
        List<String> traceback = executeFailing("int zero = 0;\r\rint result = 1 / zero;");

        assertContains(traceback, "\tat .([1]:3)");
    }

    @Test
    public void expressionWithoutSemicolonIsLocated() {
        List<String> traceback = executeFailing(
                "int zero = 0;",
                "",
                "1 / zero");

        assertContains(traceback, "\tat .([1]:3)");
    }

    @Test
    public void redefinedMethodRefersToItsLatestCell() {
        executeOk(
                "int sum(int x, int y) {",
                "    return x + y;",
                "}");
        executeOk(
                "int sum(int x, int y) {",
                "    return x / 0;",
                "}");

        List<String> traceback = executeFailing(
                "",
                "sum(1, 2);");

        assertContains(traceback, "\tat .sum([2]:2)");
        assertContains(traceback, "\tat .([3]:2)");
    }

    @Test
    public void recompiledDependentMethodKeepsItsCell() {
        // first() can only be compiled once second() is defined: JShell then recompiles it, keeping its snippet ID
        executeOk(
                "int first() {",
                "    return second();",
                "}");
        executeOk(
                "int second() {",
                "    return 1 / 0;",
                "}");

        List<String> traceback = executeFailing("first();");

        assertContains(traceback, "\tat .second([2]:2)");
        assertContains(traceback, "\tat .first([1]:2)");
        assertContains(traceback, "\tat .([3]:1)");
    }

    @Test
    public void framesOfCausesReferToCells() {
        executeOk(
                "int divide(int x) {",
                "    return 1 / x;",
                "}");

        List<String> traceback = executeFailing(
                "try {",
                "    divide(0);",
                "} catch (ArithmeticException e) {",
                "    throw new IllegalStateException(\"wrapped\", e);",
                "}");

        assertEquals("java.lang.IllegalStateException: wrapped", traceback.get(0));
        assertContains(traceback, "\tat .([2]:4)");

        int cause = traceback.indexOf("Caused by: java.lang.ArithmeticException: / by zero");
        assertTrue(cause > 0, "Missing cause:\n" + String.join("\n", traceback));
        List<String> causeTraceback = traceback.subList(cause, traceback.size());
        assertContains(causeTraceback, "\tat .divide([1]:2)");
        assertContains(causeTraceback, "\tat .([2]:2)");
    }

    @Test
    public void cellMagicBodyKeepsSnippetIds() {
        List<String> traceback = executeFailing(
                "%%time",
                "int zero = 0;",
                "int result = 1 / zero;");

        // %%time evaluates the body on its own: line 1 of its second snippet is not line 2 of the cell
        assertContains(traceback, "\tat .([1]:1)");
        assertAnyMatches(traceback, String.format(SNIPPET_FRAME, 1));
        assertNoneMatches(traceback, ".*\\(\\[1\\]:[23]\\).*");
    }

    @Test
    public void lineMagicCodeKeepsSnippetIds() {
        List<String> traceback = executeFailing(
                "int zero = 0;",
                "%time int result = 1 / zero;");

        assertContains(traceback, "\tat .([1]:2)");
        assertAnyMatches(traceback, String.format(SNIPPET_FRAME, 1));
        assertNoneMatches(traceback, ".*\\(\\[1\\]:1\\).*");
    }

    @Test
    public void loadedFileKeepsSnippetIds(@TempDir Path dir) throws IOException {
        Path script = Files.writeString(dir.resolve("script.jshell"), "int zero = 0;\n\nint result = 1 / zero;\n");

        List<String> traceback = executeFailing(
                "int one = 1;",
                // the magic's argument parser takes a backslash for an escape
                "%load \"" + script.toAbsolutePath().toString().replace('\\', '/') + "\"");

        assertContains(traceback, "\tat .([1]:2)");
        assertAnyMatches(traceback, String.format(SNIPPET_FRAME, 1));
        assertNoneMatches(traceback, ".*\\(\\[1\\]:3\\).*");
    }

    @Test
    public void evalCallKeepsSnippetIds() {
        List<String> traceback = executeFailing(
                "int zero = 0;",
                "org.dflib.jjava.jupyter.kernel.BaseNotebookStatics.eval(\"int result = 1 / zero;\");");

        assertContains(traceback, "\tat .([1]:2)");
        assertAnyMatches(traceback, String.format(SNIPPET_FRAME, 1));
        assertNoneMatches(traceback, ".*\\(\\[1\\]:1\\).*");
    }

    @Test
    public void nestedEvaluationRefersToCellsOfDefinedMethods() {
        executeOk(
                "int divide(int x) {",
                "    return 1 / x;",
                "}");

        List<String> traceback = executeFailing(
                "%%time",
                "divide(0);");

        assertContains(traceback, "\tat .divide([1]:2)");
    }

    @Test
    public void codeEvaluatedOutsideOfCellsKeepsSnippetIds() {
        // like a startup script
        kernel.evalBuilder(String.join("\n",
                "void startup() {",
                "    throw new IllegalStateException(\"startup\");",
                "}")).eval();

        List<String> traceback = executeFailing("startup();");

        assertAnyMatches(traceback, "\tat \\.startup\\(#\\d+:2\\)");
        assertContains(traceback, "\tat .([1]:1)");
    }

    private static JavaKernel startKernel(boolean stackTraceCellLocations) {
        TimeMagic timeMagic = new TimeMagic();
        JavaKernel kernel = JavaKernel.builder()
                .name("JavaKernelStackTraceCellLocationsTest")
                .extensionsEnabled(false)
                .stackTraceCellLocations(stackTraceCellLocations)
                .lineMagic("time", timeMagic)
                .cellMagic("time", timeMagic)
                .lineMagic("load", new LoadMagic())
                .build();

        // the magics need the notebook kernel
        kernel.onStartup();
        return kernel;
    }

    private void executeOk(String... lines) {
        CellExecution execution = CellExecution.run(kernel, String.join("\n", lines));
        assertNull(execution.getEscaped(), "The execute handler threw");
        assertNull(execution.getTraceback(), () -> "Unexpected error:\n" + String.join("\n", execution.getTraceback()));
    }

    private List<String> executeFailing(String... lines) {
        CellExecution execution = CellExecution.run(kernel, String.join("\n", lines));
        assertNull(execution.getEscaped(), "The execute handler threw");

        List<String> traceback = execution.getTraceback();
        assertNotNull(traceback, "No error was published");
        return traceback;
    }

    private static void assertContains(List<String> traceback, String line) {
        assertTrue(traceback.contains(line),
                "Missing line '" + line + "' in traceback:\n" + String.join("\n", traceback));
    }

    private static void assertAnyMatches(List<String> traceback, String regex) {
        assertTrue(traceback.stream().anyMatch(l -> l.matches(regex)),
                "No line matches '" + regex + "' in traceback:\n" + String.join("\n", traceback));
    }

    private static void assertNoneMatches(List<String> traceback, String regex) {
        assertTrue(traceback.stream().noneMatch(l -> l.matches(regex)),
                "A line matches '" + regex + "' in traceback:\n" + String.join("\n", traceback));
    }
}
