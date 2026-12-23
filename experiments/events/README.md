# `events.tn` -- what a server sends unasked, on a connection that also carries calls

**Status: not landed; a design experiment beside `rpc/`, whose packet world it extends.** `rpc/` says what calling an
exchange looks like on a wire. This says what the server's output looks like when no call of the same shape asks for
it: an event delivered under a subscription, and the items of a streamed response. The protocol it is measured against
is a small lamp written here, since the orders fixture has no events, and every packet is read, written and dispatched
through a `Tson` over an in-memory connection.

**Where it lands, if it lands.** The transport-neutral part -- the packets, the event and streamed-exchange
declarations, dispatch from a packet through the join -- goes with the service layer, which is expected to move into
tson-java. A server-sent event stream is a `rest.stream` endpoint and goes with the HTTP projection
(`proposal/affordances.md`, Idea 1). The WebSocket projection is a peer of `rest.projection` in a schema and module of
its own, served by the adapters whose frameworks have a WebSocket server.

## The question

What is an event on a wire, what does subscribing to one look like on a connection that also carries calls, and how is
that interaction documented and implemented with no code per service?

A WebSocket carries messages both ways and has one HTTP-level fact once upgraded, its subprotocol name (RFC 6455
§11.3.4). There are no verbs or paths per exchange, so the address is in the message: this is `rpc/`'s packet world, not
the HTTP projection's.

## The design

**The packets.** [`events.tn`](events.tn) declares its parametric records under its root map `events`:

- `events.event => <P> { interface: uri  event: text  subscription?: text  seq?: uint64  payload?: P }` -- one event,
  addressed as a call is (the schema declaring it and its name there), naming the subscription it is delivered under
  and its place in that subscription's order.
- `events.item => <I> { id: text  seq?: uint64  item: I }` -- one item of a streamed response, correlated to its call by
  the call's `id`. The sequence ends with the exchange's ordinary `return` carrying the same `id`.

Both are closed per declaration by the wire schema, as `rpc.tn`'s `call` and `return` are per exchange.
[`lamp-wire-1.tn`](lamp-wire-1.tn) is the lamp's: `overheated_event => events.event<heat> & { event: = overheated }`,
`recent_item => events.item<heat>`, and `rpc.tn`'s closings beside them. What it adds over `orders-wire-1.tn`:

- **Each call and event pins its address.** `dim_call => call<level> & { method: = dim }` makes a packet whose tag and
  address disagree a `FIELD_FIXED` refusal, so the redundancy `rpc/` keeps is checked rather than trusted. The cost: a
  closing composed with its pin is no application, so `applicationOf` names no parametric record it closes.
- **Each direction is a choice** of the packets it carries: `to_server` the calls, `to_client` the returns, items and
  events. A peer reads every message as the choice its side receives, so a packet sent the wrong way round is no
  variant.

**`events.tn` stands beside `rpc.tn`, not over it.** Neither record names `call` or `return`: an event has no call, and
an item reaches its call through a text both carry. The stream's end is tied to its items in the wire schema, where the
protocol is known. Importing `rpc.tn` would add nothing either record uses, and would bind a transport carrying events
alone -- a webhook, a server-sent event stream -- to call packets it never sends.

**Subscribing is a call.** `subscribe => { request: subscription  response: subscribed }` is an ordinary exchange; what
makes it a subscription is that its implementation opens an emitter and answers the subscription's name, which every
event delivered under it then carries. Selection (which events, for which lamp) is the subscribe request's fields and
the implementation's business.

**The readings of "event", kept apart.**

- *A notification*: output the server initiates with no per-call request. On the wire, an `events.event` packet. In
  Java, a listener interface: bind reads it as request-only exchanges, the server emits through a `Proxy` over it, and
  the client receives through bind's handler over its own implementation. It asks nothing of bind.
- *A streamed response*: a request answered by a sequence, then an end. On the wire, `events.item` packets then the
  `return`. In Java, bind refuses a publisher-returning method, so the method is request-only to bind and its items go
  out through a feed: a listener-shaped interface (`LampFeed`, one method per streamed exchange taking its item type)
  whose proxy takes the call's `id` from a `ScopedValue` the server binds around the handler, as `design/invoke.md`
  binds per-call context. An item emitted after the handler returns finds no call in scope and is refused.

**How it is documented: by the protocol, the generated wire schema and a very small projection.**
[`socket.tn`](socket.tn) is the experiment's description layer, edited into neither `service.tn` nor `rest.tn`. Its
`socket.projection` is `{ binds: [meta.ref<service.protocol>]  emits?: [...]  path: rest.path_template  subprotocol }`:
nothing per exchange, since a message on the socket is a packet of the protocol's wire schema and is addressed in
itself. Events can be declared either way, both loaded:

