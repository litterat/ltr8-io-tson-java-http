# `rpc.tn` -- the wire form of a protocol

**Status: not landed, and first in the order of work after the descriptor.** `service.tn` describes a
protocol, `rest.tn` a web service over it, and the endpoints of both; this is what calling an exchange of that protocol looks
like on a wire. The protocol it is measured against is the orders example that ships as `ltr8-tson-rest`'s test fixture
(`OrdersExamples`, under `ltr8-tson-rest/src/test/resources/io/ltr8/tson/rest/orders/`), so this directory holds only
what is its own: the packet schema, the wire schema a generator would emit for that protocol, and the probe.

**Where it lives when it lands: not `ltr8-tson-rest`.** The packet, dispatch and the processor are transport-neutral. A
protocol + packet + dispatch belong in `ltr8-tson-service`, with `ltr8-tson-rest`'s adapters becoming the http
gateway over it -- and the RPC transport over HTTP is then itself one rest projection with a single endpoint,
described in the same vocabulary.

## The question

A protocol is the canonical, transport-neutral layer, and a rest projection is one projection of it. What is the other
projection -- the packet a call is when nothing is translating it -- and can TSON type it end to end with no code
per service?

## The design

[`rpc.tn`](rpc.tn) declares two parametric records: `call => <Req> { … }` -- address `(interface !!id, method key)`, the
protocol schema and the exchange's key, correlation `id`, `deadline`, opaque `meta`, the exchange's `request` -- and
`return => <Resp, Err> { … }`, exactly one of `response`, a declared `error` (a typed value composing
`problem.details`, its status pinned on the type) or a `fault` (the transport's or processor's own `problem.details`,
its `type` from the same closed set the HTTP problem types use).

**Both are closed once per exchange by a wire schema derived from the protocol** -- `place_order_call =>
call<new_order>`, `place_order_return => return<order, sku_not_found>`, a choice of errors where an exchange declares
several (declared as an entry of its own, since an argument is a name), `return_plain` where it declares none. `call`
and `return` are parametric records (`meta.record` with `parameters`) that no position names bare and nothing is
read or written against; each declaration naming an application is its entry, an ordinary closed record.
[`orders-wire-1.tn`](orders-wire-1.tn) is that schema for the orders protocol, written by hand to show what a
generator emits. A packet is then `!place_order_call { … }`: a fully typed
document whose request the resolver checks against the protocol's own types, with `rpc.tn` importing no service's
types. The wire schema is deterministic in the protocol, so it is generated, published at its own identity, and
fetched like any other; `RpcProbe.theWireSchemaIsWhatTheProtocolDetermines` derives it from the protocol and
holds the hand-written file to it, which is the check a generator makes unnecessary.

**Both gateways translate into this.** A rest projection describes a translator, not a server: `TsonServiceDescription` is
its table, and `TsonRequestPlacement` run in reverse -- `id` from the path segment, `order_query` from the query string,
`order` from the body beside `Idempotency-Key` -- is its request path, producing a `call`. Which is why a generic gateway
process can read a rest projection and an RPC address and need no code per service. An agent processor
(`experiments/agent/`) does the same for several calls in one request. In-process Java dispatch is the first
transport: an `Orders` implementation wires to the protocol once, and everything else translates into a call.

**The exchange's address is a content-addressed identity**: the protocol schema's `!!id` and the exchange's key,
unambiguous across every service a gateway fronts, versioned by the identity, with no registry and no numeric ids --
and redundant with the closed type's name, kept because a packet should say where it is going without anyone parsing
a type name. (See the first open question: the pair is not yet unambiguous.)

**What the precedents contributed.** gRPC: the closed set of transport-level statuses, the deadline, and
frames-plus-end-status for a stream -- but no self-contained packet, its outcome in HTTP/2 trailers. JSON-RPC 2.0:
the self-contained envelope, the correlation id, and batch -- but an unnamespaced `method`, untyped `params`, and no
dataflow between batched calls. Cap'n Proto RPC: promised answers -- a call may name an earlier call's result by
question id and a path of field reads into it -- which is the agent plan's wiring as a shipped protocol. Avro RPC:
errors declared per method and returned as typed values, not codes. Connect/Twirp: the HTTP/1.1-friendly unary shape
and an enveloped end-of-stream frame. Taken from none of them: numeric method ids -- the identity URI plus key
carries more for the same purpose.

