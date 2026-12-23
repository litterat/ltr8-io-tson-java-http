# What an adapter owes the codec

The error boundary every adapter owns, the concurrency shape the demos run under, and why the three adapter test suites
are near-copies. Current form only. The codec side is `design/codec.md`; the demos are `design/demos.md`.

**Invariants**

- Negotiate `Accept` before the handler runs and hold the `Representation`; map every failure through
  `TsonHttpException.from`, and call `methodNotAllowed` or `internalError` for the two outcomes the adapter itself
  finds, deciding no status; never overwrite a committed response; write what `problem()` returns
  without judgement of your own.
- Read a list field's every field line and pass them to `TsonHttpCodec.fieldValue`, never the first line alone: a
  sender's later `TSON-Schema` lines would go unchecked. The near-copy suites cover it
  (`aSchemaHeaderOnTwoFieldLinesIsOneList`, `anAcceptOnTwoFieldLinesIsOneList`).
- A handler that returns without answering is a 500, never a silent 200.
- Every adapter shares one `TsonHttpCodec` across request threads, and the concurrency suites are the only tests that
  would notice a codec wrong under concurrency. Keep them green and add to them, not around them.
- The three adapter suites and the three schema-handler suites ask the same questions. A case added to one is added
  to all three.
- A difference between adapters is real only if it survives a test that depends on neither framework's buffering.

## What an adapter owes the codec

`ltr8-tson-rest-jdk` sets the pattern the other two adapters follow. An adapter is a translation layer and holds
no TSON knowledge of its own; what it *does* own is the error boundary, and that boundary has four jobs:

1. **Negotiate `Accept` before the handler runs**, through `TsonHttpCodec.negotiate`, and hold the
   `Representation` it returns for the rest of the request. Every route produces TSON, and JSON too where the
   codec was built `acceptingJson`, so a client that will take neither is told before the work is done — and
   only the boundary can make that unforgettable. The response and any problem are written in what it chose.
2. **Map a failure through `TsonHttpException.from`, and decide no status.** An adapter never re-decides a status;
   for a method a route does not answer it calls `TsonHttpException.methodNotAllowed`, and for what `from` declines to
   classify, a fault in this server, it catches the rethrow and answers `TsonHttpException.internalError`, the one
   500 shape (type `internal-error`, no detail, a fresh `instance`), logging the cause itself.
3. **Never overwrite a committed response.** Status and headers go out together, so after a handler has
   answered, a later failure cannot become a 500 — attempting it throws inside the boundary and loses the
   original. Log it and close instead. `TsonExchange.committed()` is how the boundary knows.
4. **Write what `TsonHttpException.problem()` returns, and make no judgement of your own.** An internal
   message can name a bound Java class, a path, an internal host or a query, and a client is not the audience —
   but **that is a rule about content, and it lives in `ltr8-tson-rest`**, because an adapter that decided it would
   be one security filter existing as three near-copies, free for one of them to drift lenient. There is no
   unredacted overload for the same reason. The boundary logs the failure with its cause through a `System.Logger`,
   which keeps that module dependency-free, under `TsonHttpException.logMessage(handling)`: `<status> handling <path>,
   instance urn:uuid:…` for every status that carries an instance (a 5xx other than 501), and the status and path
   alone otherwise. A client quotes the id from the body and an operator finds the cause by it in the log;
   there is no debug switch, since detail never reaches the wire.
   The committed-response line ("failed after the response was already sent") has no id.
   `aServerErrorsInstanceIsTheOneItsLogLineCarries` and, for a 502 and a 504,
   `aSchemaOriginFailuresInstanceIsTheOneItsLogLineCarries`, in all three adapter suites, match the body's id against
   the captured log record over real HTTP.

   **Not a rule about 5xx**: the filter asks whom a message is about, and a 501 shows the difference. That status
   says the request was fine and this server could not check it, so the violations the read *did* find are the
   client's to act on and are carried, with the detail saying the list is incomplete. Without them a sender has
   nothing to act on, and its next request is byte-for-byte the same one. A 500 (our wiring) and a 502/504 (our
   dependency) answer with status, type, title and `instance` alone. The filter
   runs at two levels — the failure's
   own account, then each diagnostic — because a gap outranks a fetch failure, so a 501's list can carry a
   `SCHEMA_UNREACHABLE` naming a host beside violations that are the sender's. **Do not key it on
   `Diagnostic.Code.verdict()`**: that asks whether the document was judged, this asks whom the message is
   about, and they cut differently in both directions — `NOT_IMPLEMENTED` is not a verdict and is disclosed.
   A 4xx is the opposite throughout: its detail and diagnostics are the entire point.

