package org.dflib.jjava.jupyter.messages.reply;

import org.dflib.jjava.jupyter.messages.MessageType;
import org.dflib.jjava.jupyter.messages.ReplyType;

/**
 * The reply to a request that was skipped, because one before it failed with {@code stop_on_error} set.
 */
public class AbortedReply implements ReplyType<Object> {

    protected final String status = "aborted";

    @Override
    public MessageType<Object> getRequestType() {
        return MessageType.UNKNOWN;
    }

    public String getStatus() {
        return status;
    }
}
