package org.dflib.jjava.jupyter.channels;

import org.dflib.jjava.jupyter.kernel.KernelConnectionProperties;
import org.dflib.jjava.jupyter.messages.HMACGenerator;
import org.dflib.jjava.jupyter.messages.Message;
import org.dflib.jjava.jupyter.messages.MessageType;
import org.dflib.jjava.jupyter.messages.reply.AbortedReply;
import org.dflib.jjava.jupyter.messages.reply.ExecuteReply;
import org.slf4j.LoggerFactory;
import org.zeromq.SocketType;
import org.zeromq.ZMQ;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class ShellChannel extends JupyterSocket {
    private static final long SHELL_DEFAULT_LOOP_SLEEP_MS = 50;
    private static final AtomicInteger SHELL_ID = new AtomicInteger();

    private volatile Loop ioloop;

    private final boolean isControl;
    private final JupyterConnection connection;
    private final long sleep;

    public ShellChannel(ZMQ.Context context, HMACGenerator hmacGenerator, boolean isControl, JupyterConnection connection, long sleep) {
        super(context, SocketType.ROUTER, hmacGenerator, LoggerFactory.getLogger(isControl ? "ControlChannel" : "ShellChannel"));
        this.isControl = isControl;
        this.connection = connection;
        this.sleep = sleep;
    }

    public ShellChannel(ZMQ.Context context, HMACGenerator hmacGenerator, boolean isControl, JupyterConnection connection) {
        this(context, hmacGenerator, isControl, connection, SHELL_DEFAULT_LOOP_SLEEP_MS);
    }

    private boolean isBound() {
        return this.ioloop != null;
    }

    @Override
    public void bind(KernelConnectionProperties connProps) {
        if (this.isBound())
            throw new IllegalStateException("Shell channel already bound");

        String channelThreadName = "Shell-" + SHELL_ID.getAndIncrement();
        String address = JupyterSocket.formatAddress(
                connProps.getTransport(),
                connProps.getIp(),
                isControl ? connProps.getControlPort() : connProps.getShellPort());

        logger.debug("Binding {} to {}.", channelThreadName, address);
        super.bind(address);

        ZMQ.Poller poller = super.ctx.poller(1);
        poller.register(this, ZMQ.Poller.POLLIN);

        this.ioloop = new Loop(channelThreadName, this.sleep, () -> {
            int events = poller.poll(0);
            if (events > 0) {
                handleMessage(super.readMessage(), channelThreadName);
            }
        });

        this.ioloop.onClose(() -> {
            logger.debug("{} shutdown.", channelThreadName);
            this.ioloop = null;
        });

        this.ioloop.start();

        logger.debug("Polling on {}", channelThreadName);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void handleMessage(Message<?> message, String channelThreadName) {
        ShellHandler handler = connection.getHandler(message.getHeader().getType());
        if (handler == null) {
            logger.warn("Unhandled message: {}", message.getHeader().getType().getName());
            return;
        }

        logger.debug("Handling message: {}", message.getHeader().getType().getName());
        List<Message<?>> queued = List.of();
        ShellReplyEnvironment env = connection.prepareReplyEnv(this, message);
        try {
            handler.handle(env, message);
        } catch (Throwable e) {
            // last-resort guard: nothing a handler throws may kill the channel loop
            logger.warn("Unhandled exception handling {}. {} - {}",
                    message.getHeader().getType().getName(),
                    e.getClass().getSimpleName(),
                    e.getLocalizedMessage());
        } finally {
            if (env.isMarkedForAbortQueued()) {
                // read before the deferred error reply goes out, so that a request sent in response to it isn't aborted
                queued = readQueued();
            }
            env.resolveDeferrals();
        }

        if (env.isMarkedForShutdown()) {
            logger.debug("{} shutting down connection as environment was marked for shutdown.", channelThreadName);
            this.connection.close();
            return;
        }

        for (Message<?> next : queued) {
            if (this.closed) {
                return;
            }
            if (next.getHeader().getType() == MessageType.EXECUTE_REQUEST) {
                abort(next);
            } else {
                handleMessage(next, channelThreadName);
            }
        }
    }

    private List<Message<?>> readQueued() {
        List<Message<?>> queued = new ArrayList<>();
        while ((super.getEvents() & ZMQ.Poller.POLLIN) != 0) {
            queued.add(super.readMessage());
        }
        return queued;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void abort(Message<?> message) {
        logger.debug("Aborting message: {}", message.getHeader().getType().getName());
        ShellReplyEnvironment env = connection.prepareReplyEnv(this, message);
        env.setBusyDeferIdle();
        env.reply(new Message(message, ExecuteReply.MESSAGE_TYPE, new AbortedReply()));
        env.resolveDeferrals();
    }

    @Override
    public void close() {
        if (this.isBound())
            this.ioloop.shutdown();

        super.close();
    }

    @Override
    public void waitUntilClose() {
        if (this.ioloop != null) {
            try {
                this.ioloop.join();
            } catch (InterruptedException ignored) {
            }
        }
    }
}
