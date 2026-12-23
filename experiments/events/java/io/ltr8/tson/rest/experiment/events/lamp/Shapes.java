package io.ltr8.tson.rest.experiment.events.lamp;

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.stream.Stream;

/**
 * The Java shapes an event might take, one interface per candidate, each read by {@code DataBindContext.getProtocol}.
 * Everything is public, since bind takes its handles from the public lookup.
 */
public final class Shapes {

    private Shapes() {
    }

    /** A listener: one {@code void} method per event, each taking the event's payload record. */
    public interface LampEvents {

        void overheated(Heat heat);

        void cooled(Cooled cooled);
    }

    /** {@link LampEvents} and one event more, {@code melted}, which no protocol of the lamp declares. */
    public interface MeltingEvents {

        void overheated(Heat heat);

        void cooled(Cooled cooled);

        void melted(Heat heat);
    }

    /** A listener whose one method is spelt {@code overHeated}, found from the data's {@code over_heated}. */
    public interface BoilerEvents {

        void overHeated(Heat heat);
    }

    /** An event as a publisher the server returns, taking nothing. */
    public interface PublisherEvents {

        Flow.Publisher<Heat> overheated();
    }

    /** An event as a publisher the server returns, taking a subscription record. */
    public interface SubscribedPublisherEvents {

        Flow.Publisher<Heat> overheated(Subscription request);
    }

    /** An event as a {@code java.util.stream.Stream} of payloads. */
    public interface StreamEvents {

        Stream<Heat> overheated();
    }

    /** An event as an {@code Iterator} of payloads. */
    public interface IteratorEvents {

        Iterator<Heat> overheated();
    }

    /** An event as a promise of one payload. */
    public interface PromisedEvents {

        CompletionStage<Heat> overheated();
    }

    /** A bounded sequence of past events, answered whole. */
    public interface RecentEvents {

        List<Heat> recent(Window window);
    }

    /**
     * One interface holding both: {@code reading} and {@code dim} are exchanges a client calls, and {@code
     * overheated} is meant as an event the server emits.
     */
    public interface LampService {

        Reading reading();

        void dim(Level level);

        void overheated(Heat heat);
    }

    /** The exchanges of {@link LampService} alone, with its event kept in {@link LampEvents}. */
    public interface LampApi {

        Reading reading();

        void dim(Level level);
    }
}
