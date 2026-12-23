# ltr8-tson-service — a service's protocol description (`io.ltr8.tson.service`)

What a service says about its exchanges, naming no transport: `service.tn` (in `src/main/resources/io/ltr8/tson/service`,
the module's only schema) and the packages below. The layout rule, shared with `ltr8-tson-rest`: **the root package is the
API; `schema` holds only the classes that mirror the module's `.tn` types, each carrying `@Typename`; `internal` is
unexported machinery.** The root `io.ltr8.tson.service` holds `TsonBindings`, `TsonServiceSchema` (the holder of
`service.tn`), `TsonServiceProtocol` (the join) and `TsonExchangeName`. `io.ltr8.tson.service.schema` holds `Protocol`,
`Exchange` and `Signature`. `io.ltr8.tson.service.internal` holds `Landed`, exported only to `io.ltr8.tson.rest` and kept
out of the generated Javadoc. The `rest` layer, its reader and `rest.tn` are `ltr8-tson-rest`'s; this module depends on
tson-java, `ltr8-bind` and `tson-atom` directly and on nothing of this repo. Start with the note for the type you
are touching:

| Working in | Read (`design/…`) |
|---|---|
| `TsonBindings` (`of`, `bySchema`) | `binding.md` |
| `service.tn`, `TsonExchangeName`, the bound records, `TsonServiceSchema` | `service-description.md` |
| `TsonServiceProtocol`, the join, the protocol layer | `invoke.md` |
| `Landed` (`internal`), which the reader in `ltr8-tson-rest` uses | `service-reader.md` |

Rules that bite here:

- Nothing here names a type of `ltr8-tson-rest`, and nothing HTTP: the `rest` layer is `ltr8-tson-rest`'s `rest.tn`, which
  imports `service.tn`. `TsonServiceSchemaTest.anHttpTagDoesNotResolveThroughTheProtocolSchema` holds `service.tn` to
  resolving with no HTTP name visible.
- No external runtime dependency; tson-java's own modules (`io.ltr8:tson`, `io.ltr8:ltr8-bind`, `io.ltr8:tson-atom`) and the
  ltr8 libraries they depend on are not external.
- `schema` imports nothing from the module's other packages, and `internal` imports neither `schema` nor the root. A
  class in `schema` binds to a record only by being in `TsonServiceSchema.LIBRARY`, by its `@Typename`; a record added
  there binds nothing until it is added to the library. An application binding one of those names to another class,
  and a second library binding it, are each refused at `Tson.Builder.build()`.
  `SHA256` is `service.tn`'s digest, and a test names the one to write after an edit.
- A `{@link}` to `Landed`, or any `internal` type, from an exported package breaks the Javadoc build: the package is
  excluded from it. Name it in `{@code}`.
- The join's atom check asks `AtomParsers.forEntry`, which carries the kernel `boolean` rule, and its test for a closed union
  is its own, pinned in `UpstreamGapsTest` and flipping when upstream answers. A protocol the join cannot judge (a namespace
  type, a tuple, a record written in place) is refused, not skipped, as is a protocol whose value did not bind. It does not
  check a record's fields, facets, a bridge's conversion or an exchange's facts (`design/invoke.md`, "The join").
- The tests are this module's own, in package `io.ltr8.tson.service`: `TsonServiceProtocolTest` and
  `TsonServiceSchemaTest` over the protocol-only shop fixtures (`Shop`, `ShopExamples`, resources under
  `io/ltr8/tson/service/shop/`), which need nothing of `ltr8-tson-rest`. The description's tests are `ltr8-tson-rest`'s.
