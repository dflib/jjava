package org.dflib.jjava.jupyter.kernel;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.dflib.jjava.jupyter.channels.JupyterConnection;
import org.dflib.jjava.jupyter.kernel.comm.CommManager;
import org.dflib.jjava.jupyter.kernel.display.DisplayData;
import org.dflib.jjava.jupyter.kernel.display.Renderer;
import org.dflib.jjava.jupyter.kernel.magic.MagicTranspiler;
import org.dflib.jjava.jupyter.kernel.magic.MagicsRegistry;
import org.dflib.jjava.jupyter.kernel.magic.MagicsResolver;
import org.dflib.jjava.jupyter.kernel.util.StringStyler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.zeromq.SocketType;
import org.zeromq.ZMQ;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Talks to a kernel over its sockets, as a frontend does, since it is the shell channel that aborts queued requests.
 */
@Timeout(60)
public class BaseKernelStopOnErrorTest {

    private final ZMQ.Context context = ZMQ.context(1);
    private final EchoKernel kernel = new EchoKernel();
    private JupyterConnection connection;
    private ZMQ.Socket shell;
    private int sent;

    @BeforeEach
    public void connect() throws Exception {
        int[] ports = freePorts(5);
        connection = new JupyterConnection(KernelConnectionProperties.parse(String.format(
                "{\"ip\":\"127.0.0.1\",\"transport\":\"tcp\",\"key\":\"\",\"signature_scheme\":\"hmac-sha256\",\"shell_port\":%d,"
                        + "\"iopub_port\":%d,\"stdin_port\":%d,\"control_port\":%d,\"hb_port\":%d}",
                ports[0], ports[1], ports[2], ports[3], ports[4])));
        kernel.becomeHandlerForConnection(connection);
        connection.connect();

        shell = context.socket(SocketType.DEALER);
        shell.setReceiveTimeOut(20_000);
        shell.connect("tcp://127.0.0.1:" + ports[0]);
    }

    @AfterEach
    public void disconnect() {
        shell.close();
        context.close();
        connection.close();
    }

    @Test
    public void stopOnErrorAbortsQueuedRequests() {
        String failing = execute("fail", true);
        String second = execute("second", true);
        String completion = send("complete_request", "{\"code\":\"ab\",\"cursor_pos\":2}");
        String third = execute("third", true);

        assertEquals("error", status(reply(failing)));
        assertEquals("{\"status\":\"aborted\"}", reply(second).toString());
        assertEquals("ok", status(reply(completion)));
        assertEquals("aborted", status(reply(third)));

        JsonObject next = reply(execute("next", true));
        assertEquals("ok", status(next));
        assertEquals(2, next.get("execution_count").getAsInt());
        assertEquals(List.of("fail", "next"), kernel.evaluated);
    }

    @Test
    public void queuedRequestsRunWithoutStopOnError() {
        String failing = execute("fail", false);
        String second = execute("second", false);

        assertEquals("error", status(reply(failing)));
        assertEquals("ok", status(reply(second)));
        assertEquals(List.of("fail", "second"), kernel.evaluated);
    }

    private static int[] freePorts(int count) throws Exception {
        List<ServerSocket> sockets = new ArrayList<>();
        int[] ports = new int[count];
        for (int i = 0; i < count; i++) {
            ServerSocket socket = new ServerSocket(0);
            sockets.add(socket);
            ports[i] = socket.getLocalPort();
        }
        for (ServerSocket socket : sockets) {
            socket.close();
        }
        return ports;
    }

    private String execute(String code, boolean stopOnError) {
        return send("execute_request", String.format("{\"code\":\"%s\",\"silent\":false,\"store_history\":true,\"user_expressions\":{},"
                + "\"allow_stdin\":false,\"stop_on_error\":%s}", code, stopOnError));
    }

    private String send(String type, String content) {
        String id = "m" + ++sent;
        shell.sendMore("<IDS|MSG>");
        shell.sendMore("");
        shell.sendMore(String.format("{\"msg_id\":\"%s\",\"username\":\"u\",\"session\":\"s\",\"date\":\"2026-01-01T00:00:00.000000Z\","
                + "\"msg_type\":\"%s\",\"version\":\"5.3\"}", id, type));
        shell.sendMore("{}");
        shell.sendMore("{}");
        shell.send(content.getBytes(StandardCharsets.UTF_8));
        return id;
    }

    private JsonObject reply(String request) {
        Reply reply = receive(shell);
        assertNotNull(reply, "no reply to " + request);
        assertEquals(request, reply.parent);
        return reply.content;
    }

    private static String status(JsonObject reply) {
        return reply.has("status") ? reply.get("status").getAsString() : "ok";
    }

    private static Reply receive(ZMQ.Socket socket) {
        String frame = socket.recvStr();
        if (frame == null) {
            return null;
        }
        while (!frame.equals("<IDS|MSG>")) {
            frame = socket.recvStr();
        }
        socket.recvStr(); // signature
        socket.recvStr(); // header
        JsonObject parent = JsonParser.parseString(socket.recvStr()).getAsJsonObject();
        socket.recvStr(); // metadata
        JsonObject content = JsonParser.parseString(socket.recvStr()).getAsJsonObject();
        return new Reply(parent.has("msg_id") ? parent.get("msg_id").getAsString() : null, content);
    }

    private static class Reply {
        final String parent;
        final JsonObject content;

        Reply(String parent, JsonObject content) {
            this.parent = parent;
            this.content = content;
        }
    }

    private static class EchoKernel extends BaseKernel {

        final List<String> evaluated = Collections.synchronizedList(new ArrayList<>());

        EchoKernel() {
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
            evaluated.add(source);
            if (source.equals("fail")) {
                try {
                    Thread.sleep(300); // time for the requests behind this one to arrive
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                throw new IllegalStateException("failed");
            }
            return source;
        }

        @Override
        public DisplayData inspect(String code, int at, boolean extraDetail) {
            return null;
        }

        @Override
        public ReplacementOptions complete(String code, int at) {
            return new ReplacementOptions(List.of("abc"), Math.max(0, at - 2), at);
        }

        @Override
        public String isComplete(String code) {
            return IS_COMPLETE_MAYBE;
        }
    }
}