A handler that returns without answering is a bug in the handler, so it is a 500 rather than a silent 200.

**A `com.sun.net.httpserver` with no executor is serial**: it runs every handler on its dispatch thread, so two
handlers never run at once, and `OrderServerConcurrencyTest` driving client threads at it could not catch a race in
the shared codec. The demo therefore sets a virtual-thread executor. **Virtual threads, not a pool**:
`HttpServer.stop()` does not shut down an executor you hand it, so a platform-thread pool keeps its
non-daemon threads alive and the JVM never exits.

**No lock is taken on the read or write path**, measured rather than assumed: 48,000 requests across 8 threads
produced 1416 contended monitor entries and not one of them has a tson frame. The `synchronized` methods that
exist are on the resolve and register paths, which run at startup on one thread. That is the "build during
startup, then share for reads" shape working.

**Reading the throughput numbers.** The harnesses put
client and server in one JVM, so a single request stream already costs ~3.7 of 16 cores — client, server, GC
and JIT together. Scaling therefore tops out near 16/3.7 ≈ 4x, which is what both adapters show
(10.5k req/s on one thread, 43k on sixteen, at 14 of 16 cores — saturated). **That is a property of the
measurement, not of the library.** Two mistakes to avoid: comparing runs that differ in more than one
variable (a serial server at 8 client threads against a concurrent one at 8 is not a scaling curve), and
trusting a `ps` sample for CPU: use `OperatingSystemMXBean.getProcessCpuTime` over the timed region, which shows a
saturated machine where a `ps` sample can suggest it is at a fifth.

**A shared `HttpClient` costs 16–23%** at four threads and up, so a load generator that shares one measures
itself as much as the server. Both harnesses take a flag for a client per thread, built and warmed before the
timed region.

**Concurrency is tested, not assumed.** Every adapter shares one `TsonHttpCodec` across request threads, and
every other test in this repo is single-threaded — so a codec wrong under concurrency would pass all of them.
`TsonHttpCodecConcurrencyTest` and each adapter's
`demo/OrderServerConcurrencyTest` close that gap, and each task checks its own result: the failure worth
looking for is a crossed or torn value, not a call that threw. A race in the library's shared state, such as
`DataBindContext`'s descriptor resolution, surfaces here and nowhere else in this repo. Keep them green, and add to
them rather than around them.

**The adapter test suites are near-copies on purpose.** `TsonJdkAdapterTest`, `TsonJavalinAdapterTest` and
`TsonHelidonAdapterTest` ask the same questions and assert the same answers, because three adapters over one
codec should be indistinguishable from a client's side and the only way to show that is to ask them the same
things. When adding a case to one, add it to all three. The same goes for the three schema-handler suites,
each of which ends with the same serve-then-fetch loop. The schema-handler suites match one for one except that
Javalin has no 405 case: Javalin routes by method, so a method with no route never reaches the handler's method check.
It answers 404, or a `text/plain` 405 with no `Allow` header under `prefer405over404`. Register every route before
`start(port)`: Javalin does not promise that a route added after start is live. A HEAD reaches the schema handler only
where `app.head` is registered beside `app.get`; otherwise Javalin answers an empty `text/plain` 200 itself, and the
demo and the handler's Javadoc example register both.

**Where they legitimately differ, and how to tell.** `com.sun.net.httpserver` chunks whatever it is given a
length of 0 for; Jetty holds a short response in its buffer, discovers the length, and sends a
`Content-Length` after all. Both are correct HTTP and a client must depend on neither — which is why the
streaming test uses a body past Jetty's buffer, so it asserts that the document was streamed rather than
asserting a framework's buffering habit. A difference that survives that treatment is worth writing down
here; one that does not is a bad test.

**Javalin's request header size bounds the TSON 431.** Jetty's default `requestHeaderSize` is 8 KiB, below the
[TSON-DATA] §9.1 reference bound, so by default Jetty answers an overlong `TSON-Schema` header with its own 431 and no
problem body before the adapter's error boundary runs. An operator raises it above the bound for the problem body to be
reachable; `TsonJavalinAdapterTest.start` does so with `config.jetty.modifyHttpConfiguration`. The JDK and Helidon
defaults pass.


