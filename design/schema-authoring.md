# Schemas this project owns: identity, media type, and the spellings that bite

The `!!id` convention, the `.tn` extension, immutability before and after publication, what a spec revision bump
touches, and the schema-language rules that read like bugs when they bite. Current form only.

**Invariants**

- Project-owned `!!id`: `https://tson.io/2027/41/io/ltr8/<layer>/<name>.tn`,
  `<layer>` `service` or `rest`, no version in the name. The demos' example application keeps numbered names on purpose.
- A header is `!!id`, then `!!import`s; a schema's root is `!schema { … }`. A data document imports its schemas and its
  root names its type. `!!meta` and `!!schema` are parse errors.
- A schema is TSON syntax only; JSON encodes data against its resolved form (`json-encoding.md`).
- A schema sees its own entries and its import closure, nothing else: importing nothing, it does not see `text`.
- `.tn`, never `.tn1`. A revision bump is one substitution across every identity; the check is that no `2026/<previous>`
  string survives and the build is green.
- Nothing here is published yet, so a schema is edited in place. Once published, a shape change is a new identity.
- `problem.tn`'s `problem.diagnostic_code` is a hand-written copy of `Diagnostic.Code`; `TsonProblemSchemaTest` is the
  only thing that catches it going stale. Keep it.
