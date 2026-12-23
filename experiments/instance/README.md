# `instance.tn` -- what a deployment serves right now

**Status: a design experiment, not landed, and not proposed for adoption yet.** It takes `proposal/affordances.md`'s
Idea 2, "a live namespace of objects at a deployment", and measures it against the real `service.tn` and `rest.tn` and
the real orders examples (`OrdersExamples`, under `ltr8-tson-rest/src/test/resources/io/ltr8/tson/rest/orders/`, read from
the classpath and never copied), as a schema of its own rather than a part of `deployment.tn` or of the service layer.
This directory holds what is its own: the vocabulary and the probes, which run against the real layer.

## The question

The rest projection describes the model: path templates, verbs, the types an endpoint takes and answers. A running
deployment serves an instance of it: `/orders/42` where the projection says `/orders/{id}`, a schema at its identity's
path, the acceptance profile at `/.well-known/tson-deployment`. What does a deployment serve right now, as a document a
client can read: a listing of live objects keyed by concrete path, each referring back into the service's
description, as a schema of its own? And where does such a listing come from, and what can a client do with it?

## The design

[`instance.tn`](instance.tn), at `https://tson.io/2027/41/io/ltr8/rest/instance.tn`, imports `rest.tn` (and so
`service.tn`) and declares one root map, `instance`:

```
instance => !schema {
  path     => !unicode.text_type { pattern: "/([A-Za-z0-9._~-]|[!$&'()*+,;=]|[:@/]|%[0-9A-Fa-f]{2})*" }
  object   => abstract { }
  resource => instance.object & { exchanges: {rest.verb => meta.ref<service.exchange>}  template?: rest.path_template }
  document => instance.object & { media_type: media_type  identity?: uri }
  objects  => {instance.path => instance.object}
  listing  => { objects: instance.objects }
}
```

A listing is data, a hint a client may cache, never the authority:

```
!!import:"https://schemas.example.com/2027/41/experiment/instance/orders-deployment-1.tn"
!instance.listing { objects: {
  "/orders/42" => !instance.resource { template: "/orders/{id}"
                    exchanges: { GET => orders.exchanges.get_order  DELETE => orders.exchanges.cancel_order } }
  "/orders"    => !instance.resource { exchanges: { POST => orders.exchanges.place_order
                                                    GET  => orders.exchanges.list_orders } }
  "/.well-known/tson-deployment"    => !instance.document { media_type: "application/tson" }
  "/2027/41/orders/orders-api-1.tn" => !instance.document { media_type: "application/tson"
                                         identity: "https://schemas.example.com/2027/41/orders/orders-api-1.tn" }
} }
```

Each choice, with its reason:

- **A schema of its own, not `deployment.tn`.** Importing `deployment.tn` would put `core.tn` and `policy.tn`, with their
  root names, in every description's closure that reaches the vocabulary; and a descriptor is private by rule where a
  listing is published. Measured: `instance.tn` adds itself and the root name `instance` to a description's closure,
  since `rest.tn` is there already, where `deployment.tn` adds `deployment.tn`, `policy.tn` and, for a description not
  importing core, `core.tn`'s root names (`InstanceProbe.whatEachVocabularyAddsToADescriptionsClosure`).
- **The root `instance`, not `deployment`.** It names the side of the model/instance line the vocabulary describes, as
  `service`, `rest` and `deployment` name theirs. The alternative, a small schema adding members to the open
  `deployment` map, works: it resolves without importing `deployment.tn` and merges with it. But a member both declare
  refuses every schema importing both, so a member `deployment.tn` adds later could break a listing's schema; a root of
  its own avoids it (`InstanceProbe.theVocabularyUnderTheDeploymentRootMergesWithDeploymentTn`).
- **One object per path, its exchanges keyed by verb.** `/orders` answers `POST` and `GET`, and a map states each key
  once: an object naming one exchange could not list it, since the path written twice is a `DUPLICATE_MAP_KEY`
  (`InstanceProbe.aPathAnsweringTwoVerbsIsOneObjectAndAPathListedTwiceIsRefused`). Keyed by verb it is one object, as it
  is one `rest.resource` in the projection.
