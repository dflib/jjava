package org.dflib.jjava.jupyter.messages.reply;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.dflib.jjava.jupyter.kernel.display.DisplayData;
import org.dflib.jjava.jupyter.messages.ReplyType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ReplyStatusTest {

    static Stream<ReplyType<?>> replies() {
        return Stream.of(
                new KernelInfoReply("5.3", "test", "1.0", null, "", List.of()),
                new CommInfoReply(Map.of()),
                new HistoryReply(List.of()),
                new InspectReply(false, DisplayData.EMPTY),
                new CompleteReply(List.of(), 0, 0, Map.of()),
                new ExecuteReply(1, Map.of()),
                new InterruptReply(),
                ShutdownReply.SHUTDOWN,
                ShutdownReply.SHUTDOWN_AND_RESTART);
    }

    @ParameterizedTest
    @MethodSource("replies")
    public void statusIsOk(ReplyType<?> reply) {
        JsonObject json = new Gson().toJsonTree(reply).getAsJsonObject();
        assertEquals("ok", json.get("status").getAsString());
    }
}