- A schema reserves every root name of its import closure: each library it imports or reaches through another schema
  (`problem.tn` brings `net.tn`'s, so `order-1.tn` cannot declare `uri` or `host`).
- A vocabulary this project publishes declares its entries under one map named for itself, so it costs an importer one root
  name: every root name of a closure is reserved and a clash is unfixable by the importer ([TSON-SCHEMA] §2.2.3), though a
  schema map of the same name is open to every importer and only a member path two schemas declare collides
  (`design/service-description.md`, "One root name per schema"). `service.tn` declares everything, annotations included,
  under `service`, `rest.tn` under `rest`, `problem.tn` under `problem` and `deployment.tn` under `deployment`, each
  reserved only against a root that is no schema map (measured for `service` and `rest`, and the spec's rule for the
  other two), and each names its own entries by the same path from inside the
  map. A bound class's `@Typename` is the qualified name (`problem.details`, `deployment.descriptor`).
- An optional field is `name?: T`; `name: T?` is a required field admitting `_`. A `text` field accepts any token.
  A `pattern` is I-Regexp and `^`/`$` are literal characters.
- `^` follows `!name` and takes values; a record derives by `&` alone, which admits a new field, so a misspelt
  restatement is a new field and its spelling is the author's to check.
- A `pattern` judges the value after the type's `normalization` has folded it. An ASCII protocol's name (an HTTP
  header field name, an authentication scheme) folds with `ASCII_CASEFOLD`, never `NFKC_CASEFOLD`, which folds
  compatibility characters into ASCII and widens what an ASCII pattern admits.
- A base record that has no values of its own is declared `abstract` (`rest.endpoint`, `rest.security_scheme`):
  the resolver then refuses an untagged value, and one tagged with the base, naming the subtypes, in every mode.

## The header, and the bundled documents

**One directive, and the root says the kind.** Every document's header is an optional `!!id` followed by any number
of `!!import`s, and a document is a schema exactly when its root is tagged `!schema`:

```
!!id:"https://tson.io/2027/41/io/ltr8/rest/problem.tn"
!!import:"https://tson.io/2027/41/m/numeric.tn"
!!import:"https://tson.io/2027/41/m/net.tn"
!schema {
  problem => !schema {
    details => { … }
  }
}
```

A data document imports the schemas it is read under — several are one namespace over their closures, a name two of
them declare differently being a collision — and its root names its type (`!problem.details { … }`). A directive past
the header is a parse error.

**A schema's namespace is its own entries and its import closure's, and nothing else.** There is no ladder and no
level: any schema may declare a constructor or a namespace type, and an import crosses no level
(`UpstreamGapsTest.anImportCrossesNoLevel`). The other face of it is that a schema importing nothing sees only its own
entries, so `text` there is an unresolved reference with no word about where `text` lives (`UPSTREAM.md` carries the
message).

**A document imports every document whose names it writes, the kernel included.** `meta.tn` is imported wherever the
document writes a kernel name (`text`, `boolean`, `@doc`, `enum`, `set`, or a `meta.`, `unicode.` or `atom.` path), even
when another import already brings it. Each library is imported for the names it declares, and nothing is named through
a transitive import. It pairs with the dependency rule: every library a document of ours imports is declared by the
module that owns the file (`ltr8-tson-rest/CLAUDE.md`).

**The bundled documents** live under `https://tson.io/2027/41/m/`:

| Document | Imports | Its root |
|---|---|---|
| `meta.tn` | nothing; pre-loaded | the kernel: `void`, `boolean`, `text`, `regex`, `doc`, `enum`, `set`, `schema`, and the maps `unicode`, `atom`, `meta` |
| `numeric.tn`, `binary.tn`, `net.tn`, `uuid.tn`, `http.tn` | `meta.tn` | `integer`, `int64`, `int32`, `uint64`, `number` and kin; `bytes`; `iri`, `iri_reference`, `host`, `uri`, `uri_reference`, `email` and kin; `uuid_type`, `uuid`; the map `http` and `media_type` |
| `docs.tn` | `meta.tn` | the author annotations `deprecated`, `title`, `comment`, `examples`; no project document imports it |
| `core.tn` | every document above except `meta.tn` | nothing: a bundle that declares nothing; no document here imports it |
| `temporal.tn`, not standard | `meta.tn` | the map `temporal`, `date`, `time`, `datetime`, `duration`, `period` |
| `policy.tn`, not standard | `meta.tn` | the schema map `policy`, the processor policy's vocabulary, from `policy.processor` down |

**Root names are the common vocabulary; machinery is path-qualified.** An author writes `text`, `int32`, `date`,
`uuid`, `media_type`, `!enum [A B]` and `@doc` bare, and `meta.record`, `meta.identifier`, `meta.type_ref`,
`meta.identifier_ref`, `meta.ref<T>`, `!meta.namespace { key_type: K  value_type: V }`, `!unicode.text_type { … }`,
`!numeric.integer_type { … }`, `meta.count` and `http.media_type_type` by path. A path's first segment is a schema
map nested in its document's root as an entry, `meta => !schema { … }`, which is how a library has a namespace of its
own; `policy.tn` declares `policy => !schema { … }` the same way, and this project's `service.tn` and `rest.tn`
declare `service => !schema { … }` and `rest => !schema { … }`. `meta.ref<T>` is the one reference spelling, sugar for
the construction `!meta.ref { of: T }`: over a constructor it names the types built with it
(`meta.ref<http.media_type_type>`), over any other type the values of it (`meta.ref<service.exchange>`), and
`meta.type_ref` is the reference over `meta.type`.
`kind!` is no reference and no value: it is the schema grammar's sugar for a dependent type written in place,
`{ of: !meta.dependent { on: kind } }`, and stands only at a record field's type. `media_type` is `http.tn`'s and
`uri_reference` `net.tn`'s; `rest.tn` imports `http.tn`, and `problem.tn` and `deployment.tn` import `net.tn`.

## Media type and file extension

`application/tson`, optionally `application/tson; version=1` where HTTP-context disambiguation is needed
([TSON-DATA] §7.1, intended for IANA registration). A document is classified by its header, its root's leading
annotations and its root's tag, never the root's value — so a handler can classify from the opening of a document
without a full parse, past a schema's document-level `@doc` where it has one.

**Use the `.tn` extension, not `.tn1`**, matching tson-java. By §7.1, `.tn` makes no stability claim, while `.tn1`
claims TSON version 1 stability and **MUST NOT** be used before that freeze. Renaming a document to `.tn1` at the freeze
changes its identity, and references pinned during the series do not carry over, so the freeze is a re-pinning of every
`!!id`, `!!import` and constant here, not a rename.

**Immutability binds a *published* schema, and nothing here is published yet.** §3.5 makes a schema immutable
once it is available for someone else to pin, so a document that named it goes on resolving. Until this project is
released, **edit the file in place**; a release fixes each document under its identity.

**Editing a `.tn` file this project owns changes its holder's `SHA256`**, the content-hash digest ([TSON-SCHEMA] §10.2)
a `Tson` checks against the text when it loads the holder's `LIBRARY`. Each holder's test asserts
`SHA256 == TsonContentHash.sha256(source())` and its failure message gives the digest to write.

**Once this *is* published**, the rule is the real one and the machinery is already here: a shape change is a new identity
beside the old, `TsonRestSchema.publishedById()` is keyed by identity, built from the libraries' text, for a server
publishing the layers and for a caller wiring a schema source by hand. Two traps worth knowing:

- **A hand-wired source serving the current text at a superseded URI fails as an "identity mismatch"** from
  the loader — a long way from the map that was actually wrong. Use `publishedById()` even at one version.
- **Don't restate an identity in a document that could interpolate it:** the demos' error schemas build their
  `!!import` from `TsonProblemSchema.ID`.

**Project-owned schema `!!id`**: `/2027/41` is the spec revision, `io/ltr8` the publisher, `<layer>` the
subsystem, `<name>` the schema, and **no version in the name**. That covers `problem.tn`, `deployment.tn`, `service.tn`
(`ltr8-tson-service`'s alone), `rest.tn` (`ltr8-tson-rest`'s, importing it) and the experiments' schemas. The demos' example
application (`schemas.example.com/…/app/`) is not project-owned and keeps its numbered names, deliberately: `order-1.tn`
beside `order-2.tn` is what `TsonSchemaVersions` exists to route, an application that has published two versions.

**A spec revision moves every identity in the repo**, this project's own and the bundled ones alike, and
it is one substitution across everything — `.tn` sources, Java constants, test fixtures, `README.md`,
`SCHEMA-HEADER.md`. Nothing derives the revision from a constant and nothing should: an identity is a literal in
a published document, which is exactly why `OrderServerTest.identitiesMatchTheConstants` holds the demo schemas'
literals to the Java constants rather than letting either side interpolate. So the check that the bump is
complete is that no `2026/<previous>` string survives anywhere, and then a green build — the bundled identities
move at the same time, so a missed one fails to resolve rather than resolving to something stale. The problem `type`
URIs under `https://ltr8.io/2026/<revision>/rest/problems/` move with them. **A revision can move more than
identities** — the header's directives, the path a bundled name is written by — so the substitution is the floor and
the build is the check. The CI pin of the sibling (`.github/workflows/ci.yml`) moves with a bump too, to the commit
the new revision is built against. A changed identity is a changed document, so each holder's `SHA256` moves with it (above).

The survivor search misses some things. The substitution reaches the orientation files too: the root and module
`CLAUDE.md`s and `.claude/agents/code-editor.md` carry the identity prefix. Two things carry the revision without a
`2026/` string: `tson.version` in `gradle.properties` (the included build ignores it, so only a `-Ptson.published=true`
build notices a stale one) and prose naming the revision by number, as root `CLAUDE.md`'s "Built against" line does.
One survivor is deliberate: `ExternProbeTest.anExternAcrossKernelRevisionsIsRefusedByIdentity` names an earlier
revision's kernel to prove an extern across kernel revisions is refused. The `tson-data` and `tson-schema` skills are
published per revision (tson.io's `<revision>/skills/`) and reach a session from outside this repo, so nothing here
moves them; a session on an earlier revision's skills is taught that revision's header and forms. A bump checks the
skills in use are the new revision's.


## Traps

- **`problem.tn`'s `problem.diagnostic_code` is a hand-written copy of `Diagnostic.Code`.** Nothing but
  `TsonProblemSchemaTest` checks it is current, and an error body emitting a code its own schema rejects would
  not otherwise be caught. The Java enum is the source of truth, never tson-cli's schema.
- **An optional field is `name?: T`, and `name: T?` is not one.** [TSON-SCHEMA] §5.2 gives a field three slots: `?` on the
  *name* says the key may be omitted, `?` on the *type* says a written `_` is admitted, and `~`/`=` say what a value may be.
  So `detail: text?` is a field the document **must write** (as `_` if it has nothing). It reads like an optional field, and
  a response omitting it comes back `FIELD_REQUIRED`. Every schema here spells optional as `name?: T`, following upstream's
  kernel. Two more that bite: a default needs the name marked (`page?: int32 ~ 1`; `page: int32 ~ 1` is refused), and a pin
  on an unmarked name (`status: int32 = 404`) is a **marker** the document must write and is never injected — only `status?:
  int32 = 404` injects. A restated field cannot move from required to optional (`x?: int32` over `x: int32` is refused), but
  it may take a default or a pin with its name marked (`x?: = 5` over `x: int32` loads and injects), but a pin once
  written is never changed by a restatement, only restated as itself, `= 255` for `= 0xFF` included ([TSON-SCHEMA] §5.8);
  and a restated field's
  type is the inherited one or a type IS-A it ([TSON-SCHEMA] §5.8, judged at link), so `int32` does not restate a choice
  holding it. A type written in place is IS-A nothing but itself and narrows only to an equal one, so `[int8]` does not
  restate `[int32]`; and a name never restates as its construction or the reverse: over `text_list => [text]`, a field `tags:
  text_list` is not restated `tags: [text]`. Bound values cannot tell the three optional-ish spellings apart; only a tree
  keeps whether `_` was written.
- **`^` follows `!name` and refines a built type by values; a record derives by `&` alone.** `status =>
  !integer ^ { min: 100  max: 599 }` narrows a type a constructor built, and `name ^ { … }` after a bare name is a parse
  error naming `name & { … }` ([TSON-SCHEMA] §5.5, §5.8). A composition body is field definitions, and it admits a new
  field where nothing refuses a misspelt restatement, so `operation & { statsu?: = 200 }` adds a field and the author
  checks a restated field's spelling.
- **A namespace's `key_type`, or a record's `name_type`, whose profile admits `.` is refused at load.** A reference
  splits at each dot and every segment is a name of the family it enters ([TSON-SCHEMA] §4.2, §5.12), so a family
  holding a dot could name a key no reference reaches. A concrete path (`/.well-known/tson-deployment`) cannot key a
  namespace, which is why `rest.resources` is a plain map (`design/http-projection.md`, "A path is not a name").
- **A `text` field accepts any token, including `42`, `true` and `2026-01-01`.** It rejects only what is
  not a token at all — an array, a record. Correct per spec, and it reliably reads as a bug: [TSON-DATA]
  §4 says base type resolution does not apply at a schema-typed position, and §7.1's "form is not meaning"
  makes a type contract operate on the token's *text*, not on how it was written. A handler that needs
  string-ness says so with a `pattern`, not by assuming `text` means it. Pinned by
  `TsonHttpCodecTest.aTextFieldAcceptsAnyTokenButNotAContainer`.
- **A schema reserves every root name of its import closure:** each library it imports or reaches through another schema
  (`problem.tn` brings `net.tn`'s, so `order-1.tn` cannot declare `uri` or `host`). A name two
  documents of one closure declare is a collision wherever declared, named or not, and the importer
  cannot fix it ([TSON-SCHEMA] §2.2.3). The closure holds the roots of `meta.tn` and of each library imported: `text`,
  `schema`, `int64`, `bytes`, `uuid_type`, `uuid`, `email`, `host`, `uri`, `uri_reference`, `media_type`, and `title` and
  `comment` under `docs.tn`, and the map names `meta`, `atom`, `unicode`, `numeric`, `net`, `binary`, `http`; `date` and
  `temporal` only where `temporal.tn` is imported. A schema importing `policy.tn`, as `deployment.tn` does, reserves the map
  name `policy` too. So an application type is never named after one. The bundled roots are kept to what an author writes, so
  `record`, `identifier` and `kind` stay free. The libraries declare no sign bounds, no `non_empty_text` and no bare
  `identifier`, so a schema wanting one declares it — `non_empty_text => !text ^ { min_length: 1 }`, `identifier =>
  !unicode.identifier_type { continue_add: "-" }` — or writes `meta.identifier`. A schema naming one it never declared fails
  as *"field 'sku' has an unresolved reference 'non_empty_text'"*, which reads like a typo in the schema and is a library
  upgrade. A vocabulary this project publishes nests its entries under one map named for itself (`service`, `rest`,
  `problem`, `deployment`), so it costs an importer one root name (`design/service-description.md`, "The layer: a protocol,
  and projections of it").

- **A `pattern` is I-Regexp, and `^`/`$` are not anchors.** The kernel pins `regex` to RFC 9485
  ([TSON-SCHEMA] §4.2, "pinned to I-Regexp"), whose match is against the **whole** token — so a pattern needs
  no anchors, and writing them adds two literal characters no token has. It fails in the worst way: the
  schema compiles, and every value is refused with *"'Latn' does not match the required pattern
  `^[A-Za-z][A-Za-z_]*$`"* — a message that reads like the value is wrong when the pattern is. Reflex from
  JSON Schema, which is unanchored and needs them. `rest.tn`'s `rest.header_name` and `rest.path_template`
  carry patterns here. RFC 9485's classes are stricter than a host engine's: inside `[...]` a `-` is literal only
  first or last and `[`, `]` and `\` are escaped, while `{` and `}` are literal there and are escaped outside one,
  written `\\{` in a TSON string. A class of ASCII ranges is how a pattern says ASCII-exact, as `path_template`'s is.
- **A `pattern` judges the folded value, so the fold decides what an ASCII pattern admits.** [TSON-SCHEMA] §5.5 puts a
  text value into its type's `normalization` form first, and every facet, `pattern` included, judges the result.
  `NFKC_CASEFOLD` folds compatibility characters *into* ASCII, so under it a header name spelt with a fullwidth `C`
  (U+FF23) or a long s (U+017F) folds to a plain token and the RFC 9110 token pattern admits it: two names a reader
  takes for one header that no server does. `ASCII_CASEFOLD` maps `A` to `Z` and nothing else, the comparison HTTP field
  names, URI schemes and DNS names state for themselves, so the same spelling stays outside the pattern and is refused.
  `rest.header_name` and `rest.auth_scheme` use it
  (`TsonServiceDescriptionTest.aHeaderNameIsFoldedInAsciiAndOneACompatibilityFoldWouldAdmitIsRefused`).
- **`abstract` is grammar, and it is what makes a base have no values of its own.** `endpoint => abstract rest.placement &
  { … }` ([TSON-SCHEMA] §5.2, §12.1's `definition-mark`, as the kernel writes `type => abstract meta.top & { … }`) makes the
  resolver refuse an untagged value at an `endpoint`-typed slot, and a value tagged `!rest.endpoint`, naming the subtypes
  — in every mode, bound or not. Binding the base to a sealed interface says the same fact on the Java side, beside the mark
  rather than in place of it. The mark is not inherited, so `operation`, `binding` and `document` stay open. A subtype
  nothing binds, at an abstract base's slot in a value entry, leaves the whole value a tree rather than being refused
  (`UPSTREAM.md`, "A subtype nothing binds, at an abstract base's slot in a value entry, leaves the value a tree"), which is
  why `TsonServiceDescription` refuses a `rest.projection` entry that did not bind.

