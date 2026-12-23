package org.dflib.jjava.jupyter.channels;

import org.dflib.jjava.jupyter.kernel.KernelConnectionProperties;
import org.dflib.jjava.jupyter.messages.MessageType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.zeromq.SocketType;
import org.zeromq.ZMQ;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class JupyterConnectionCloseTest {

    private JupyterConnection connection;
    private ZMQ.Context clientContext;
    private ZMQ.Socket client;

    @BeforeEach
    void connect() throws Exception {
        int[] ports = freePorts(5);
        connection = new JupyterConnection(new KernelConnectionProperties(
                "127.0.0.1", ports[0], ports[1], ports[2], ports[3], ports[4], "tcp", "hmac-sha256", ""));

        clientContext = ZMQ.context(1);
        client = clientContext.socket(SocketType.DEALER);
        client.setLinger(0);
        client.connect("tcp://127.0.0.1:" + ports[1]);
    }

    @AfterEach
    void disconnect() {
        client.close();
        clientContext.close();
    }

    @Test
    public void close_channelInUse() throws Exception {
        CountDownLatch handling = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CompletableFuture<Boolean> closedWhileInUse = new CompletableFuture<>();

        connection.setHandler(MessageType.KERNEL_INFO_REQUEST, (env, message) -> {
            handling.countDown();
            await(finish);
            closedWhileInUse.complete(connection.shell.closed);
        });
        connection.connect();
        sendKernelInfoRequest();
        await(handling);

        Thread closing = new Thread(connection::close);
        closing.start();

        // long enough for "close" to get to waiting for the shell channel
        closing.join(500);
        finish.countDown();

        assertFalse(closedWhileInUse.get(), "The socket was closed while its own thread was using it");
        closing.join();
        assertTrue(connection.shell.closed);
    }

    @Test
    public void close_waitingForInput() throws Exception {
        CountDownLatch handling = new CountDownLatch(1);

        connection.setHandler(MessageType.KERNEL_INFO_REQUEST, (env, message) -> {
            handling.countDown();
            env.readFromStdIn("? ");
        });
        connection.connect();
        sendKernelInfoRequest();
        await(handling);

        connection.close();
        connection.waitUntilClose();
        assertTrue(connection.stdin.closed);
    }

    @Test
    public void close_afterLoopFailure() throws Exception {
        connection.connect();

        // a message with a header that isn't JSON is beyond what the shell loop can handle
        client.sendMore("<IDS|MSG>");
        client.sendMore("");
        client.sendMore("not a header");
        client.sendMore("{}");
        client.sendMore("{}");
        client.send("{}");
        connection.shell.waitUntilClose();

        assertTrue(connection.shell.closed);
        connection.close();
    }

    private void sendKernelInfoRequest() {
        client.sendMore("<IDS|MSG>");
        client.sendMore("");
        client.sendMore("{\"msg_id\":\"1\",\"username\":\"u\",\"session\":\"s\",\"date\":\"2026-01-01T00:00:00.000000Z\"," +
                "\"msg_type\":\"kernel_info_request\",\"version\":\"5.3\"}");
        client.sendMore("{}");
        client.sendMore("{}");
        client.send("{}");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int[] freePorts(int count) throws IOException {
        ServerSocket[] sockets = new ServerSocket[count];
        int[] ports = new int[count];
        for (int i = 0; i < count; i++) {
            sockets[i] = new ServerSocket(0);
            ports[i] = sockets[i].getLocalPort();
        }
        for (ServerSocket socket : sockets) {
            socket.close();
        }
        return ports;
    }
}