- **(a) A protocol type composing the real one**, `socket.protocol => service.protocol & { events?: socket.events }`,
  with `socket.event => { payload?: meta.type_ref }`, and a streamed exchange as `socket.stream => service.exchange & {
  items: meta.type_ref }` ([`lamp-socket-1.tn`](lamp-socket-1.tn)). One protocol; an event is
  `lamp.events.overheated`; direction is the field a declaration sits in; the projection binds the one protocol.
- **(b) Events as a second `!service.protocol` of request-only exchanges** which the subscriber serves and the server
  calls, the projection's `emits` saying which protocols run that way round; a streamed exchange's item type is
  `@socket.items:heat` on its key ([`lamp-1.tn`](lamp-1.tn)).

**(a) reads best and (b) is what runs.** (a) says in one place what the service is, and every fact sits in the schema
that owns it. (b) splits one service into protocols that nothing but the projection tells apart, and puts the item
type of a streamed exchange in an annotation its signature does not carry. But (a) is refused by everything that reads a
protocol by its type's name -- the join and the description reader -- and its streamed exchange cannot bind into a
`Protocol`, `Exchange` being a record class; so the probes' interaction runs on (b). Landed, (a) would be fields, not
subtypes: `events?` on `service.protocol`, and an item type on the exchange.

**How it is implemented in Java, on both ends** ([`PacketServer`, `PacketClient`,
`Packets`](java/io/ltr8/tson/rest/experiment/events/)). None names a lamp type. Dispatch from a call document is not
built in the main code (`BACKLOG.md`, "After the join"); this is the minimum drafted to measure the interaction.

- *Server.* A message is read whole as `to_server`; the pinned `method` finds the exchange in the join; the request is
  written back to text and read as its declared type into the bound record; the handler runs with the call bound in a
  `ScopedValue`; the return is written. An emitter is a proxy over a joined listener, writing event packets under a
  subscription, named as the schema names each event through a search of the join (the lookup back from a
  `DataExchange` to its `TsonExchangeName` the join does not offer).
- *Client.* A stub over the same interface writes a call packet, runs the transport and reads until its return. Every
  message is read as `to_client` and routed by its tag through a table built from the protocols when the client is
  wired: a return completes the open call its `id` names, an item goes to the feed while that call is open, an event to
  the listener through bind's handler. An item or a return for a call that is not open is refused.
- *Writing* is text around the object writer's payload: a closed parametric record has no class of its own, and one per
  closing would be code per service. *Reading* a payload twice -- the packet by the tree reader, the payload again into
  its record -- is because nothing public binds a sub-value of a tree read. The payload is bound in the wire schema's
  scope, not the description's: a description is no scope for a bind-mode read until every value it declares binds.

## What is measured

`EventBindProbe` is Java against `ltr8-bind`:

- A listener interface is a `DataProtocol` of request-only exchanges, and a handler over an implementation delivers
  (`EventBindProbe.aListenerInterfaceIsAProtocolOfRequestOnlyExchanges`); a `Proxy` over it, from public API alone, is an
  emitter, the exchange's name Java's spelling (`EventBindProbe.aProxyOverTheListenerEmitsEachCallAsAnExchangeAndItsRecord`).
- `Flow.Publisher`, `Stream` and `CompletionStage` returns are refused, "a response is a value and not a promise of
  one", and `Iterator` for want of a descriptor (`EventBindProbe.aPublisherStreamOrPromiseReturnIsRefused`); a `List`
  is an array response (`EventBindProbe.aBoundedListIsAnExchangeAnsweringAnArray`).
- Bind cannot tell a `void` command from an event
  (`EventBindProbe.oneInterfaceHoldingExchangesAndEventsCannotTellThemApart`); the join accepts a listener against
  request-only exchanges (`EventBindProbe.theJoinAcceptsAListenerAgainstRequestOnlyExchanges`), and an `events` field on
  `service.protocol` itself is refused at load (`EventBindProbe.aProtocolWithAnEventsFieldIsRefusedAtSchemaLoad`).

`EventSchemaProbe` is the schemas:

- Every document resolves (`EventSchemaProbe.everyDocumentResolves`). An event, an item and a return are typed by the
  protocol's own records; `celsius: hot` is `ATOM_FORM_INVALID` at `/payload/celsius`
  (`EventSchemaProbe.aPacketIsTypedByTheProtocolsOwnTypes`).
