package org.dflib.jjava.kernel.execution;

import jdk.jshell.EvalException;
import jdk.jshell.JShell;
import jdk.jshell.JShellException;
import jdk.jshell.Snippet;
import jdk.jshell.SnippetEvent;
import jdk.jshell.SourceCodeAnalysis;
import jdk.jshell.spi.ExecutionControl;
import jdk.jshell.spi.ExecutionControlProvider;
import jdk.jshell.spi.ExecutionEnv;
import org.dflib.jjava.jupyter.kernel.BaseKernel;
import org.dflib.jjava.jupyter.telemetry.TelemetryCollector;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CodeEvaluator {
    private static final Pattern WHITESPACE_PREFIX = Pattern.compile("(?:^|\r?\n)(?<ws>\\s*).*$");
    private static final Pattern LAST_LINE = Pattern.compile("(?:^|\r?\n)(?<last>.*)$");

    private static final String NO_MAGIC_RETURN = "\"__NO_MAGIC_RETURN\"";
    private static final String INDENTATION = "  ";

    private static final Method SNIPPET_CLASS_NAME_METHOD;

    static {
        try {
            SNIPPET_CLASS_NAME_METHOD = Snippet.class.getDeclaredMethod("classFullName");
            SNIPPET_CLASS_NAME_METHOD.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new RuntimeException("Unable to access jdk.jshell.Snippet.classFullName() method.", e);
        }
    }

    private final String name;
    private final long timeoutDuration;
    private final TimeUnit timeoutUnit;
    private final JJavaLoaderDelegate loaderDelegate;
    private final JJavaExecutionControl execControl;
    private final boolean stackTraceCellLocations;

    // by snippet ID: where the snippets of cells are located, see eval(JShell, String, int)
    private final Map<String, CellLocation> cellLocations;

    public CodeEvaluator(String name, long timeoutDuration, TimeUnit timeoutUnit) {
        this(name, timeoutDuration, timeoutUnit, false);
    }

    /**
     * @param stackTraceCellLocations whether stack frames of cell code refer to the cell, see
     *                                {@link #eval(JShell, String, int)}
     */
    public CodeEvaluator(String name, long timeoutDuration, TimeUnit timeoutUnit, boolean stackTraceCellLocations) {
        this.name = name;
        this.timeoutDuration = timeoutDuration;
        this.timeoutUnit = timeoutUnit;
        this.loaderDelegate = new JJavaLoaderDelegate();
        this.execControl = new JJavaExecutionControl(loaderDelegate, timeoutDuration, timeoutUnit);
        this.stackTraceCellLocations = stackTraceCellLocations;

        // concurrent: nested evaluations use it on the thread that runs the cell's code, not on the shell thread
        this.cellLocations = new ConcurrentHashMap<>();
    }

    public void startThreadTelemetryCollection(TelemetryCollector<?> collector) {
        execControl.startThreadTelemetryCollection(collector);
    }

    public void stopThreadTelemetryCollection() {
        execControl.stopThreadTelemetryCollection();
    }

    /**
     * Returns ExecutionControlProvider required by JShell. This links JShell execution engine to our code evaluator.
     */
    public ExecutionControlProvider getExecControlProvider() {
        return new SimpleExecControlProvider(name, execControl);
    }

    public Object eval(JShell shell, String code) {
        return eval(shell, code, BaseKernel.NO_EXECUTION_COUNT);
    }

    /**
     * Evaluates the code, which may consist of several snippets.
     *
     * @param cellExecutionCount the execution count of the cell if the code is a cell's code, or
     *                           {@link BaseKernel#NO_EXECUTION_COUNT} if it is not, for example because a magic
     *                           evaluates it. If stack trace cell locations are enabled, the stack frames of the cell's
     *                           code then refer to the cell: instead of the snippet ID and the line within the
     *                           snippet, e.g. {@code .compute(#12:1)}, they show the execution count and the line
     *                           within the cell, e.g. {@code .compute([5]:3)}.
     */
    public Object eval(JShell shell, String code, int cellExecutionCount) {

        SourceCodeAnalysis sca = shell.sourceCodeAnalysis();

        Object lastResult = null;
        String remaining = code;
        int remainingLineOffset = 0;
        SourceCodeAnalysis.CompletionInfo info = sca.analyzeCompletion(remaining);

        while (info.completeness().isComplete()) {

            // evalSingle strips the source, so the snippet's first line is the one after the leading line breaks
            String source = info.source();
            int leadingWhitespace = source.length() - source.stripLeading().length();
            int lineOffset = remainingLineOffset + countLineBreaks(source, leadingWhitespace);
            lastResult = evalSingle(shell, source, cellExecutionCount, lineOffset);

            // info.source() may differ from the code it was made from (e.g. by an added semicolon), but
            // info.remaining() is what follows that code
            remainingLineOffset += countLineBreaks(remaining, remaining.length() - info.remaining().length());
            remaining = info.remaining();
            info = sca.analyzeCompletion(remaining);
        }

        if (info.completeness() != SourceCodeAnalysis.Completeness.EMPTY) {
            throw new IncompleteSourceException(info.remaining().trim());
        }

        return lastResult;
    }

    /**
     * Evaluates the code of a single snippet.
     *
     * @param cellExecutionCount see {@link #eval(JShell, String, int)}
     * @param cellLineOffset     the number of the cell's lines before the snippet's first line
     */
    protected Object evalSingle(JShell shell, String code, int cellExecutionCount, int cellLineOffset) {

        List<SnippetEvent> events = shell.eval(code.strip());
        if (stackTraceCellLocations && cellExecutionCount != BaseKernel.NO_EXECUTION_COUNT) {
            recordCellLocations(events, new CellLocation(cellExecutionCount, cellLineOffset));
        }

        Object result = null;

        // We iterate twice to make sure throwing an early exception doesn't leak the memory
        // and we `takeResult` everything.
        for (SnippetEvent event : events) {
            if (event.status() == Snippet.Status.OVERWRITTEN) {
                // if a new snippet changed some other definition, drop the older one
                dropSnippet(shell, event.snippet());
                continue;
            }

            String key = event.value();
            if (key == null) {
                continue;
            }

            Snippet.SubKind subKind = event.snippet().subKind();

            // Only executable snippets make their way through the machinery we have setup in the
            // JJavaExecutionControl. Declarations for example simply take their default value without
            // being executed.
            Object value = subKind.isExecutable()
                    ? execControl.takeResult(key)
                    : event.value();

            switch (subKind) {
                case VAR_VALUE_SUBKIND:
                case OTHER_EXPRESSION_SUBKIND:
                case TEMP_VAR_EXPRESSION_SUBKIND:
                    result = NO_MAGIC_RETURN.equals(value) ? null : value;
                    break;
                default:
                    result = null;
                    break;
            }
        }

        for (SnippetEvent event : events) {
            // If fresh snippet
            if (event.causeSnippet() == null) {
                JShellException e = event.exception();
                if (e != null) {

                    if (stackTraceCellLocations) {
                        relocateStackFrames(e);
                    }

                    if (e instanceof EvalException) {
                        EvalException ee = (EvalException) e;
                        switch (ee.getExceptionClassName()) {
                            case JJavaExecutionControl.EXECUTION_TIMEOUT_NAME:
                                throw new EvaluationTimeoutException(timeoutDuration, timeoutUnit, code.trim());
                            case JJavaExecutionControl.EXECUTION_INTERRUPTED_NAME:
                                throw new EvaluationInterruptedException(code.trim());
                            default:
                                throw new RuntimeException(ee.getExceptionClassName() + ", " + e.getMessage(), e);
                        }
                    }

                    throw new RuntimeException(e);
                }

                // Undefined snippets are generally bad, unless we can still recover from them. E.g.,
                // "Unresolved dependencies" errors are recoverable when those dependencies are defined in the later
                // snippets.
                if (event.status() != Snippet.Status.RECOVERABLE_NOT_DEFINED && !event.status().isDefined()) {
                    throw new CompilationException(event);
                }
            }
        }

        return result;
    }

    private void recordCellLocations(List<SnippetEvent> events, CellLocation location) {
        for (SnippetEvent event : events) {

            // Only the snippets created from the code have its location. Events with a cause are about other
            // snippets: ones that the code overwrites, or dependent ones that JShell recompiles and that keep their
            // IDs and locations.
            if (event.causeSnippet() == null) {
                cellLocations.put(event.snippet().id(), location);
            }
        }
    }

    /**
     * Makes the stack frames of the exception and its causes refer to the cells of their snippets, where known.
     */
    private void relocateStackFrames(Throwable exception) {

        // JShell builds this chain from the one that the execution control reports, which is free of cycles
        for (Throwable t = exception; t != null; t = t.getCause()) {
            StackTraceElement[] frames = t.getStackTrace();
            for (int i = 0; i < frames.length; i++) {
                frames[i] = relocate(frames[i]);
            }
            t.setStackTrace(frames);
        }
    }

    private StackTraceElement relocate(StackTraceElement frame) {

        // JShell names the file of a snippet's frame after the snippet ID, e.g. "#12"
        String fileName = frame.getFileName();
        CellLocation location = fileName != null && fileName.startsWith("#")
                ? cellLocations.get(fileName.substring(1))
                : null;

        if (location == null) {
            return frame;
        }

        int line = frame.getLineNumber();
        return new StackTraceElement(
                frame.getClassName(),
                frame.getMethodName(),
                "[" + location.executionCount + "]",
                line > 0 ? location.lineOffset + line : line);
    }

    // counts the line breaks among the first "end" chars, like javac: "\n", "\r\n" and "\r"
    private static int countLineBreaks(String s, int end) {
        int count = 0;
        for (int i = 0; i < end; i++) {
            char c = s.charAt(i);
            if (c == '\n' || (c == '\r' && (i + 1 == end || s.charAt(i + 1) != '\n'))) {
                count++;
            }
        }
        return count;
    }

    /**
     * Try to clean up information linked to a code snippet and the snippet itself
     */
    private void dropSnippet(JShell shell, Snippet snippet) {
        shell.drop(snippet);
        // snippet.classFullName() returns name of a wrapper class created for a snippet
        String className = snippetClassName(snippet);
        // check that this class is not used by other snippets
        if (shell.snippets()
                .map(this::snippetClassName)
                .noneMatch(className::equals)) {
            execControl.unloadClass(className);
        }
    }

    private String snippetClassName(Snippet snippet) {
        try {
            return SNIPPET_CLASS_NAME_METHOD.invoke(snippet).toString();
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new RuntimeException(e);
        }
    }

    private String computeIndentation(String partialStatement) {
        // Find the indentation of the last line
        Matcher m = WHITESPACE_PREFIX.matcher(partialStatement);
        String currentIndentation = m.find() ? m.group("ws") : "";

        m = LAST_LINE.matcher(partialStatement);
        if (!m.find())
            throw new Error("Pattern broken. Every string should have a last line.");

        // If a brace or paren was opened on the last line and not closed, indent some more.
        String lastLine = m.group("last");
        int newlyOpenedBraces = -1;
        int newlyOpenedParens = -1;
        for (int i = 0; i < lastLine.length(); i++) {
            switch (lastLine.charAt(i)) {
                case '}':
                    // Ignore closing if one has not been opened on this line yet
                    if (newlyOpenedBraces == -1) continue;
                    // Otherwise close an opened one from this line
                    newlyOpenedBraces--;
                    break;
                case ')':
                    // Same as for braces, but with the parens
                    if (newlyOpenedParens == -1) continue;
                    newlyOpenedParens--;
                    break;
                case '{':
                    // A brace was opened on this line!
                    // If the first then get out og the -1 special case with an extra addition
                    if (newlyOpenedBraces == -1) newlyOpenedBraces++;
                    newlyOpenedBraces++;
                    break;
                case '(':
                    if (newlyOpenedParens == -1) newlyOpenedParens++;
                    newlyOpenedParens++;
                    break;
            }
        }

        return newlyOpenedBraces > 0 || newlyOpenedParens > 0
                ? currentIndentation + INDENTATION
                : currentIndentation;
    }

    public String isComplete(SourceCodeAnalysis sourceAnalyzer, String code) {
        SourceCodeAnalysis.CompletionInfo info = sourceAnalyzer.analyzeCompletion(code);
        while (info.completeness().isComplete()) {
            info = sourceAnalyzer.analyzeCompletion(info.remaining());
        }

        switch (info.completeness()) {
            case UNKNOWN:
                // Unknown means "bad code" and the only way to see if is complete is to execute it.
                return BaseKernel.IS_COMPLETE_BAD;
            case COMPLETE:
            case COMPLETE_WITH_SEMI:
            case EMPTY:
                return BaseKernel.IS_COMPLETE_YES;
            case CONSIDERED_INCOMPLETE:
            case DEFINITELY_INCOMPLETE:
                // Compute the indent of the last line and match it
                return computeIndentation(info.remaining());
            default:
                // For completeness, return an "I don't know" if we somehow get down here
                return BaseKernel.IS_COMPLETE_MAYBE;
        }
    }

    public void interrupt() {
        execControl.interrupt();
    }

    public ClassLoader getClassLoader() {
        return loaderDelegate.getClassLoader();
    }

    private static final class CellLocation {

        private final int executionCount;

        // the number of the cell's lines before the snippet's first line
        private final int lineOffset;

        CellLocation(int executionCount, int lineOffset) {
            this.executionCount = executionCount;
            this.lineOffset = lineOffset;
        }
    }

    static final class SimpleExecControlProvider implements ExecutionControlProvider {

        private final String name;
        private final ExecutionControl control;

        public SimpleExecControlProvider(String name, ExecutionControl control) {
            this.name = name;
            this.control = control;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public ExecutionControl generate(ExecutionEnv env, Map<String, String> parameters) {
            return control;
        }
    }
}