- **The back-reference is the exchange, plus the template as text.** An exchange is what a client acts on and a name the
  resolver judges. A resource and an endpoint are no names: a resource sits under a path in a plain map no reference
  enters (`InstanceProbe.anObjectCanReferToAnExchangeAProtocolOrAProjectionAndToNoResource`). The route a listed path
  instantiates is (verb, template), which no two endpoints of a description share, so `template` (absent when the path
  is its own template) is enough for a reader to find it; the resolver cannot relate a path to its template, since both
  are text. A projection is nameable (`meta.ref<rest.projection>` is delivered the bound `HttpProjection`), but adds
  nothing (verb, template) does not already pick out, so the vocabulary leaves it out.
- **A schema document by its identity**, `uri`, read to `io.ltr8.internet.Iri`: the one name a document has, and
  its path is the path it is served at, which a checker can hold it to.
- **The key** is `rest.path_template`'s pattern without the expression alternative: ASCII-exact, admitting `.`, so a
  plain map and no namespace (`InstanceProbe.aConcretePathKeyIsAnAsciiTextFamilyAdmittingDots`).
- **`listing` has one bare required field**, so a listing may write its map alone
  (`InstanceProbe.aListingMayWriteItsMapAlone`); a field added later is optional or a new type.

**How a listing reaches the description.** A listing may import the description and `instance.tn` as two imports
(below); it may also import one schema that imports both. These routes read, every reference delivered:

- *Both directly*: a listing importing `orders-api-1.tn` and `instance.tn` reads, and each reference through a record
  value's field is delivered (`InstanceProbe.aListingImportingTheDescriptionAndTheVocabularyReads`).
- *A schema of the deployment's own* importing both, which must declare an entry since `!schema {}` is refused. Read as
  a description it is the orders description, its routes those of `orders-api-1.tn`, and its `referencedSchemas()` hold
  `instance.tn` and itself, so a server reading it as its description publishes what a client needs to read the listing
  (`InstanceProbe.aListingImportingASchemaOfTheDeploymentsOwnReads`).
- *A description importing `instance.tn` itself*: the real `orders-api-1.tn`, re-identified with one more import, still
  reads as a description, routes unchanged (`InstanceProbe.aListingImportingADescriptionThatImportsTheVocabularyReads`).

## What is measured

`InstanceProbe` (the vocabulary, the key, the routes) and `ListingDerivationProbe` (where a listing comes from, and a
checker), with the bound records beside them: `Listing`, `SequencedListing`, `LinkedListing`, the sealed
`ListedObject`, `ListedResource`, `ListedDocument` and `UntaggedResource`.

**The vocabulary.** `instance.tn` resolves importing `rest.tn` alone, and a reference to a name `service.tn` does not
declare is a `SCHEMA_ERROR` at `/instance.resource`: *'meta.ref<service.nope>' of has an unresolved reference
'service.nope'* (`InstanceProbe.theVocabularyResolvesImportingHttpTnAlone`; the stray "of" is the library's wording).

**Two imports, with the real schemas.** A listing importing `orders-api-1.tn` and `instance.tn` reads: `validate`, the
tree reader and the object reader accept it, and a reference such as `orders.exchanges.get_order`, through the field
`exchanges` of a record value, is delivered (`InstanceProbe.aListingImportingTheDescriptionAndTheVocabularyReads`). A
schema of the deployment's own is therefore a choice and not a need: it earns its place by being one document a server
reads as its description, whose `referencedSchemas()` hold what a client needs to read the listing.

**The cost of each route.** Against `orders-api-1.tn`'s closure, importing `instance.tn` adds `instance.tn` (and the
re-identified description); importing `deployment.tn` adds `deployment.tn` and `policy.tn`, `core.tn` being there
already. A minimal description importing `rest.tn` and `instance.tn` may declare `title`, `date`, `deployment`, `policy`,
`listing` and `path` at its root, and `instance` only as a schema map; with `deployment.tn` instead, `title`,
`deployment` and `policy` are each refused, *'title' collides with an entry of the same name brought in by !!import*,
and `date` is admitted, being `temporal.tn`'s, which core does not import. `media_type` is refused under both, being
`http.tn`'s, which `rest.tn` and core import
(`InstanceProbe.whatEachVocabularyAddsToADescriptionsClosure`).

**Under the `deployment` root.** Spelled under `deployment`, the vocabulary resolves alone and a schema importing it and
`deployment.tn` reaches `deployment.listing` and `deployment.descriptor`. With a `listener` member added the schema
importing both is refused: *'deployment.listener' is declared by two different schemas reached through !!import (…) --
distinct types cannot share one name in the flat namespace*
(`InstanceProbe.theVocabularyUnderTheDeploymentRootMergesWithDeploymentTn`).