- An undeclared event is no type of the wire: `UNKNOWN_TYPE` on validation, and read as `to_client`, *'melted_event'
  names no type of the scope holding 'to_client', where its tag is read -- expected one of [reading_return, …]*
  (`EventSchemaProbe.anUndeclaredEventIsNoTypeOfTheWire`).
- A packet sent the wrong way: *'cooled_event' is not a declared variant of 'to_server' -- expected one of
  [reading_call, dim_call, subscribe_call, recent_call], or a type that IS-A exactly one*
  (`EventSchemaProbe.eachDirectionIsAChoiceOfThePacketsItCarries`).
- A pinned address: *'method' is fixed on 'dim_call' and cannot be given another value*, `FIELD_FIXED` at `/method`;
  omitted, it is `FIELD_REQUIRED`; and `applicationOf` answers nothing for a pinned closing
  (`EventSchemaProbe.aPacketPinsItsAddress`).
- **A return closed over `void` carries its response as `!void _`.** A bare `_` is read as the field's absence, *'response'
  on 'recent_return' admits no absence*, and `{}` is *expected the void sentinel '_' for void*
  (`EventSchemaProbe.aVoidResponseIsWrittenTagged`). This holds for `rpc.tn`'s `cancel_order_return` too, whose
  successful return `RpcProbe` never writes.
- (a) loads, admitting a value tagged `!socket.stream` where `exchanges` wants a `service.exchange`; bound to a record of
  its own the entry stays a tree while the stream is in it, and binds without it
  (`EventSchemaProbe.aComposedProtocolLoadsAndAdmitsAStreamedExchange`). The resolver admits it at a
  `meta.ref<service.protocol>`, in a socket projection's `binds` and a rest projection's; the join refuses it, *'lamp'
  of '…' is a value of 'socket.protocol', not an entry applying service.protocol*, and the description reader refuses
  the rest projection, *'lamp_http' binds 'lamp', whose value is not a bound …Protocol but is held as TsonRecord*
  (`EventSchemaProbe.aComposedProtocolIsAdmittedByReferenceAndRefusedByWhatReadsItByName`).
- (b) loads and joins, and `@socket.items` arrives as a `TypeRef` (`EventSchemaProbe.eventsAsASecondProtocolJoinToday`).
- The projection reads as a path, a subprotocol and its protocols; *'socket.subprotocol': 'lamp v1' does not match the
  required pattern*, and a relative path misses `rest.path_template`'s
  (`EventSchemaProbe.theProjectionIsAPathASubprotocolAndItsProtocols`).
- *'lamp_socket' is a value of the type 'socket.projection', and the bind context binds no class for it -- …* when a
  payload is bound in the description's scope (`EventSchemaProbe.aDescriptionIsABindScopeOnlyWhenEveryValueBinds`).
- The wire schema is derived from `lamp-1.tn` and the hand-written file held to it, reading each closing's fields and
  pinned values since a pinned closing names no application (`EventSchemaProbe.theWireSchemaIsWhatTheProtocolDetermines`).

`EventConnectionProbe` is the interaction, end to end:

- A call through the stub is dispatched through the join and bind's handler and answered by a return; `dim` answers
  `!dim_return { id: x1  response: !void _ }` (`EventConnectionProbe.aCallIsDispatchedThroughTheJoinAndAnsweredByAReturn`).
- `subscribe` opens an emitter; each event is a packet naming the subscription, numbered from one, delivered to the
  client's listener (`EventConnectionProbe.aSubscribeOpensAnEmitterAndEachEventReachesTheClientsListener`).
- `recent` writes its items, `seq` from zero, then its return, and the client's feed receives them
  (`EventConnectionProbe.aStreamedResponseIsItemsThenTheReturn`).
- An undeclared event: an emitter over a listener with an extra method is refused at startup by the join,
  *…MeltingEvents.melted is no exchange of 'lamp_events' in '…', which declares [overheated, cooled]*, and a received
  packet by the reader
  (`EventConnectionProbe.anUndeclaredEventIsRefusedAtStartupAndOnReceipt`).
- A payload violating its type: *'int32': 'hot' is not a valid integer*, at `/payload/celsius`, nothing delivered
  (`EventConnectionProbe.aPayloadViolatingItsTypeIsRefusedAtItsPath`).
- An item after the end, at both ends: *LampFeed.recent emitted an item with no call in scope*, and *'recent_item' for
  call c1, which is not open* (`EventConnectionProbe.anItemAfterTheEndIsRefused`). No schema can state it: a document
  is judged alone.
