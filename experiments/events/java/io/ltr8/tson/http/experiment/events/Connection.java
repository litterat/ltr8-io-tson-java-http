package io.ltr8.tson.http.experiment.events;

import java.util.ArrayDeque;
import java.util.Queue;

/**
 * One connection, as a WebSocket is one: a queue of TSON document text per direction, each message one packet. No
 * socket and no thread; a test moves the messages by pumping each end.
 */
record Connection(Queue<String> toServer, Queue<String> toClient) {

    static Connection open() {
        return new Connection(new ArrayDeque<>(), new ArrayDeque<>());
    }
}