**The key.** Admitted: `/`, `/%41`, `/orders/42`, `/.well-known/tson-deployment`, a schema's identity path. Refused, each
`ATOM_CONSTRAINT_VIOLATION` *'instance.path': '…' does not match the required pattern …*, naming no character:
`/orders/{id}`, `orders/42`, `/orders/42?x=1`, `/orders/42#f`, `/pаth` (Cyrillic `а`, a pattern miss and not
`RESTRICTED_SCRIPT`), `/a b`, `/%zz` and the empty key (`InstanceProbe.aConcretePathKeyIsAnAsciiTextFamilyAdmittingDots`).

**Refusals at the object** (`InstanceProbe.aMissingKeyTheWrongKindAnUnknownVerbAndAnUntaggedObjectAreRefusedAtTheObject`):

- a missing key: *'orders.exchanges' has no key 'nope' -- it holds place_order, get_order, list_orders, cancel_order*
- the wrong kind: *'orders' is an entry whose body is built by 'service.protocol', which is no 'service.exchange'*
- an unknown verb: *'rest.verb': 'FETCH' is not a member of this enum*
- a malformed template: *'rest.path_template': 'o/{id}' does not match the required pattern …*
- an untagged object: *'instance.object' is abstract and has no direct instances, so a value here must name its type --
  one of (instance.resource | instance.document)*

**Duplicates** (`InstanceProbe.aPathAnsweringTwoVerbsIsOneObjectAndAPathListedTwiceIsRefused`): a path listed twice,
*duplicate key '/orders' in 'instance.objects' -- a map states each key at most once (§2.6)*, and a verb stated twice in
one object, *duplicate key 'POST' in '{rest.verb => meta.ref<service.exchange>}'*, each `DUPLICATE_MAP_KEY`.

**Referents** (`InstanceProbe.anObjectCanReferToAnExchangeAProtocolOrAProjectionAndToNoResource`).
`meta.ref<rest.projection>` naming `orders_http` is delivered the bound `HttpProjection`; `meta.ref<service.protocol>`
naming `orders` its `Protocol`. `meta.ref<rest.resource>` is refused for the path quoted whole, *'orders_http.resources'
is a 'rest.resources', a map that is no namespace, so it is not entered by name*, and for the map itself, *which is no
'rest.resource'*.

**Order** (`InstanceProbe.theObjectReaderKeepsWrittenOrderOnlyForAnOrderedComponent`). A `Map` component binds a
`HashMap`, which reorders `/c, /b, /a`; a `SequencedMap` or a `LinkedHashMap` component binds a `LinkedHashMap` in written
order; the tree reader's `TsonMap` keeps written order. So order is the Java side's choice, not the schema's: the
checker below reads through `LinkedListing` to report in written order.

**One schema source for every URI** (`InstanceProbe.aSchemaAccessAnsweringOneSourceForEveryUriCannotResolveTheVocabulary`).
`TsonDeploymentSchema.tson()`'s shape of access cannot resolve `instance.tn`: *identity mismatch: reference
"https://tson.io/2027/41/io/ltr8/rest/rest.tn" … resolved to a document whose own !!id is
"https://tson.io/2027/41/io/ltr8/rest/instance.tn"*. A listing is read with the application's `Tson`.

**Where a listing comes from** (`ListingDerivationProbe.aListingOfStaticRoutesAndPublishedSchemasIsDerivedAtStartup`).
From the bundle read as the server's description and a `TsonSchemaCatalog` of its `referencedSchemas()`, a listing is
derived at startup: `/orders` answering `POST` and `GET`, and a document at each published schema's identity path,
`instance.tn` and the bundle among them. Written through `Tson.objectWriter().describing(…)` and read back bound, it
validates clean and every reference is delivered. Not derivable: `GET` and `DELETE /orders/{id}`, since the server holds
the template and nothing names its instances. Nor listable: a `!rest.operation` binds no exchange, so the inline
description's static `POST /orders` has nothing to refer back to
(`ListingDerivationProbe.anInlineOperationHasNothingToReferBackTo`). A static `!rest.document` route, as the validator
demo's `/.well-known/tson-deployment`, would derive to an `instance.document` with its media type; the orders
description declares none, so that is not measured. So for a service whose routes are static, a listing is a
restatement of what the description and the catalog already say; it says something new only about instances.

