# Experiments

Design explorations that are worth keeping in view but are not part of what this project ships. Each lives in
its own directory with the files a reader wants -- a schema, its examples, a README stating the question and
what was learned -- and, where it made claims about the resolver, the probe tests that checked them.

**An experiment is compiled and run, not archived.** Its probes join `ltr8-tson-rest`'s test source set from here
(see `ltr8-tson-rest/build.gradle.kts`), so `./gradlew build` keeps them passing and a change in the library that
moves the ground under one fails a test rather than leaving a README that is quietly no longer true. That is
the `demo/schemas/` rule applied to design work: a document nobody exercises stops being true without telling
anyone.

**An experiment is not a commitment.** Nothing in `ltr8-tson-rest`, the adapters or the demos depends on one, and a
probe here failing after a library change is information, not a regression -- the right response may be to
update the experiment's conclusions, or to delete it. When one graduates into the project proper, or into spec
feedback, its directory says where it went and the parts that no longer earn a build are removed.

| Experiment | Question | Where it went |
|---|---|---|
| [`rpc/`](rpc/) | What is the wire form of a protocol -- a call and its return as parametric records applied per exchange -- and can TSON type a packet end to end with no code per service? | Not landed; first in the order of work after the descriptor. Its home when it lands is a transport-neutral `ltr8-tson-service` module, not `ltr8-tson-rest`. The orders protocol it calls is `ltr8-tson-rest`'s `OrdersExamples` fixture. |
| [`agent/`](agent/) | What does a plan of calls, and the agent it compiles to, need of a protocol? | The draft of the LLM-facing projection of a protocol (`BACKLOG.md`), and what it is built toward; it also presses on `service.tn`'s protocol layer from a direction that is not HTTP. |
| [`cognitive-load/`](cognitive-load/) | Which features of the schema syntax does an LLM read and write easily, and which does it get wrong? Measured feature by feature as a baseline before any variant is proposed, by the compiler grading generated schemas and by classification items over stripped layers. | A proposed protocol, not yet run; no probe of its own. Feeds tson-java's syntax decisions. |
| [`events/`](events/) | What is an event on a wire, what does subscribing to one look like on a connection that also carries calls, and how is that interaction documented and implemented with no code per service? Measured packet by packet over an in-memory connection. | Not landed. The packets, the event declaration and dispatch go with the service layer, beside `rpc/`; a server-sent event stream goes with the HTTP projection as `rest.stream` (`proposal/affordances.md`); the WebSocket projection is a peer of `rest.projection`. |
| [`instance/`](instance/) | What does a running deployment serve right now, as a listing of live objects keyed by concrete path that refers back into the service description, in a schema of its own apart from `deployment.tn` and the service layer? | Not landed. `instance.tn` imports `rest.tn`, which brings `service.tn`; for static routes a listing derives at startup and repeats the description, so what it adds is instances. |
