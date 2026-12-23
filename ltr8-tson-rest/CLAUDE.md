# ltr8-tson-rest — the server-agnostic core (`io.ltr8.tson.rest`)

Everything that is about *TSON over HTTP* rather than about a particular server, and the `rest` layer: the projection of a
service description onto HTTP resources, verbs, statuses and media types (`rest.tn`). `media_type` is upstream's, from
`ltr8-tson-http`, and the policy vocabulary `deployment.tn` uses is `ltr8-tson-policy`'s. The layout rule, shared with
`ltr8-tson-service`: **the root package is the API; `schema` holds only the classes that mirror a `.tn` type, each carrying
`@Typename`; `internal` is unexported machinery.** The schemas (`src/main/resources/io/ltr8/tson/rest`) are `problem.tn`,
`deployment.tn` and `rest.tn`. The root `io.ltr8.tson.rest` holds the codec, the rest of the core, the holder of each schema
(`TsonRestSchema`, `TsonProblemSchema`, `TsonDeploymentSchema`), `TsonServiceDescription`, `TsonServiceCoverage`,
`TsonRoute`, `TsonPayloadType` and `TsonRequestPlacement`, with the package-private `ChosenTypes` and `HeaderTemplate`. The
mirrors of `rest.tn`, whose root map is the module's own, sit in `io.ltr8.tson.rest.schema` (`HttpProjection`, `Endpoint`,
`Operation`, `Binding`, `Resource`, `SecurityScheme` and the rest); those of each other schema the module owns sit in
`schema.<root map>`: `schema.problem` (`TsonProblem`, `TsonProblemDiagnostic`) and `schema.deployment` (`TsonDeployment`). A
`schema` package names nothing of the root, and all three are exported. `TsonBindings` and the protocol description are
`ltr8-tson-service`, which this module depends on and re-exports (`requires transitive`); `io.ltr8.tson.rest.schema` imports
`io.ltr8.tson.service.schema` for `Exchange` and `Protocol`, as `rest.tn` imports `service.tn`. Start with the note for the
type you are touching:

| Working in | Read (`design/…`) |
|---|---|
| `TsonHttpCodec`, `TsonMediaType`, `TsonAcceptHeader`, `TsonSchemaHeader`, `TsonAcceptSchemaHeader`, `TsonSchemaCatalog` | `codec.md`, then `json-encoding.md` for the `acceptingJson` side |
| `TsonHttpException`, `TsonProblem*`, `problem.tn` | `status-classification.md`, `name-policy.md`, `schema-authoring.md` |
| `TsonSchemaVersions`, `TsonDocumentPeek` use | `schema-versions.md` |
| `TsonServiceDescription`, `TsonServiceCoverage`, `TsonPayloadType`, `TsonRestSchema` | `service-reader.md` |
| `rest.tn`'s records, endpoints, placement, `TsonRoute`, security schemes | `http-projection.md` |
| `TsonDeployment`, `TsonDeploymentSchema`, `deployment.tn` | `deployment-descriptor.md` |
| `probe/` (a proposal's probe, its bound records in a sub-package named for it), `UpstreamGapsTest` | `tson-api-surface.md` and the proposal under `proposal/`; `experiments/CLAUDE.md` for the probes that live there |

Rules that bite here:

- The `modulePath` source set holds `ModulePathCheck`, run by `:ltr8-tson-rest:modulePathCheck`, which `check` depends on.
  The test source sets run on the class path, where every package's resources are open to every reader; the check loads
  the service, problem, rest, policy and deployment libraries with this module's jar and its dependencies on the module
  path, so it fails if an `opens … to io.ltr8.tson.schema` line is missing. A new schema package needs its `opens`.
- `rest.tn` imports `numeric.tn` and `http.tn`, and `problem.tn` and `deployment.tn` import `net.tn`, so this module
  declares `ltr8-tson-numeric`, `ltr8-tson-http` and `ltr8-tson-internet`: every library whose document one of our `.tn`
  files imports is declared by the module that owns the file.
- `TsonMediaType` and `TsonAcceptHeader` are value types with no status policy; malformed input is an
  `IllegalArgumentException` and the codec decides what it is worth.
- `TsonHttpException` decides every status, through `from(RuntimeException)`, `headerLimitExceeded` (431) and its named
  factories; no other class in `src/main` constructs one with a status. Put nothing status-shaped anywhere else, and key
  nothing on `Diagnostic.Code.verdict()` alone: it answers whether the document was judged, not who must act.
- Problem `type` URIs live under `https://ltr8.io/2027/41/rest/problems/`; `ltr8.io` is the implementation, `tson.io`
  the specification. `ReadmeTest` holds the README's problem-type table to the types minted in `src/main`.
- `problem.tn` is this project's own schema and diverges from tson-cli's `diagnostics.tn` on purpose. Its
  `problem.diagnostic_code` is a hand copy of `Diagnostic.Code`; `TsonProblemSchemaTest` keeps it current. Every type
  it declares sits under its one root map, `problem` (a body is `problem.details`), as `deployment.tn`'s sit under
  `deployment` (a descriptor is `deployment.descriptor`); a bound class's `@Typename` is the qualified name. Each root
  is reserved only against a root that is no schema map; another schema's `problem => !schema { … }` is open to it.
- `HttpSchemaSource` is upstream's. What stays here is the mapping of its failures to statuses and
  `TsonHttpSchemaSourceIntegrationTest`; do not retest upstream's policy.
- A class in `schema` binds only by being in its schema's holder's `LIBRARY` (`TsonRestSchema`, `TsonProblemSchema` or
  `TsonDeploymentSchema`), by its `@Typename`; an application's map binding the same name to another class, and a
  second library binding it, are each refused at `Tson.Builder.build()`. Each holder's `SHA256` is the digest of its
  `.tn`, held by a test that names the digest to write (`design/schema-authoring.md`). `policy.tn`'s records are
  `ltr8-tson-policy`'s, bound by its own library, which `TsonDeploymentSchema.LIBRARIES` holds before `deployment.tn`'s.
- The description's tests and fixtures are in this module's own package: `OrdersExamples`, `ExternExamples`,
  `TsonServiceDescriptionTest`, `TsonServiceDescriptionExternTest`, `TsonRestSchemaTest` and the rest, with fixtures under
  `src/test/resources/io/ltr8/tson/rest/orders/`. The fixtures import `problem.tn` and one test uses `TsonHttpCodec`.
- The reader compares media types against `TsonMediaType`'s constants; there is no second list of names.
- Experiments' probe tests join this module's test source set from `experiments/*/java`; a probe failing after a
  library change is information, not a regression.