**Writing a subtype** (`ListingDerivationProbe.aSubtypeIsWrittenWithTheTagItsTypenameNames`). The object writer tags a
subtype at the abstract slot with its class's `@Typename`, not the name the bind map binds it under: `UntaggedResource`,
carrying none, writes `!untaggedresource`, refused on the way back in, *'untaggedresource' is not admissible at a
'instance.object' position*. `ListedResource` and `ListedDocument` carry `@Typename` for that reason, as the main mirrors
do.

**What a checker knows without a server**
(`ListingDerivationProbe.aCheckerKnowsEachObjectsRouteFromTheListingAndTheDescription`). From the listing and the
description alone: for each verb of a listed resource, that the path instantiates its template, the route
(`GET /orders/{id}` for `GET /orders/42`), that the route binds the listed exchange, its success status, its media types
and its facts (`DELETE /orders/42 -> DELETE /orders/{id} orders.exchanges.cancel_order 204 [application/tson] idempotent
destructive`); for a schema document, that its path is its identity's and that the description references it. The
acceptance profile, listed with no identity, has nothing to be held to. A listing the resolver admits can contradict the
description, and only the checker finds it: a verb bound to another exchange, a verb with no route, a path not
instantiating its template, a schema away from its identity's path, an identity the description does not reference
(`ListingDerivationProbe.aCheckerFindsAListingTheDescriptionContradicts`). Whether `/orders/42` answers, and answers its
kind, is a request's to say: the HTTP stage is later, against an adapter's demo server.

## What the precedents contributed

The quotations are `proposal/affordances.md`'s (the "Sources" list there), and they shape these choices. W3C WoT
Thing Description 1.1's line between a Thing Model, which "does not provide details about a single Thing instance"
(§1.2), and a Thing Description's forms, each a method on a submission target (§5.3.4.2): the line between the http
projection and a listing, and the verb in each listed object. CoRE Link Format (RFC 6690 §4), which returns "links to the
entry points of resource interfaces on a server": that a listing lists entry points rather than every object, an
open question below.

## Order of work

1. Decide what a listing is for (the last open question), since for static routes it repeats the description.
2. If it earns its place: `instance.tn` into `ltr8-tson-rest`'s resources, its mirrors under
   `io.ltr8.tson.rest.schema.instance` bound by a holder of their own, and the derivation as a startup step beside
   `referencedSchemas()`.
3. Serve it from the JDK adapter's demo, then the HTTP stage of the checker against it in `TsonServiceConformanceTest`'s
   manner; then Javalin and Helidon.
4. Decide whether a deployment writes a schema of its own or lets a listing import the description and `instance.tn`
   directly; both read.

## Open questions

- **Entry points only, or every object with paging?** Enumerating instances is unbounded (every order) and can leak
  what exists. RFC 6690 lists entry points; paging needs a continuation the vocabulary does not have.
- **Staleness.** A listing is a hint that can go stale between objects appearing and going; nothing here says how
  fresh one is or how a client learns it changed.
- **Where it is served**: a well-known path of its own, or beside `/.well-known/tson-deployment` as a field of the
  acceptance profile? A field would put `instance.tn`'s references into `deployment.tn`'s closure, which this experiment
  avoids.
- **Whether order matters.** The schema keeps none; a `SequencedMap` component keeps written order on the Java side.
  Nothing depends on it.
- **Event sources**, once events exist (`experiments/events/`): a listed event source would be
  a kind referring to an event, which the real `service.protocol` has no namespace for; nothing here depends on one.
- **An inline operation** has no exchange to name. A kind keyed by (verb, template) alone would list it, at the cost of a
  back-reference the resolver cannot judge.
- **Does it earn its place for a service whose routes are static?** There it restates the description and the catalog,
  derivable at startup; what it adds is instances, which the server derives from nothing it holds, and the checker,
  which needs the listing only to know which concrete paths to try.

## Files

- `instance.tn` -- the vocabulary, under its one root map `instance`; the design above, in its own `@doc`s.
- `java/…/experiment/instance/InstanceProbe` -- the vocabulary, the import routes and their cost, the key, the refusals,
  the referents and order.
- `java/…/experiment/instance/ListingDerivationProbe` -- a listing derived at startup, written and read back, and a
  checker holding it to the description.
- `java/…/experiment/instance/InstanceExamples` -- the documents both share; the bound records beside it.
