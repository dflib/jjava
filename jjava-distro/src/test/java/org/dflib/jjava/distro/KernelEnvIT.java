package org.dflib.jjava.distro;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

public class KernelEnvIT extends ContainerizedKernelCase {

    @Test
    public void compilerOpts() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_COMPILER_OPTS, "-source 9");
        String cell = "var value = 1;";
        KernelRun run = executeInKernel(env, cell);

        run.cell(1).assertError(
                "|   " + cell,
                Runtime.version().feature() == 11
                        ? "'var' is a restricted local variable type"
                        : "'var' is a restricted type name");
    }

    @Test
    public void timeout() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_TIMEOUT, "3000");
        String cell = "Thread.sleep(5000);";
        KernelRun run = executeInKernel(env, cell);

        run.cell(1).assertError("|   " + cell, "Evaluation timed out after 3000 milliseconds.");
    }

    @Test
    public void classpath() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_CLASSPATH, TEST_CLASSPATH);
        KernelRun run = executeInKernel(env,
                "import org.dflib.jjava.Dummy;",
                "\"className = \" + Dummy.class.getName();"
        ).assertNoErrors();

        assertEquals("className = org.dflib.jjava.Dummy", run.cell(2).result());
    }

    @Test
    public void startUpScriptsPath() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_STARTUP_SCRIPTS_PATH, CONTAINER_RESOURCES + "/test-ping.jshell");
        KernelRun run = executeInKernel(env, "ping()").assertNoErrors();

        assertEquals("pong!", run.cell(1).result());
    }

    @Test
    public void startUpScript() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_STARTUP_SCRIPT, "public String ping() { return \"pong!\"; }");
        KernelRun run = executeInKernel(env, "ping()").assertNoErrors();

        assertEquals("pong!", run.cell(1).result());
    }

    @Test
    public void loadExtensions_Default() throws Exception {
        KernelRun run = executeInKernel("printf(\"Hello, %s!\", \"world\");").assertNoErrors();

        assertEquals("Hello, world!", run.cell(1).stdout());
    }

    @Test
    public void loadExtensions_Disable() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_LOAD_EXTENSIONS, "0");
        String cell = "printf(\"Hello, %s!\", \"world\");";
        KernelRun run = executeInKernel(env, cell);

        run.cell(1).assertError("|   " + cell, "cannot find symbol");
    }

    @Test
    public void stackTraceCellLocations_Default() throws Exception {
        KernelRun run = executeInKernel("int zero = 0;\nint result = 1 / zero;");

        run.cell(1).assertError("java.lang.ArithmeticException: / by zero", "\tat .(#");
        assertFalse(run.cell(1).error().contains("([1]:"), run.cell(1).toString());
    }

    @Test
    public void stackTraceCellLocations_Enable() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_STACK_TRACE_CELL_LOCATIONS, "1");
        KernelRun run = executeInKernel(env, "int zero = 0;\nint result = 1 / zero;");

        run.cell(1).assertError("java.lang.ArithmeticException: / by zero", "\tat .([1]:2)");
    }

    @Test
    public void jvmOpts() throws Exception {
        Map<String, String> env = Map.of(Env.JJAVA_JVM_OPTS, "-Xmx300m");
        KernelRun run = executeInKernel(env, "Runtime.getRuntime().maxMemory()").assertNoErrors();

        assertEquals(String.valueOf(300 * (int) Math.pow(1024, 2)), run.cell(1).result());
    }
}