- A packet sent the wrong way, and a call whose tag and address disagree, are refused before dispatch
  (`EventConnectionProbe.aPacketSentTheWrongWayIsRefused`, `EventConnectionProbe.aCallWhoseTagAndAddressDisagreeIsRefused`).

## What the precedents contributed

The shapes resemble the following, worth checking against their specifications before anything lands:
JSON-RPC 2.0's notification (a message no reply answers), GraphQL over WebSocket's per-operation item and completion
messages keyed by the operation's id, gRPC's server stream (frames of one type, then one end status), and WAMP's
subscription acknowledged with an id that later events carry.

## Order of work

The notification needs nothing of bind and can go first: `events?` on `service.protocol` and a declaration type in
`service.tn`; the join of an `events` namespace to a listener interface, with the lookup back from a `DataExchange` to
its name; the wire generator emitting `_event` closings with pinned addresses. Then dispatch from a packet in the
service layer (`rpc/`'s first item), with this experiment's server and client as its draft. Then a `rest.stream` for
server-sent events in the JDK adapter, which can serve it as a chunked response. The WebSocket projection, and serving
it in Javalin and Helidon over a real socket, after. A streamed response joined to a Java method waits on bind admitting
a sequence-valued response; the feed is the stand-in until then.

## Open questions

- **One event or several per subscription.** Here a subscription delivers every event of the protocol and the
  implementation selects; a subscription naming its events (a list of `meta.ref` to events) is the alternative.
- **Selection: a subscribe request's field, or a payload field?** `/lamps/{id}/events` asks which lamp. In the packet
  world the request record carries it (`subscription.topic` here); on a stream endpoint with no request, a path variable
  could only select on a field of the payload (`proposal/affordances.md`, "What an event kind asks of bind", point 2).
- **Correlation and ordering.** An item carries its call's required `id`, but `rpc.tn`'s `call.id` is optional, and a
  multiplexed connection needs it present; whether the wire schema restates it required is unmeasured. `seq` orders
  the events of a subscription and the items of a call; nothing checks it, and it earns its place only once a
  subscription can resume after a reconnect.
- **An error after the first item.** The stream ends with the exchange's `return`, whose `error` or `fault` arm can end
  it early, after items the client has already acted on. Whether a declared error mid-stream is that, or an item-level
  error the sequence continues past, is unsettled; and the draft writes no fault, since what status a fault carries off
  HTTP is a policy question this experiment does not answer.
- **Backpressure and cancellation.** No packet cancels a call or ends a subscription, and a WebSocket has no flow control
  above TCP. An `unsubscribe` exchange and a cancel packet naming a call's `id` are the candidates.
- **Webhooks.** In reading (b) the subscriber serves `lamp_events`: served over HTTP at a URL the subscribe request
  supplies, that is a webhook, and the event a call to the subscriber. In reading (a) a webhook needs a mapping from an
  event to a call. This may decide between them.
- **The wire schema per message.** Every packet here carries `!!import`; a socket could fix the wire schema once at the
  upgrade, by the subprotocol, and send bare tagged values.
- **The reference adapter cannot serve a WebSocket.** `com.sun.net.httpserver` has no WebSocket server, so
  `ltr8-tson-rest-jdk` can serve server-sent events and not a socket; Javalin and Helidon can. A real socket is a second
  stage, in an adapter's test tree, driven by `java.net.http.WebSocket` as the HTTP suites are driven by `HttpClient`.
- **Pin or application.** A pinned closing checks the address and names no parametric record it applies;
  whether a generated wire schema pins, and how a generator's check then reads it, is open.

## Files

- `events.tn` -- the packets: `events.event` and `events.item`, closed per declaration.
- `socket.tn` -- the description layer: an event declaration, a protocol composing `service.protocol` with `events`, a
  streamed exchange, the `items` annotation, and `socket.projection`.
- `lamp-types-1.tn` -- the lamp's payload records, shared by its descriptions and its wire schema.
- `lamp-1.tn` -- the lamp in reading (b), the form that joins; `lamp-socket-1.tn` -- the lamp in reading (a).
- `lamp-wire-1.tn` -- the lamp's wire schema, pinned addresses and a choice per direction: what a generator emits.
- `java/…/experiment/events/` -- `EventBindProbe`, `EventSchemaProbe`, `EventConnectionProbe`; the draft `Connection`,
  `Packets`, `PacketServer` and `PacketClient`; `LampExamples`, the documents and their `Tson`; the lamp's records and
  interfaces under `lamp/`, and the bound records of `socket.tn` under `socket/`.