**Two things TSON has that they lack, and the packet leans on both.** Parametric records closed per exchange give a typed
envelope with no per-service code: the packet is checked end to end by the resolver -- `quantity: two` in a call is
an `int32` violation at `/request/order/quantity`, an error's fixed `status` is enforced, and where an exchange
declares several errors the value carries the error's tag. And an exchange's address is a
content-addressed identity -- versioned, unambiguous across every service a gateway fronts, with no registry.

**Dependent fields do not replace the per-exchange closure.** A record field typed `kind!` is read per instance against the
type its sibling `kind` names, so one generic envelope, `call => { method: meta.ref<service.exchange> request?: method! }`,
would type the request by the exchange the packet addresses. It is refused: a sibling is typed by a reference over a
constructor (`meta.type_ref`, a `meta.ref<C>`) or by `meta.type_expr`, and `meta.ref<service.exchange>` names values
([TSON-SCHEMA] §5.2). What the form does reach is `{ request_type: meta.type_ref  request?: request_type! }`, a request typed
by a type name the packet carries, which ties it to no exchange the address names; pinning `request_type` per exchange in a
composition is the application spelled longer. `DependentEnvelopeProbe` measures both forms: the exchange-keyed envelope is a
`SCHEMA_ERROR` at load, and the type-keyed one reads each body against the type it names, pointing a violation into the body
and refusing an exchange's qualified name at the sibling. Typing a payload by a value's own member (an exchange's `request`)
needs a projection through a value reference, which §5.2 records as deliberately absent, naming an envelope parametric record
applied per exchange as the form. Nor is a payload typed by a foreign schema pushed at the slot: that form is gone, and the
spec has no external form in its place.

## Order of work

Packet schema and in-process dispatch, the `Orders` interface and implementation, a Java method-naming rule, errors
as thrown bound classes with fixed statuses → the JDK adapter as http gateway, hand-written handlers gone → remote RPC
over HTTP and the other two adapters. The agent's plan and processor come after all of that, if at all; nothing here
waits on them.

## Open questions

**The RPC address names a document, not a protocol.** `call` addresses `(interface: uri, method: text)`, and that
pair is not unambiguous: `orders-1.tn` declares two protocols at one `!!id`, and two unrelated ones declaring
`place_order` would be indistinguishable in a call. The wire schema has the same flaw a layer up --
`place_order_call` is a flat type name, so two protocols in one document declaring one exchange name collide there
too. Either the address carries the qualified name (`orders.exchanges.place_order`, the protocol's entry, its
`exchanges` field and its key), or one protocol per document becomes a rule and `orders_v2` moves to its own file.
Dispatch is the next item in the order, and this is what it dispatches on.

**Streams are not modelled, until a use arrives.** A stream is a *sequence* of documents of the declared type --
count unknown, each complete as it arrives -- a property of the call, not of the type, and so not `[order]`. Nothing
here uses one, and the format has no framing for a sequence of documents (a document is one value; readers reject
trailing content). When a use arrives, the framing question comes with it: `application/tson-seq` on RFC 7464's
model (an error mid-stream is a `problem.details` document in the sequence, so `errors` apply per element) over SSE,
multipart, or a lazily-read array; and a `shape: UNARY | SERVER_STREAM | CLIENT_STREAM | BIDI` beats two booleans
that admit the bidirectional shape by accident of encoding.

## Files

- `rpc.tn` -- the wire form: `call` and `return` as parametric records; the design above, in its own `@doc`s.
- `orders-wire-1.tn` -- the parametric records closed per exchange of the orders protocol: what a generator emits.
- `java/…/experiment/rpc/RpcProbe` -- both schemas resolve; a call is typed by the protocol's own types and a bad
  request is refused at its field; a return carries the declared response or error with its status pin enforced,
  and exactly one outcome; and the wire schema is what the protocol determines.
