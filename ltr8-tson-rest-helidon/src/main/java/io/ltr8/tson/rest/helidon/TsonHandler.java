package io.ltr8.tson.rest.helidon;

import io.helidon.http.media.UnsupportedTypeException;
import io.helidon.webserver.http.Handler;
import io.helidon.webserver.http.HttpRouting;
import io.helidon.webserver.http.ServerRequest;
import io.helidon.webserver.http.ServerResponse;
import io.ltr8.tson.rest.TsonHttpCodec;
import io.ltr8.tson.rest.TsonHttpException;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

/**
 * What a Helidon route is written as: a function from one {@link TsonContext} to its response.
 *
 * <pre>{@code
 * routing.post("/orders", TsonHandler.asHandler(codec, tson -> {
 *     Order order = tson.readObject(Order.class);       // validated, or 400 with every diagnostic
 *     tson.respond(201, store(order));
 * }));
 * }</pre>
 *
 * <p>The boundary does the same four things as the JDK and Javalin adapters', and for the same reasons: it negotiates
 * {@code Accept} <b>before</b> the handler runs, writing the response and any problem in what it chose, maps a failure
 * through {@link TsonHttpException#from} and nowhere else, never overwrites a response the handler has already sent,
 * and writes whatever {@link TsonHttpException#problem()} returns -- which withholds what describes this deployment
 * rather than what carries a 5xx status, so a 500 and a 502/504 answer with status, type, title and the {@link
 * TsonHttpException#instance()} that names the occurrence in place of the account withheld, while a 501 still carries
 * the violations the read found, and no instance. The exception of every 5xx goes to a {@link System.Logger} named
 * after this class, under {@link TsonHttpException#logMessage}'s line, which carries the same instance wherever the
 * body did, so the id a client reports is what an operator searches the log for; a failure after the response was
 * sent is logged with no instance, since no body carried one.
 *
 * <p><b>{@link #install} is for the routes that are not written this way</b> -- including one using
 * {@link TsonMediaSupport}, where the read happens inside Helidon's own entity machinery rather than in a
 * handler. It registers the same failure mapping as a routing error handler, so one application answers
 * failures one way.
 *
 * <p>It also maps {@link UnsupportedTypeException}, which is how a 415 reaches a client on the media-support
 * path. A handler-driven read rejects a non-TSON body itself; an entity-driven one never gets that far --
 * Helidon looks for a reader, this adapter's says it does not support the type, and Helidon raises its own
 * exception before any code here runs. Without the mapping that surfaces as a 500, which blames the server for
 * a request the client got wrong.
 */
@FunctionalInterface
public interface TsonHandler {

    /** Handles one request. Throwing {@link TsonHttpException} is the ordinary way to answer with a failure. */
    void handle(TsonContext context) throws Exception;

    /** This handler as a Helidon {@link Handler}, with the error boundary in place. */
    static Handler asHandler(TsonHttpCodec codec, TsonHandler handler) {
        return (ServerRequest request, ServerResponse response) -> {
            TsonContext tson = new TsonContext(request, response, codec);
            try {
                tson.representation(codec.negotiate(tson.header("Accept")));
                handler.handle(tson);
                if (!tson.committed()) {
                    // A handler that returns without answering is a bug in the handler, not a request problem.
                    throw new IllegalStateException("handler returned without sending a response");
                }
            } catch (Exception e) {
                Boundary.fail(codec, tson, e);
            }
        };
    }

    /**
     * Registers this adapter's failure mapping on {@code routing}, so a {@link TsonHttpException} escaping any
     * handler -- including a plain Helidon one, or one reading through {@link TsonMediaSupport} -- becomes a
     * TSON problem body rather than Helidon's own error page. Routes built with {@link #asHandler} already
     * handle their own failures and are unaffected.
     */
    static void install(HttpRouting.Builder routing, TsonHttpCodec codec) {
        routing.error(TsonHttpException.class, (request, response, failure) ->
                Boundary.fail(codec, Boundary.context(request, response, codec), failure));
        routing.error(UnsupportedTypeException.class, (request, response, failure) -> {
            TsonContext tson = Boundary.context(request, response, codec);
            Boundary.fail(codec, tson, Boundary.unreadableEntity(codec, tson, failure));
        });
    }

    /** The shared failure rendering. Reached through {@link #asHandler} and {@link #install}. */
    final class Boundary {

        private static final Logger LOG = System.getLogger(TsonHandler.class.getName());

        private Boundary() {
        }

        static void fail(TsonHttpCodec codec, TsonContext tson, Exception failure) {
            TsonHttpException mapped = classify(failure);
            if (tson.committed()) {
                // Nothing can be sent: the handler already answered. Recording it is all that is left, and it
                // matters -- this is the case where a client sees a truncated body and no explanation.
                LOG.log(Level.ERROR, "failed after the response was already sent: " + tson.path(), failure);
                return;
            }
            if (mapped.status() >= 500) {
                LOG.log(Level.ERROR, mapped.logMessage(tson.path()), failure);
            }
            tson.respondProblem(mapped.status(), codec.writeProblem(mapped.problem(), tson.representation()));
        }

        /**
         * A context for a failure from a plain route, written in what {@code Accept} negotiates -- or TSON where it
         * negotiates nothing, since the failure being reported is not a 406 and a client that accepts neither
         * encoding is still owed a body in one of them.
         */
        static TsonContext context(ServerRequest request, ServerResponse response, TsonHttpCodec codec) {
            TsonContext tson = new TsonContext(request, response, codec);
            try {
                tson.representation(codec.negotiate(tson.header("Accept")));
            } catch (TsonHttpException notAcceptable) {
                // Stays TSON.
            }
            return tson;
        }

        /**
         * {@code failure} as a status, through the codec's own policy. Anything the policy declines to classify
         * is a fault in this server, which is what it means for {@code from} to rethrow rather than guess.
         */
        private static TsonHttpException classify(Exception failure) {
            if (failure instanceof TsonHttpException already) {
                return already;
            }
            if (failure instanceof RuntimeException runtime) {
                try {
                    return TsonHttpException.from(runtime);
                } catch (RuntimeException unclassified) {
                    return internal(unclassified);
                }
            }
            return internal(failure);
        }

        /**
         * Helidon could not read or write an entity. The exception carries only a message, so which side
         * failed is decided from the request: if the body was not something the codec reads, this is the
         * client's 415, and asking the codec produces exactly the message a handler-driven read would have
         * given. If the body was fine, the failure is on the write side -- no writer for the response type --
         * which is this server's problem, not the client's.
         */
        static Exception unreadableEntity(TsonHttpCodec codec, TsonContext tson, Exception failure) {
            try {
                codec.requireTsonBody(tson.header("Content-Type"));
            } catch (TsonHttpException unsupported) {
                return unsupported;
            }
            return failure;
        }

        private static TsonHttpException internal(Throwable cause) {
            return TsonHttpException.internalError(cause);
        }
    }
}
