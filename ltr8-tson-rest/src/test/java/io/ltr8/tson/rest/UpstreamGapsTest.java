package io.ltr8.tson.rest;

import io.ltr8.bind.DataBindContext;
import io.ltr8.bind.DataBindException;
import io.ltr8.bind.DataClass;
import io.ltr8.bind.DataClassUnion;
import io.ltr8.bind.DataNameBinder;
import io.ltr8.bind.UnboundNameException;
import io.ltr8.tson.Tson;
import io.ltr8.tson.atom.StandardLibraries;
import io.ltr8.tson.base.BindMismatchException;
import io.ltr8.tson.base.SchemaReference;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.DiagnosticsReceiver;
import io.ltr8.tson.base.ParseException;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.SchemaFetchException;
import io.ltr8.tson.base.policy.LimitsPolicy;
import io.ltr8.tson.base.source.HttpSchemaSource;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.compiler.TsonCompiledSchema;
import io.ltr8.tson.compiler.config.SchemaModelNameBinder;
import io.ltr8.tson.rest.schema.problem.TsonProblemDiagnostic;
import io.ltr8.tson.json.Json;
import io.ltr8.tson.policy.TsonPolicy;
import io.ltr8.tson.schema.TsonKernel;
import io.ltr8.tson.schema.TsonLibrary;
import io.ltr8.tson.schema.TsonSchema;
import io.ltr8.tson.schema.meta.Alias;
import io.ltr8.tson.schema.meta.ChoiceBody;
import io.ltr8.tson.schema.meta.FieldRole;
import io.ltr8.tson.schema.meta.Namespace;
import io.ltr8.tson.schema.meta.RecordBody;
import io.ltr8.tson.schema.meta.RecordField;
import io.ltr8.tson.schema.meta.RefBody;
import io.ltr8.tson.schema.meta.Top;
import io.ltr8.tson.schema.meta.TypeInline;
import io.ltr8.tson.schema.meta.TypeRef;
import io.ltr8.tson.schema.meta.ValueEntry;
import io.ltr8.tson.schema.meta.ValueRef;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.service.TsonServiceSchema;
import io.ltr8.tson.service.internal.Landed;
import io.ltr8.tson.temporal.TsonTemporal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gaps and constraints in the library this project builds on, each pinned so that a change upstream shows up
 * here as a <em>failing test</em> rather than as nothing happening.
 *
 * <p><b>This class outlives {@code UPSTREAM.md}'s entries.</b> That file holds only what is still open and
 * deletes an item once it closes, so most of what is pinned here has no entry: a fixed gap is exactly the thing
 * that regresses unnoticed. A still-open gap's pin cites its entry by title. Two rules hold every pin:
 *
 * <ul>
 *   <li><b>Pin the gap, not the way it is delivered.</b> A pin asserting that resolution <em>throws</em> passes
 *       the day the gap is delivered as a diagnostic instead, which is indistinguishable from the feature landing
 *       unless the test looks at the code; so a pin asserts the code.</li>
 *   <li><b>A fixed gap flips its test, it does not delete it.</b> The fixed-field tests assert the constraint
 *       now holds, which is what stops it silently regressing.</li>
 * </ul>
 */
class UpstreamGapsTest {

    private static final String META_ID = "https://tson.io/2027/41/io/ltr8/rest/meta-probe.tn";
    private static final String API_ID = "https://schemas.example.com/2027/41/app/probe-1.tn";

    /**
     * A meta layer declaring namespace types of its own, standing in for service.tn without depending on its shape. It
     * imports the kernel, then each of {@code imports}.
     */
    private static String meta(String declarations, String... imports) {
        StringBuilder more = new StringBuilder();
        for (String one : imports) {
            more.append("!!import:\"").append(one).append("\"\n");
        }
        return """
                !!id:"%s"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                %s!schema {
                %s
                }""".formatted(META_ID, more, declarations);
    }

    /** A schema importing the kernel, the meta layer and each of {@code imports}, declaring {@code declarations}. */
    private static String governed(String declarations, String... imports) {
        StringBuilder more = new StringBuilder();
        for (String one : imports) {
            more.append("!!import:\"").append(one).append("\"\n");
        }
        return """
                !!id:"%s"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !!import:"%s"
                %s!schema {
                %s
                }""".formatted(API_ID, META_ID, more, declarations);
    }

    private static Tson tson(String metaSource, String doc, String... packages) {
        Map<String, String> lib = new LinkedHashMap<>();
        lib.put(META_ID, metaSource);
        lib.put(API_ID, doc);
        ProcessorConfig config = ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(lib::get));
        if (packages.length > 0) {
            config = config.withDataBindContext(
                    DataBindContext.builder()
                            .nameBinder(new DataNameBinder.DefaultDataNameBinder(Set.of(packages), Map.of())).build());
        }
        return Tson.of(config);
    }

    // ── decided upstream: an application inside a choice is declared, or the choice is disjoint ──────

    /**
     * <b>A choice that is not disjoint names every variant</b> ([TSON-SCHEMA] §5.4): a value selects its variant by a
     * tag, and a tag names a variant by its name, so {@code (resp<order> | resp<problem>)} -- two records written in
     * place -- is refused at the declaration, naming the remedy. This is the shape an operation's responses want, so
     * the declared form is pinned beside it: each application under a name of its own, {@code created => resp<order>
     * & { status?: = 201 }}, the value differing per application written where the application is declared.
     *
     * <p>Asserting resolution alone would pass on silence, so the declared form asserts the resolved shape: the
     * choice names both declarations, and {@code created}'s {@code status} is a {@link FieldRole#FIXED} field holding
     * {@code 201} -- the part that would be quietly wrong if the restatement were dropped.
     */
    @Test
    void anApplicationInsideAChoiceIsDeclaredOrTheChoiceIsDisjoint() {
        String schema = """
                !!id:"https://s.example.com/2027/41/p-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema {
                    order   => { sku: text }
                    problem => { title: text }
                    resp    => <T> { status: int32  body: T }
                %s
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> null)));

        List<Diagnostic> inPlace = tson.validateSchema(
                schema.formatted("    op      => { response: (resp<order> | resp<problem>) }"));
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), inPlace.stream().map(Diagnostic::code).toList(),
                () -> "" + inPlace);
        assertTrue(inPlace.getFirst().message().startsWith("'op': the choice '(resp<order> | resp<problem>)' is not"
                + " disjoint, so a value selects its variant by a tag, which names a variant by its name -- and"
                + " [resp<order>, resp<problem>] are variants written in place"), inPlace.getFirst().message());
        assertTrue(inPlace.getFirst().message().endsWith("declare each as an entry and name it, or make the variants"
                + " disjoint"), inPlace.getFirst().message());

        String declared = schema.formatted("""
                    created => resp<order> & { status?: = 201 }
                    bad     => resp<problem> & { status?: = 400 }
                    op      => { response: (created | bad) }""");
        List<Diagnostic> problems = tson.validateSchema(declared);
        assertEquals(List.of(), problems, () -> "expected a clean resolution, got " + problems);

        var entries = tson.schemaRegistry().get("https://s.example.com/2027/41/p-1.tn").orElseThrow()
                .entries();
        TypeInline response = assertInstanceOf(TypeInline.class,
                ((RecordBody) entries.get("op")).fields().get("response").type());
        assertEquals(List.of("created", "bad"), assertInstanceOf(ChoiceBody.class, response.of()).variants().stream()
                .map(v -> ((TypeRef) v).name()).toList(), "the choice names both declarations");
        RecordField status = ((RecordBody) entries.get("created")).fields().get("status");
        assertEquals(FieldRole.FIXED, status.role());
        assertEquals("201", status.value().orElseThrow().text());
    }

    // ── decided upstream: a value differing per application is pinned where the application is declared ──

    /**
     * <b>A parametric record takes types, never values</b> ([TSON-SCHEMA] §5.10): an argument is a reference, so {@code
     * resp<order, 201>} over {@code resp => <T, S> { status: int32 = S  body: T }} is a parse error at the {@code
     * 201}. A value that differs per application is written where the application is declared, {@code created =>
     * resp<order> & { status?: = 201 }}, and the restatement both carries 201 and enforces it: a document writing
     * {@code status: 999} is refused {@code FIELD_FIXED}, which is what keeps the {@code response<T>} design sound.
     *
     * <p>Read from the entries, {@code created}'s {@code status} is {@link FieldRole#FIXED} with {@code 201}, and
     * optional, as the restatement's {@code status?:} marks it: a document may leave the key out, and one writing it
     * writes the pinned value.
     */
    @Test
    void aValueDifferingPerApplicationIsPinnedWhereTheApplicationIsDeclared() {
        String valueParameter = """
                !!id:"https://s.example.com/2027/41/p-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema {
                    order    => { sku: text }
                    resp     => <T, S> { status: int32 = S  body: T }
                    created  => resp<order, 201>
                }""";
        Tson refusing = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> null)));
        List<Diagnostic> refused = refusing.validateSchema(valueParameter);
        assertEquals(List.of(Diagnostic.Code.VALIDATION_ERROR), refused.stream().map(Diagnostic::code).toList(),
                () -> "" + refused);
        assertTrue(refused.getFirst().message().startsWith("'201' is no type argument: an argument is a type, written"
                + " as a reference"), refused.getFirst().message());

        String schema = """
                !!id:"https://s.example.com/2027/41/p-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema {
                    order    => { sku: text }
                    resp     => <T> { status: int32  body: T }
                    created  => resp<order> & { status?: = 201 }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> schema)));
        tson.resolve(schema);
        String header = "!!import:\"https://s.example.com/2027/41/p-1.tn\"\n";

        assertEquals(List.of(), tson.validate(header
                + "!created { status: 201  body: !order { sku: \"a\" } }"));
        assertTrue(tson.validate(header + "!created { status: 999  body: !order { sku: \"a\" } }").stream()
                        .anyMatch(d -> d.code() == Diagnostic.Code.FIELD_FIXED),
                "the pinned value constrains -- the whole point of `= 201`");

        RecordField status = ((RecordBody) tson.schemaRegistry().get("https://s.example.com/2027/41/p-1.tn")
                .orElseThrow().entries().get("created")).fields().get("status");
        assertEquals(FieldRole.FIXED, status.role());
        assertEquals("201", status.value().orElseThrow().text());
        assertTrue(status.optional(), "the restatement marks the name, so the key may be left out");
    }

    // ── one namespace: every name an imported layer declares resolves in the importer ─────────────

    /**
     * <b>A layer's declarations are names its importer may use, every kind of them.</b> A schema's namespace is
     * its own entries and every entry its {@code !!import}s bring in, one namespace with no second store for a
     * layer's vocabulary ([TSON-SCHEMA] §2.2.3, §3.4), so an atom, a record, a namespace type and a parametric
     * record's application, each declared by the imported layer, all resolve where the importer names them. A
     * parametric record named bare is no type in either place, {@link #aParametricRecordsBareNameAsAFieldTypeIsRefused}.
     * The layer imports {@code numeric.tn} beside the kernel for the atom's {@code integer}.
     */
    @Test
    void everyNameAnImportedLayerDeclaresResolvesInTheImporter() {
        String metaSource = meta("""
                  scalar => !integer ^ { min: 100  max: 599 }
                  plain  => { a: text }
                  box    => <T> { v: T }
                  item   => { a: text }
                  ctor   => !meta.namespace { key_type: meta.identifier  value_type: item }""",
                "https://tson.io/2027/41/m/numeric.tn");

        record Case(String label, String declaration) {
        }
        List<Case> cases = List.of(
                new Case("an atom", "  x => { s: scalar }"),
                new Case("a record", "  x => { s: plain }"),
                new Case("a namespace type as a type", "  x => { s: ctor }"),
                new Case("a parametric record, applied", "  x => box<text>"));

        for (Case one : cases) {
            String doc = governed(one.declaration());
            assertEquals(List.of(), tson(metaSource, doc).validateSchema(doc), one.label());
        }
    }

    /** And the control: the same parametric record declared locally applies fine. */
    @Test
    void aLocallyDeclaredParametricRecordApplies() {
        String metaSource = meta("""
                  item => { a: text }
                  ctor => !meta.namespace { key_type: meta.identifier  value_type: item }""");
        String doc = governed("  local => <T> { v: T }\n  x => local<text>");

        tson(metaSource, doc).resolve(doc);
    }

    // ── fixed upstream: a Java component the meta layer does not declare ─────────────────────────

    /**
     * A Java component the meta declaration does not declare is a consumer's wiring mistake, and strict binding
     * names both sides rather than letting it surface as a library fault.
     */
    @Test
    void aJavaComponentTheMetaDoesNotDeclareIsReported() {
        String metaSource = meta("""
                  operation => { method: text  path: text  responses: [meta.type_ref] }
                  ops       => !meta.namespace { key_type: meta.identifier  value_type: operation }""");
        String doc = governed("""
                  y   => { a: text }
                  api => !ops { op => { method: "GET"  path: "/x"  responses: [ y ] } }""");

        // io.ltr8.tson.rest.schema.Operation has `request`, `response`, `errors` and more; this meta declares none.
        BindMismatchException thrown = assertThrows(BindMismatchException.class,
                () -> tson(metaSource, doc, "io.ltr8.tson.rest.schema").resolve(doc));

        assertTrue(thrown.getMessage().contains("component 'request'") && thrown.getMessage().contains("'method'"),
                thrown.getMessage());
    }

    // ── decided upstream: a parametric record takes no value, and a rest projection is written out ──

    /**
     * <b>A parametric record's body is a record body</b> ([TSON-SCHEMA] §5.10), so a parametric record over an http
     * projection, {@code fetching => <T> !rest.projection { … }}, is refused at its declaration: a {@code !rest.projection {
     * … }} is a value of the record type {@code rest.projection}, no type, and a parametric record over a value is no
     * record. The remedy the refusal names is one value per instantiation, which for an API description is the
     * projection written out, {@code orders => !rest.projection { … }}, and that describes to its route the way any
     * projection does. Asserted through {@link io.ltr8.tson.rest.TsonServiceDescription}, the consumer the
     * projection is for.
     */
    @Test
    void aParametricRecordOverAnHttpValueIsRefused() {
        String types = """
                  order     => { sku: text }
                  order_ref => { id: text }
                """;
        String parametric = types + """
                  fetching  => <T> !rest.projection { resources: { "/orders/{id}" => {
                    @service.safe GET => !rest.operation { request: order_ref  response: T } } } }
                  orders    => fetching<order>""";

        String refused = assertThrows(io.ltr8.tson.base.SchemaValidationException.class,
                () -> resolveAgainstServiceMeta(parametric)).getMessage();
        assertTrue(refused.contains("a parametric record's body is a record body")
                && refused.contains("Declare one value per instantiation"), refused);

        String written = types + """
                  orders    => !rest.projection { resources: { "/orders/{id}" => {
                    @service.safe GET => !rest.operation { request: order_ref  response: order } } } }""";
        var described = TsonRestSchema.describedBy(resolveAgainstServiceMeta(written), API_ID);

        assertEquals(List.of("GET /orders/{id}"),
                described.routes().stream().map(io.ltr8.tson.rest.TsonRoute::key).sorted().toList());
        var get = described.route(io.ltr8.tson.rest.schema.HttpVerb.GET, "/orders/{id}").orElseThrow();
        assertEquals("order", get.response().orElseThrow().name());
    }

    /**
     * <b>An http path key is text, judged by its pattern alone and held as written.</b> {@code rest.resources} is
     * a plain map keyed by {@code path_template}, a text family with an ASCII-exact {@code pattern}, so a path key is
     * no name and [TSON-DATA] §8.2's name hygiene never reaches it: the root path, a single segment and a literal
     * segment each describe to a route, and so do {@code /l} and {@code /I} side by side, two keys a look-alike scope
     * of names would refuse together. A path in Cyrillic and a mixed-script one are refused by the pattern, the
     * refusal naming the key as written, and neither by a script rule.
     */
    @Test
    void anHttpPathKeyIsJudgedByItsPatternAlone() {
        String body = """
                  order  => { sku: text }
                  orders => !rest.projection {
                    resources: { "%s" => { @service.safe GET => !rest.operation { response: order } } }
                  }""";

        for (String path : List.of("/", "/x", "/orders/42")) {
            var described = assertDoesNotThrow(() -> TsonRestSchema.describedBy(
                    resolveAgainstServiceMeta(body.formatted(path)), API_ID), path);
            assertTrue(described.route(io.ltr8.tson.rest.schema.HttpVerb.GET, path).isPresent(), path);
        }
        String alike = body.formatted("/l").replace("} } }", "} }\n      \"/I\" => { @service.safe GET => "
                + "!rest.operation { response: order } } }");
        var both = assertDoesNotThrow(() -> TsonRestSchema.describedBy(resolveAgainstServiceMeta(alike), API_ID));
        assertEquals(List.of("GET /I", "GET /l"),
                both.routes().stream().map(io.ltr8.tson.rest.TsonRoute::key).sorted().toList());
        for (String path : List.of("/путь", "/pаth")) {
            String refused = assertThrows(RuntimeException.class,
                    () -> resolveAgainstServiceMeta(body.formatted(path))).getMessage();
            assertTrue(refused.contains("'rest.path_template': \"" + path + "\" does not match the required "
                    + "pattern") && !refused.contains("script"), refused);
        }
    }

    /**
     * Resolves {@code declarations} as a schema governed by this project's own {@code service.tn} and {@code rest.tn}.
     * The probe meta the other tests use would do for the parse, but not past it: once these declarations resolve far enough
     * to bind, its minimal records disagree with this project's bound classes. The real meta is also the one whose
     * payoff this is.
     */
    private static Tson resolveAgainstServiceMeta(String declarations) {
        String doc = """
                !!id:"%s"
                !!import:"%s"
                !!import:"%s"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                %s
                }""".formatted(API_ID, TsonServiceSchema.ID, TsonRestSchema.ID, declarations);
        Tson tson = TsonRestSchema.tson(ProcessorConfig.defaults());
        tson.resolve(doc);
        return tson;
    }

    // ── not a gap: an entry's two annotation positions ───────────────────────────────────────────

    /**
     * <b>Not a gap, and pinned because it reads like one.</b> A schema entry has two annotation positions and
     * they land in different places: before the name annotates the <em>entry</em> and is read from the entries
     * map, after the arrow annotates the <em>definition</em> and is read from the schema's {@code factsOf}.
     * Checking only the second for an annotation written in the first position looks exactly like the
     * annotation being dropped — which is what makes both retention rules worth asserting.
     */
    @Test
    void anEntrysTwoAnnotationPositionsLandInDifferentPlaces() {
        String schema = """
                !!id:"https://s.example.com/2027/41/p-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                  @doc:"on the entry"
                  before => { a: text }
                  after  => @doc:"on the definition" { a: text }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> schema)));
        tson.resolve(schema);
        var resolved = tson.schemaRegistry().get("https://s.example.com/2027/41/p-1.tn").orElseThrow();
        var entries = resolved.entries();

        assertEquals(java.util.Optional.of("on the entry"),
                entries.getAnnotations("before").value("doc", String.class));
        assertEquals(List.of(), resolved.factsOf("before").annotations().values(),
                "not here -- looking only here is the mistake");

        assertEquals(java.util.Optional.of("on the definition"),
                resolved.factsOf("after").annotations().value("doc", String.class));
    }

    /** And an annotation naming no type is refused, wherever it is written. */
    @Test
    void anUnknownAnnotationOnAnEntryIsRefused() {
        String schema = """
                !!id:"https://s.example.com/2027/41/p-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                  @nosuchtype:"x"
                  thing => { a: text }
                }""";

        assertTrue(assertThrows(RuntimeException.class,
                () -> Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> schema))).resolve(schema))
                .getMessage().contains("does not name a type"));
    }

    // ── a namespace entry's own guarantee, which nothing else asserts here ───────────────────────

    /** An entry holding a namespace value is not a type, so a position a type-ref occupies refuses it at link. */
    @Test
    void aNamespaceEntryCannotBeUsedWhereATypeBelongs() {
        String metaSource = meta("""
                  operation => { method: text  path: text  responses: [meta.type_ref] }
                  ops       => !meta.namespace { key_type: meta.identifier  value_type: operation }""");
        String doc = governed("""
                  y      => { a: text }
                  api    => !ops { op => { method: "GET"  path: "/x"  responses: [ y ] } }
                  holder => { o: api }""");

        String message = assertThrows(RuntimeException.class,
                () -> tson(metaSource, doc, "io.ltr8.tson.rest.probe").resolve(doc)).getMessage();

        assertTrue(message.contains("a value and not a type"), message);
    }

    /**
     * A namespace type declares its facets and nothing else: a value of it is the map alone, so a field beyond the
     * facets {@code meta.namespace} has as a composition of {@code meta.map} -- {@code key_type} and {@code value_type},
     * {@code ordered}, {@code min_items} and {@code max_items} among them -- has nowhere to be written, and {@code
     * meta.namespace}'s own record reader refuses it as an unknown field, listing the facets. That is why {@code
     * service.tn}'s {@code service.protocol} is a record holding one namespace-typed field, and {@code rest.tn}'s
     * {@code rest.projection} a record too, so that what a projection claims about the protocols behind it, {@code
     * binds} and {@code not_bound}, are fields beside its {@code resources}.
     */
    @Test
    void aNamespaceTypeDeclaresOnlyItsFacets() {
        String metaSource = meta("""
                  operation => { method: text }
                  ops       => !meta.namespace {
                    key_type: meta.identifier  value_type: operation  extends: [operation]
                  }""");

        List<Diagnostic> problems = tson(metaSource, governed("  y => { a: text }")).validateSchema(metaSource);

        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList(),
                () -> "" + problems);
        assertTrue(problems.getFirst().message().contains("unknown field 'extends' on 'meta.namespace'"),
                problems.getFirst().message());
        assertTrue(problems.getFirst().message().endsWith("whose fields are (chain | access_pattern | size_type | "
                + "key_type | value_type | voidable | ordered | min_items | max_items)"), problems.getFirst().message());
    }

    // ── open: a reference inside an annotation's value is not judged in a schema document ─────────────

    /**
     * <b>The resolver does not judge a reference inside an annotation's value in a schema document.</b> [TSON-SCHEMA]
     * §5.12 puts an annotation's value among the slots a reference is judged at, so this is an implementation gap. A
     * layer may declare an annotation whose value holds references -- {@code binds => @meta.annotation
     * [meta.ref<protocol>]}, or a record carrying a {@code meta.ref<exchange>} -- and the value's <em>shape</em> is
     * checked ({@code @binds:42} is refused), but no name in it is: an unknown protocol and an exchange key the
     * protocol does not hold both load clean. The {@code [meta.ref<protocol>]} elements and the record's {@code
     * meta.ref<exchange>} each arrive as a {@code ValueRef} holding the name and never delivered: {@code isResolved()}
     * is false and {@code get()} throws, where the same reference in a field of a value entry is delivered when the
     * schema links. {@code UPSTREAM.md}'s entry "A reference inside an annotation's value is not judged in a schema
     * document".
     *
     * <p>{@code service.tn} holds no reference inside an annotation's value: a rest projection's claims are fields of
     * {@code rest.projection}, judged at load and delivered, so nothing in this project depends on the gap. When it is
     * fixed, the clean load below flips.
     */
    @Test
    void aReferenceInsideAnAnnotationValueIsNotJudged() {
        String metaSource = meta("""
                  exchange      => { request?: meta.type_ref }
                  exchange_name => meta.identifier
                  protocol      => !meta.namespace { key_type: exchange_name  value_type: exchange }
                  exemption     => { exchange: meta.ref<exchange>  reason: text }
                  binds         => @meta.annotation [meta.ref<protocol>]
                  not_bound     => @meta.annotation [exemption]""");
        String unsound = governed("""
                  order  => { sku: text }
                  orders => !protocol { place => { request: order } }
                  @binds:[no_such]
                  @not_bound:[ { exchange: orders.no_such  reason: "later" } ]
                  holder => { a: text }""");
        Tson tson = tson(metaSource, unsound, "io.ltr8.tson.rest.probe.annotation");

        assertEquals(List.of(), tson.validateSchema(unsound), "neither name is judged");

        var annotations = tson.schemaRegistry().get(API_ID).orElseThrow().entries().getAnnotations("holder");
        List<?> bound = annotations.value("binds", List.class).orElseThrow();
        ValueRef<?> element = assertInstanceOf(ValueRef.class, bound.getFirst());
        assertEquals(List.of("no_such"), bound.stream().map(e -> assertInstanceOf(ValueRef.class, e).name())
                .toList(), "a [meta.ref<protocol>] element arrives as a ValueRef holding the name");
        assertFalse(element.isResolved(), "and is never delivered");
        assertEquals("'no_such' is not yet resolved: a reference is delivered when its schema links, and this one "
                + "has not", assertThrows(IllegalStateException.class, element::get).getMessage());
        var exemption = assertInstanceOf(io.ltr8.tson.rest.probe.annotation.Exemption.class,
                annotations.value("not_bound", List.class).orElseThrow().getFirst());
        assertEquals("orders.no_such", exemption.exchange().name(),
                "a meta.ref<exchange> arrives as a ValueRef holding the name");
        assertFalse(exemption.exchange().isResolved(), "and is never delivered");

        String misshapen = governed("  @binds:42\n  holder => { a: text }");
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR),
                tson(metaSource, misshapen, "io.ltr8.tson.rest.probe.annotation").validateSchema(misshapen).stream()
                        .map(Diagnostic::code).toList(),
                "the value's shape is checked");
    }

    // ── a constraint: a namespace is keyed by an identifier family ───────────────────────────────

    /**
     * <b>Revision 39 keys a namespace by names: its {@code key_type} must be an identifier family.</b> A {@code
     * text_type} with a {@code pattern} is refused as a key type where the meta layer declares it, since {@code
     * key_type} is a {@code meta.identifier_ref}. It is required: a namespace states its key family, there being
     * no default one. An {@code identifier_type} widened with {@code start_add} and {@code continue_add} is
     * admitted, and still carries a {@code pattern} that is enforced at the key.
     *
     * <p>{@code service.tn}'s {@code service.exchanges} is keyed this way, by {@code service.exchange_name}. Its
     * {@code rest.resources} is no namespace but a plain map, so its key, {@code rest.path_template}, is a
     * text family with a {@code pattern}: nothing references a path, so a path need not be a name.
     */
    @Test
    void aNamespaceKeyTypeMustBeAnIdentifierFamily() {
        String textKeyed = meta("""
                  exchange => { request?: meta.type_ref }
                  path     => !unicode.text_type { pattern: "/[a-z]*" }
                  paths    => !meta.namespace { key_type: path  value_type: exchange }""");
        List<Diagnostic> refused = tson(textKeyed, governed("  y => { a: text }")).validateSchema(textKeyed);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), refused.stream().map(Diagnostic::code).toList(),
                () -> "" + refused);
        assertTrue(refused.getFirst().message().contains("'paths' key_type names 'path', which is no identifier "
                + "family"), refused.getFirst().message());

        String unkeyed = meta("""
                  exchange => { request?: meta.type_ref }
                  paths    => !meta.namespace { value_type: exchange }""");
        List<Diagnostic> keyless = tson(unkeyed, governed("  y => { a: text }")).validateSchema(unkeyed);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), keyless.stream().map(Diagnostic::code).toList(),
                () -> "" + keyless);
        assertTrue(keyless.getFirst().message().contains("missing required field 'key_type' for 'meta.namespace'"),
                keyless.getFirst().message());

        String identifierKeyed = meta("""
                  exchange => { request?: meta.type_ref }
                  path     => !unicode.identifier_type {
                    start: NONE  start_add: "/"  continue_add: "/"  pattern: "/[a-z/]*" }
                  paths    => !meta.namespace { key_type: path  value_type: exchange }""");
        String sound = governed("  order => { sku: text }\n  p => !paths { \"/orders\" => { request: order } }");
        assertEquals(List.of(), tson(identifierKeyed, sound, "io.ltr8.tson.rest.probe.annotation")
                .validateSchema(sound));
        String unmatched = governed("  order => { sku: text }\n  p => !paths { \"/Orders\" => { request: order } }");
        List<Diagnostic> problems = tson(identifierKeyed, unmatched, "io.ltr8.tson.rest.probe.annotation")
                .validateSchema(unmatched);
        assertEquals(1, problems.size(), () -> "" + problems);
        assertTrue(problems.getFirst().message().contains("does not match the required pattern"),
                problems.getFirst().message());
    }

    // ── fixed upstream: a kind-typed slot on a tagged subtype is judged at any depth ─────────────────

    /**
     * <b>A name's slot type comes with the name from the read, so where the value sits does not matter.</b> {@code op}
     * declares the kind-typed {@code request} its base {@code endpoint} lacks. Held under a key of a namespace, or in a
     * record's map field one level further down ({@code resource.endpoints}), {@code !op { request: order }} resolves
     * and {@code !op { request: no_such }} is refused naming the full path. The reader built from the slot's
     * declaration records its type beside the name, so the linker never walks declared types back to it.
     *
     * <p>{@code rest.tn} holds every {@code !rest.operation} this way, in a {@code rest.resource}'s map field
     * under a path key of a {@code rest.resources}. Pinned because a gap here stops a sound schema resolving.
     */
    @Test
    void aKindSlotOnASubtypeBehindARecordFieldIsJudged() {
        String metaSource = meta("""
                  endpoint  => abstract {}
                  op        => endpoint & { request?: meta.type_ref }
                  ops       => !meta.namespace { key_type: meta.identifier  value_type: endpoint }
                  resource  => { endpoints: {meta.identifier => endpoint} }
                  resources => !meta.namespace { key_type: meta.identifier  value_type: resource }""");

        String inHand = governed("  order => { sku: text }\n  r => !ops { get => !op { request: order } }");
        assertEquals(List.of(), tson(metaSource, inHand, "io.ltr8.tson.rest.probe.subtype").validateSchema(inHand));

        String behindAField = governed(
                "  order => { sku: text }\n  r => !resources { o => { endpoints: { get => !op { request: order } } } }");
        assertEquals(List.of(), tson(metaSource, behindAField, "io.ltr8.tson.rest.probe.subtype")
                .validateSchema(behindAField));

        String unsound = governed(
                "  order => { sku: text }\n  r => !resources { o => { endpoints: { get => !op { request: no_such } } } }");
        List<Diagnostic> problems = tson(metaSource, unsound, "io.ltr8.tson.rest.probe.subtype").validateSchema(unsound);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList(),
                () -> "" + problems);
        assertTrue(problems.getFirst().message().contains("'r' at /o/endpoints/get/request"),
                problems.getFirst().message());
    }

    // ── fixed upstream: a reference walks through a record value's field ─────────────────────────────

    /**
     * <b>A {@code ref<T>} name past a record value's field is judged and delivered</b>, as a key-only walk is. An
     * interface held under a key that keeps its methods in a namespace-typed field is reached as {@code
     * i.orders.methods.place}, walking an entry, a key, a field and a key; the walk reads the field through the
     * descriptor that bound the host. A key missing past the field is refused. {@code service.tn}'s own {@code
     * meta.ref<service.exchange>} walks an entry, a field and a key, {@code orders.exchanges.place_order}, so the layer
     * depends on this walk, and a regression to a gap fails here as well as at every description.
     */
    @Test
    void aReferenceThroughARecordValuesFieldIsJudged() {
        String metaSource = meta("""
                  method   => { request?: meta.type_ref }
                  methods  => !meta.namespace { key_type: meta.identifier  value_type: method }
                  iface    => { methods: methods }
                  ifaces   => !meta.namespace { key_type: meta.identifier  value_type: iface }
                  plain    => { methods: {meta.identifier => method} }
                  plains   => !meta.namespace { key_type: meta.identifier  value_type: plain }
                  binding  => { method: meta.ref<method> }
                  bindings => !meta.namespace { key_type: meta.identifier  value_type: binding }""");
        String interfaces =
                "  order => { sku: text }\n  i => !ifaces { orders => { methods: { place => { request: order } } } }";

        String sound = governed(interfaces + "\n  b => !bindings { p => { method: i.orders.methods.place } }");
        assertEquals(List.of(), tson(metaSource, sound, "io.ltr8.tson.rest.probe.field").validateSchema(sound));

        String unsound = governed(interfaces + "\n  b => !bindings { p => { method: i.orders.methods.cancel } }");
        List<Diagnostic> problems = tson(metaSource, unsound, "io.ltr8.tson.rest.probe.field").validateSchema(unsound);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList(),
                () -> "" + problems);
        assertTrue(problems.getFirst().message().contains("cancel"), problems.getFirst().message());

        String plain = governed("  order => { sku: text }\n  p => !plains { orders => { methods: { place => {"
                + " request: order } } } }\n  b => !bindings { q => { method: p.orders.methods.place } }");
        List<Diagnostic> unentered = tson(metaSource, plain, "io.ltr8.tson.rest.probe.field").validateSchema(plain);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), unentered.stream().map(Diagnostic::code).toList(),
                () -> "" + unentered);
        assertTrue(unentered.getFirst().message().contains("a map that is no namespace, so it is not entered by name"),
                unentered.getFirst().message());
    }

    // ── a contract: a value's name binds to a ValueRef or a String, never a TypeRef ───────────────────

    /**
     * <b>A {@code meta.ref<T>} slot bound to a {@code String} component receives the qualified name as text, judged
     * all the same.</b> A value's name has two documented hosts: a {@code ValueRef}, which also receives the value the
     * name reaches ({@link #aValueReferenceIsDeliveredToAValueRefAndRefusedAtATypeRef}), and a {@code String}, which
     * receives the name alone. {@code binding_name}'s {@code method} is the slot {@link
     * #aReferenceThroughARecordValuesFieldIsJudged} binds to a {@code ValueRef}: here it arrives as {@code
     * "orders.get"}, and a name reaching no entry is refused as there. A contract pin: it holds the second host.
     */
    @Test
    void aReferenceSlotBoundToAStringComponentIsJudged() {
        String metaSource = meta("""
                  method        => { request?: meta.type_ref }
                  methods       => !meta.namespace { key_type: meta.identifier  value_type: method }
                  binding_name  => { method: meta.ref<method> }
                  binding_names => !meta.namespace { key_type: meta.identifier  value_type: binding_name }""");
        String orders = "  order => { sku: text }\n  orders => !methods { get => { request: order } }";

        String sound = governed(orders + "\n  b => !binding_names { one => { method: orders.get } }");
        Tson tson = tson(metaSource, sound, "io.ltr8.tson.rest.probe.field");
        assertEquals(List.of(), tson.validateSchema(sound));
        var entry = assertInstanceOf(ValueEntry.class,
                tson.schemaRegistry().get(API_ID).orElseThrow().entries().get("b"));
        var bound = assertInstanceOf(io.ltr8.tson.rest.probe.field.BindingName.class,
                assertInstanceOf(Namespace.class, entry.value()).get("one"));
        assertEquals("orders.get", bound.method());

        String unsound = governed(orders + "\n  b => !binding_names { one => { method: nobody.get } }");
        List<Diagnostic> problems = tson(metaSource, unsound, "io.ltr8.tson.rest.probe.field").validateSchema(unsound);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList(),
                () -> "" + problems);
        assertTrue(problems.getFirst().message().contains("'nobody' is no entry of this schema or its imports"),
                problems.getFirst().message());
    }

    /**
     * <b>A value's name is delivered to a {@code ValueRef} component, and a {@code TypeRef} component there is refused
     * when the schema compiles for binding.</b> At {@code binding}'s {@code method: meta.ref<method>}, a value entry
     * {@code b} writing {@code orders.get} binds a {@code ValueRef<Method>} that holds the name and, the schema linked,
     * is delivered the bound {@code Method} the name reaches. The same name in a data document is delivered at the
     * read. A {@code TypeRef} component at that slot is a {@code BIND_MISMATCH} naming both hosts, a value being no
     * type: what {@code prepareToRead} turns into a startup failure. A reference inside an annotation's value is
     * never delivered ({@link #aReferenceInsideAnAnnotationValueIsNotJudged}). A contract pin.
     */
    @Test
    void aValueReferenceIsDeliveredToAValueRefAndRefusedAtATypeRef() {
        String metaSource = meta("""
                  method   => { request?: meta.type_ref }
                  methods  => !meta.namespace { key_type: meta.identifier  value_type: method }
                  binding  => { method: meta.ref<method> }
                  bindings => !meta.namespace { key_type: meta.identifier  value_type: binding }""");
        String sound = governed("  order => { sku: text }\n  orders => !methods { get => { request: order } }\n"
                + "  b => !bindings { one => { method: orders.get } }");
        Tson tson = tson(metaSource, sound, "io.ltr8.tson.rest.probe.field");
        assertEquals(List.of(), tson.validateSchema(sound));
        var entry = assertInstanceOf(ValueEntry.class,
                tson.schemaRegistry().get(API_ID).orElseThrow().entries().get("b"));
        var bound = assertInstanceOf(io.ltr8.tson.rest.probe.field.Binding.class,
                assertInstanceOf(Namespace.class, entry.value()).get("one"));
        assertEquals("orders.get", bound.method().name());
        assertTrue(bound.method().isResolved(), "delivered when the schema links");
        assertEquals("order", assertInstanceOf(io.ltr8.tson.rest.probe.field.Method.class, bound.method().get())
                .request().name());

        var inData = tson.objectReader().read("!!import:\"" + API_ID + "\"\n!binding { method: orders.get }",
                io.ltr8.tson.rest.probe.field.Binding.class);
        assertInstanceOf(io.ltr8.tson.rest.probe.field.Method.class, inData.method().get(), "delivered at the read");

        List<Diagnostic> refused = tson(metaSource, sound, "io.ltr8.tson.rest.probe.typeref").validateSchema(sound);
        assertEquals(List.of(Diagnostic.Code.BIND_MISMATCH), refused.stream().map(Diagnostic::code).distinct()
                .toList(), () -> "" + refused);
        assertTrue(refused.getFirst().message().contains("field 'method' holds a value by name (meta.ref<method>), "
                + "and component 'method' holds a TypeRef -- a value is no type, so declare it ValueRef, which "
                + "receives the value its name reaches, or String, which receives the name"),
                refused.getFirst().message());
    }

    // ── open: an application in a data value is refused as its head, then a separator ───────────────

    /**
     * <b>An application at a reference slot in a data value is refused twice, and neither names the form; the same
     * application as a tag is refused once, naming the remedy.</b> {@code !pick { m: page<order> }} yields an {@code
     * ATOM_CONSTRAINT_VIOLATION} at {@code /m} on the head {@code page} alone, read as a complete bare token and found
     * no member of the kind, then the generic separator parse error at the {@code <}. {@code !page<order> { … }} yields
     * one parse error saying an argument list is schema syntax and how to name the application. [TSON-DATA] §8.1 lists
     * a special token the data grammar gives no role, {@code <} among them, as a parse error (§7.2.5). Both bodies are
     * a 400 {@code invalid-document} through the codec. {@code UPSTREAM.md}'s entry: when fixed, the first refusal is one
     * diagnostic at the application naming the form, and the assertions on it flip.
     */
    @Test
    void anApplicationInADataValueIsRefusedAsItsHeadThenASeparatorAndAsATagByItsRemedy() {
        String metaSource = meta("  pick => { m: meta.type_ref }");
        String doc = governed("""
                  order      => { sku: text }
                  page       => <T> { items: [T] }
                  order_page => page<order>""");
        Tson tson = tson(metaSource, doc);
        assertEquals(List.of(), tson.validateSchema(doc));
        String data = "!!import:\"" + API_ID + "\"\n";
        assertEquals(List.of(), tson.validate(data + "!pick { m: order_page }"));

        List<Diagnostic> sugar = tson.validate(data + "!pick { m: page<order> }");
        assertEquals(List.of(Diagnostic.Code.ATOM_CONSTRAINT_VIOLATION, Diagnostic.Code.VALIDATION_ERROR),
                sugar.stream().map(Diagnostic::code).toList(), () -> "" + sugar);
        assertEquals(Optional.of("/m"), sugar.getFirst().path());
        assertTrue(sugar.getFirst().message().startsWith("'meta.type_ref': \"page\" is not a member of this kind -- "
                + "expected the name of a type whose value IS-A 'meta.type', one of ["), sugar.getFirst().message());
        assertEquals("adjacent values must be separated by whitespace, a comma, or both", sugar.get(1).message());

        List<Diagnostic> tag = tson.validate(data + "!page<order> { items: [] }");
        assertEquals(List.of(Diagnostic.Code.VALIDATION_ERROR), tag.stream().map(Diagnostic::code).toList(),
                () -> "" + tag);
        assertEquals("'!page<...>' applies type arguments, which are schema syntax and not available in a data value "
                + "(§3.2): a data type-ref is a bare name. Name the application in the schema ('my_type => page<...>') "
                + "and write '!my_type' here", tag.getFirst().message());

        TsonHttpCodec codec = new TsonHttpCodec(tson);
        for (String body : List.of("!pick { m: page<order> }", "!page<order> { items: [] }")) {
            TsonHttpException refused = assertThrows(TsonHttpException.class, () -> codec.readTree(
                    new ByteArrayInputStream((data + body).getBytes(StandardCharsets.UTF_8)), "application/tson"));
            assertEquals(TsonHttpException.BAD_REQUEST, refused.status(), body);
            assertEquals(Optional.of(TsonHttpException.TYPES + "invalid-document"), refused.problem().type(), body);
        }
    }

    // ── not a gap: a reference in a data document is judged ──────────────────────────────────────────

    /**
     * <b>In a data document a reference, to a type or to a value, is a name judged against the closure the document
     * imports</b> ([TSON-SCHEMA] §3.3.4, §5.12). At {@code m: meta.ref<order>} the value entry {@code o1} reads, while
     * an undeclared name and the type {@code order} are refused; at {@code m: meta.ref<exchange>} the exchange {@code
     * orders.place_order} reads, reached through the namespace value by key, and a key the namespace does not hold is
     * refused. {@link #EXCHANGES} supplies {@code exchange} and {@code protocol}. Pinned because an agent plan's
     * {@code method} would be checked this way ({@code experiments/agent/}).
     */
    @Test
    void aValueReferenceInADataDocumentIsJudged() {
        String doc = governed("""
                  order    => { sku: text }
                  rpick    => { m: meta.ref<order> }
                  o1       => !order { sku: "x" }
                  orders   => !protocol { place_order => { request: order } }
                  pick     => { m: meta.ref<exchange> }""");
        Tson tson = tson(EXCHANGES, doc);
        assertEquals(List.of(), tson.validateSchema(doc));
        String data = "!!import:\"" + API_ID + "\"\n";

        assertEquals(List.of(), tson.validate(data + "!rpick { m: o1 }"));
        assertEquals(List.of(), tson.validate(data + "!pick { m: orders.place_order }"));

        Diagnostic undeclared = onlyViolation(tson.validate(data + "!rpick { m: no_such }"));
        assertEquals(Optional.of("/m"), undeclared.path());
        assertTrue(undeclared.message().contains("'no_such' is no entry of this schema or its imports"),
                undeclared.message());

        String aType = onlyViolation(tson.validate(data + "!rpick { m: order }")).message();
        assertTrue(aType.contains("this reference wants an 'order'") && aType.contains("which is no 'order'"), aType);

        String noKey = onlyViolation(tson.validate(data + "!pick { m: orders.no_such }")).message();
        assertTrue(noKey.contains("'orders' has no key 'no_such'"), noKey);
    }

    private static Diagnostic onlyViolation(List<Diagnostic> problems) {
        assertEquals(List.of(Diagnostic.Code.ATOM_CONSTRAINT_VIOLATION), problems.stream().map(Diagnostic::code)
                .toList(), () -> "" + problems);
        return problems.getFirst();
    }

    // ── decided upstream: an application at a kind slot in a value is named through a declaration ──

    /**
     * <b>Not a gap -- the spec's design, pinned because it decides how an API description applies a parametric
     * record.</b> A slot typed by a kind holds the name of a type, one bare token, and a value holds no application:
     * the braced record is refused as no type's name, and the sugar {@code page<order>} is a parse error at the
     * {@code <}, the data grammar holding no argument list ([TSON-DATA] §7.2.5), so neither diagnostic names the remedy. The
     * declaration {@code order_page => page<order>} gives the application its entry, and its name is what the slot
     * holds. The sugar's refusal is the generic separator error, which {@code UPSTREAM.md}'s entry asks to name the form
     * ({@link #anApplicationInADataValueIsRefusedAsItsHeadThenASeparatorAndAsATagByItsRemedy}).
     */
    @Test
    void anApplicationAtAKindSlotInAValueIsNamedThroughAnAlias() {
        String metaSource = meta("""
                  operation => { method: text  path: text  responses: [meta.type_ref] }
                  ops       => !meta.namespace { key_type: meta.identifier  value_type: operation }""");
        String body = """
                  order      => { sku: text }
                  page       => <T> { items: [T] }
                  order_page => page<order>
                  api        => !ops { op => { method: "GET"  path: "/x"  responses: [ %s ] } }""";

        String braced = governed(body.formatted("{ head: page  arguments: [order] }"));
        List<Diagnostic> record = tson(metaSource, braced, "io.ltr8.tson.rest.probe").validateSchema(braced);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), record.stream().map(Diagnostic::code).toList(),
                () -> "" + record);
        assertEquals("'api': the body is no value of the type 'ops' -- at /op/responses/0: expected a type's name, "
                + "found a record -- a position typed by a kind holds the name of a type, one bare token",
                record.getFirst().message());

        String sugar = governed(body.formatted("page<order>"));
        List<Diagnostic> parse = tson(metaSource, sugar, "io.ltr8.tson.rest.probe").validateSchema(sugar);
        assertEquals(List.of(Diagnostic.Code.VALIDATION_ERROR), parse.stream().map(Diagnostic::code).toList(),
                () -> "" + parse);
        assertEquals("adjacent values must be separated by whitespace, a comma, or both", parse.getFirst().message());
        assertThrows(ParseException.class,
                () -> tson(metaSource, sugar, "io.ltr8.tson.rest.probe").resolve(sugar));

        String aliased = governed(body.formatted("order_page"));
        assertEquals(List.of(), tson(metaSource, aliased, "io.ltr8.tson.rest.probe").validateSchema(aliased));
    }

    /**
     * <b>A Class 1 field name meets all three of [TSON-DATA] §8.2's rules, not only the look-alike one.</b> The
     * kind of rule that reads exactly like a test being wrong when it bites: a schemaless record's field names are
     * judged as names, so the two per-name rules reach them as well as the skeleton rule over the field
     * <em>set</em>.
     *
     * <p>Both halves are pinned because the rule decides a code, not a verdict. A within-word homograph
     * draws {@code RESTRICTED_SCRIPT} <em>as well as</em> the look-alike refusal it always drew, and the
     * script one is reported first -- which is what decides the problem {@code type} a client is sent to,
     * {@link TsonHttpException} taking the first refusal in the list. Two names each admitted on their own
     * still reach the set rule and only that. Asserting the second alone would let the first drift back
     * silently.
     */
    @Test
    void everyFieldNameOfASchemalessRecordMeetsAllThreeNameRules() {
        String cyrillicPass = new String(new int[] {0x0440, 0x0430, 0x0455, 0x0455}, 0, 4);
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> null)));

        // Mixed within one name: the per-name script rule fires, and fires first.
        assertEquals(List.of(Diagnostic.Code.RESTRICTED_SCRIPT, Diagnostic.Code.CONFUSABLE_NAMES),
                codesOf(tson, "{ admin: 1  \u0430dmin: 2 }"));

        // Each name single-script and admitted on its own, so only the set has anything to say.
        assertEquals(List.of(Diagnostic.Code.CONFUSABLE_NAMES),
                codesOf(tson, "{ pass: 1  " + cyrillicPass + ": 2 }"));
    }

    /**
     * <b>A field name is a value of its record's {@code name_type}, so only the schema a document names may judge
     * it.</b> A schemaless record's names are identifiers, and one that is not is {@code ATOM_FORM_INVALID} at its
     * own pointer -- a verdict, so a 400 -- not a parse error. A document naming a schema this
     * deployment will not supply is not judged by the schemaless rule in its place: its root is skipped unjudged,
     * so the problem a client gets carries the unusable reference alone, not name refusals a schema that admits
     * {@code "first name"} would never have made.
     */
    @Test
    void aFieldNameIsJudgedOnlyByTheSchemaTheDocumentNames() {
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of()))));

        assertEquals(List.of(Diagnostic.Code.ATOM_FORM_INVALID), codesOf(tson, "{ \"first name\": 1 }"));

        var problems = DiagnosticsReceiver.collecting();
        tson.treeReader().withDiagnostics(problems)
                .read("!!import:\"https://s.example.com/2027/41/p-1.tn\"\n{ \"first name\": 1 }");
        assertEquals(List.of(Diagnostic.Code.SCHEMA_NOT_PERMITTED),
                problems.diagnostics().stream().map(Diagnostic::code).distinct().toList());
    }

    /**
     * <b>[TSON-DATA] §9.1's nesting bound is enforced, defaults to 64, and is not a verdict.</b> A body past it
     * is a {@code LIMIT_EXCEEDED} diagnostic, not a {@code StackOverflowError} escaping every {@code catch
     * (RuntimeException)}, which is what lets this project answer it at all -- {@code TsonHttpException} maps it
     * to a 413.
     *
     * <p>All three facts are pinned together because each protects a different decision here. The default is
     * what {@code deployment.tn}'s profile publishes when a descriptor states no {@code max_depth}. That it
     * is reported rather than thrown is why the codec meets it as a diagnostic among others. And that
     * {@link Diagnostic.Code#verdict()} calls it false is what keeps the validator demo from labelling an
     * unread document rejected, and what makes 413-not-400 a considered answer rather than an accident.
     */
    @Test
    void theNestingBoundIsEnforcedAndIsNotAVerdict() {
        assertEquals(64, LimitsPolicy.defaults().maxDepth(), "\u00a79.1's own default");
        assertFalse(Diagnostic.Code.LIMIT_EXCEEDED.verdict(), "nothing past the bound was read");

        String deep = "[".repeat(200) + "]".repeat(200);
        assertEquals(List.of(Diagnostic.Code.LIMIT_EXCEEDED),
                codesOf(Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> null))), deep));
    }

    /** The codes a schemaless read of {@code document} reports, collected rather than thrown. */
    private static List<Diagnostic.Code> codesOf(Tson tson, String document) {
        var problems = DiagnosticsReceiver.collecting();
        tson.treeReader().withDiagnostics(problems).readWithoutSchema(document);
        return problems.diagnostics().stream().map(Diagnostic::code).distinct().toList();
    }

    /**
     * <b>Name hygiene defaults the two ways round, and a server inherits both.</b> [TSON-DATA] §8.2 makes
     * the restriction level a policy rather than validity, so the defaults are the library's choice and not
     * the format's -- which is exactly why they are pinned here rather than assumed. A <em>declared</em> name
     * defaults to Highly Restrictive, so a schema a request body names is refused for a homograph nobody
     * could have read correctly; a <em>value</em> defaults to unrestricted, because data may legitimately be
     * a Cyrillic display name and a script rule over payload would break ordinary documents to no end.
     *
     * <p>Both halves matter to this project and they pull opposite ways, so asserting one would leave the
     * other free to move. §8.2's "Values" paragraph names this project's own situation -- a service that
     * renders or matches untrusted values -- and says the deployment applies {@code ProcessorConfig.tokenPolicy}
     * knowingly. {@code ltr8-tson-rest} does not build the {@code Tson}, so that decision is the application's;
     * what is fixed here is what it gets if it does not make one.
     */
    @Test
    void aDeclaredNameDefaultsToHighlyRestrictiveAndAValueToUnrestricted() {
        String schema = """
                !!id:"https://example.com/2027/41/app/hygiene-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                  rec => { \u0430dmin: text }
                }""";

        String refused = assertThrows(RuntimeException.class,
                () -> Tson.of(ProcessorConfig.defaults()
                        .withSchemaAccess(SchemaAccess.of(u -> schema))).resolve(schema)).getMessage();
        assertTrue(refused.contains("HIGHLY_RESTRICTIVE"), refused);

        // The same text as a value, through a schemaless read: nothing is checked, and nothing should be.
        assertDoesNotThrow(() -> Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(u -> null))).treeReader()
                .readWithoutSchema("{ name: \"\u0430dmin\" }"));
    }

    /**
     * <b>A source returning {@code null} is refused as the contract violation it is</b> — the flipped
     * assertion of a gap that has closed, kept because this is the shape a regression would take.
     *
     * <p>{@code SchemaSource} admits {@code SchemaFetchException} and nothing else for "cannot supply
     * this", but the natural first implementation is a map and a map spells absence as {@code null}. Left
     * unchecked, that null is a bare {@code NullPointerException} frames from the cause — and since the identity
     * comes from the request body, a 500 any client could produce at will. The refusal says what is wrong, and
     * {@code ofMap} exists so the mistake need not be made.
     */
    @Test
    void aSourceReturningNullIsRefusedRatherThanThrowingAnNpe() {
        // The import is what reaches the source at all: the standard libraries are pre-loaded, so a schema naming
        // only those never consults it and the null is never returned.
        String schema = """
                !!id:"https://example.com/2027/41/app/null-source-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !!import:"https://example.com/2027/41/app/absent-1.tn"
                !schema { thing => { a: text } }""";
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> null)));

        RuntimeException refused = assertThrows(RuntimeException.class, () -> tson.resolve(schema));
        assertFalse(refused instanceof NullPointerException,
                () -> "a null return should be named, not dereferenced: " + refused);
        assertTrue(refused.getMessage() != null && refused.getMessage().contains("null"), refused.getMessage());
    }

    /**
     * And {@code ofMap} is the form that removes the trap: it refuses a miss with {@code NOT_PERMITTED}, and
     * compares by canonical identity, so a reference differing only in scheme or {@code ?sha256=} pin still
     * resolves (§2.2.1). Three demos here carried a private helper doing the first half and not the second.
     *
     * <p>{@code NOT_PERMITTED} rather than {@code NOT_FOUND} because the map is this deployment's whole
     * configuration: a schema outside it is one this deployment will not supply, a refusal, where {@code
     * NOT_FOUND} is a source that looked beyond its configuration and found nothing. Both answer 400.
     */
    @Test
    void ofMapRefusesAMissAndComparesByCanonicalIdentity() {
        String schema = """
                !!id:"https://example.com/2027/41/app/ofmap-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema { thing => { a: text } }""";
        SchemaSource source =
                SchemaSource.ofMap(Map.of("https://example.com/2027/41/app/ofmap-1.tn", schema));

        // The scheme is a transport hint, not part of the name.
        assertDoesNotThrow(() -> source.fetch("http://example.com/2027/41/app/ofmap-1.tn"));

        SchemaFetchException refused = assertThrows(SchemaFetchException.class,
                () -> source.fetch("https://example.com/2027/41/app/absent-1.tn"));
        assertEquals(SchemaFetchException.Reason.NOT_PERMITTED, refused.reason());
    }

    // ── open: RFC 6901 over TSON's map keys ─────────────────────────────────────────────────────

    private static final String KEYS_ID = "https://s.example.com/2027/41/keys-1.tn";

    private static Tson keysTson() {
        String schema = """
                !!id:"https://s.example.com/2027/41/keys-1.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema {
                  point => { x: int32  y: int32 }
                  tally => { counts?: {int32 => int32}  grid?: {point => int32}  tags?: {text => int32} }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> schema)));
        tson.resolve(schema);
        return tson;
    }

    private static List<String> pathsOf(List<Diagnostic> problems) {
        return problems.stream().map(d -> d.path().orElse("<none>")).toList();
    }

    /**
     * <b>Open: a map key's RFC 6901 reference token is its spelling, not its value.</b> A diagnostic's {@code path}
     * is an RFC 6901 pointer by {@code Diagnostic}'s own contract, and RFC 6901 assumes string keys, where a TSON
     * key may be any value ([TSON-DATA] §2.6). {@code 0x10}, {@code 16} and {@code 1_6} are one key -- the duplicate
     * is caught -- and three pointers. Both encodings agree, a JSON member name being able to spell the same
     * forms, so this is about one key having many pointers rather than about parity. Staged in {@code UPSTREAM.md}
     * under {@code json_pointer}; fails the day a key's token is its canonical text.
     */
    @Test
    void aMapKeysPointerTokenIsItsSpellingNotItsValue() {
        Tson tson = keysTson();
        String head = "!!import:\"" + KEYS_ID + "\"\n";

        assertEquals(List.of("/counts/0x10"), pathsOf(tson.validate(head + "!tally { counts: { 0x10 => oops } }")));
        assertEquals(List.of("/counts/16"), pathsOf(tson.validate(head + "!tally { counts: { 16 => oops } }")));
        assertEquals(List.of("/counts/1_6"), pathsOf(tson.validate(head + "!tally { counts: { 1_6 => oops } }")));

        // ...and yet one key: identity compares the decoded value.
        assertEquals(List.of(Diagnostic.Code.DUPLICATE_MAP_KEY),
                tson.validate(head + "!tally { counts: { 0x10 => 1  16 => 2 } }").stream()
                        .map(Diagnostic::code).toList());

        Json json = Json.of(tson.schemaRegistry());
        assertEquals(List.of("/counts/0x10"),
                pathsOf(json.validate("{\"counts\": {\"0x10\": \"oops\"}}", KEYS_ID, "tally")));
        assertEquals(List.of("/counts/16"),
                pathsOf(json.validate("{\"counts\": {\"16\": \"oops\"}}", KEYS_ID, "tally")));
    }

    /**
     * <b>Open: a compound key has no reference token, and the two encodings disagree about it.</b> TSON writes the
     * decoded key's Java {@code toString} -- {@code MapAbstractReader} replaces the placeholder with {@code
     * String.valueOf(key)} for any key that is not a single token -- which is not a location, and in bind mode names
     * the bound class ({@code /grid/Point[x=1, y=2]}) in a path a 400 hands the client. JSON, which carries a
     * compound-keyed map as an array of pairs, reports a real one into that array. The same entry, the same failure,
     * two pointers. Escaping is not the issue: {@code a/b~c} is {@code a~1b~0c} in both, as RFC 6901 requires.
     */
    @Test
    void aCompoundKeyHasNoPointerTokenAndTheEncodingsDisagree() {
        Tson tson = keysTson();
        String head = "!!import:\"" + KEYS_ID + "\"\n";
        Json json = Json.of(tson.schemaRegistry());

        assertEquals(List.of("/grid/TsonRecord[fields={x=1, y=2}, typeRef=Optional[point], annotations=[]]"),
                pathsOf(tson.validate(head + "!tally { grid: { {x: 1 y: 2} => oops } }")));
        assertEquals(List.of("/grid/0/1"),
                pathsOf(json.validate("{\"grid\": [[{\"x\": 1, \"y\": 2}, \"oops\"]]}", KEYS_ID, "tally")));

        assertEquals(List.of("/tags/a~1b~0c"), pathsOf(tson.validate(head + "!tally { tags: { \"a/b~c\" => oops } }")));
        assertEquals(List.of("/tags/a~1b~0c"),
                pathsOf(json.validate("{\"tags\": {\"a/b~c\": \"oops\"}}", KEYS_ID, "tally")));
    }

    // ── open: a JSON document cannot name its own binding ───────────────────────────────────────

    /**
     * <b>[TSON-JSON] §3.4's in-band route is not built</b>: a root annotation object led by {@code $import} is how a
     * JSON document names its own binding, and §3.5 requires it to agree with a {@code TSON-Schema} header by
     * canonical identity. tson-java's JSON reader builds only the out-of-band route, and declines an {@code $import}
     * at the root as {@code NOT_IMPLEMENTED} -- so a spec-valid body that names its binding twice, in agreement, is
     * refused today. {@code TsonHttpCodec.acceptingJson} documents it; this is what fails
     * the day it lands, so the codec can then check the agreement rather than leave it to the reader.
     *
     * <p>Asserted through {@code Json} directly, over the same schema the header route would name, so the refusal
     * is the reader's and not this project's media-type gate.
     */
    @Test
    void aJsonDocumentsInBandBindingIsRefused() {
        String schemaId = "https://s.example.com/2027/41/j-1.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/j-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                    note => { title: text }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(u -> schema)));
        tson.resolve(schema);
        Json json = Json.of(tson.schemaRegistry());

        // Out of band: the binding from outside, the body a bare value. Built.
        assertEquals(List.of(), json.validate("{\"title\": \"t\"}", schemaId, "note"));

        // In band, agreeing with it exactly: refused, where §3.4 makes it valid.
        List<Diagnostic> inBand = json.validate(
                "{\"$import\": [\"" + schemaId + "\"], \"$type\": \"note\", \"title\": \"t\"}", schemaId, "note");
        assertFalse(inBand.isEmpty(), "the in-band route has landed -- check the agreement in TsonHttpCodec");
        assertEquals(List.of(Diagnostic.Code.NOT_IMPLEMENTED), inBand.stream().map(Diagnostic::code).toList(),
                () -> "" + inBand);
        assertTrue(inBand.getFirst().message().contains("'$import'"), () -> "" + inBand);
    }

    // ── fixed upstream: the JSON bind registry binds under the bind context Tson composes ────────────────────

    /**
     * <b>{@code Json} over a {@code Tson}'s schema registry binds under the context {@code Tson} composed</b>, the
     * kernel's own vocabulary answered with the schema model's classes, as the TSON registry does: a closure holds the
     * kernel, and its records are not checked against a document's classes and refused. {@code
     * TsonHttpCodec.acceptingJson} builds its JSON reader this way, with no filter over the context.
     */
    @Test
    void jsonBindingUnderTheComposedBindContextBindsADocument() {
        String id = "https://s.example.com/2027/41/j-2.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/j-2.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                    note => { title: text }
                }""";
        ProcessorConfig configured = ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, schema))))
                .withDataBindContext(TsonBindings.of(Map.of("note", Note.class)));
        Tson tson = Tson.of(configured);
        tson.resolve(schema);
        assertEquals(new Note("t"), tson.objectReader().withSchema(id).readAs("{ title: t }", "note", Note.class),
                "the TSON reader binds under the composed context");

        Json composed = Json.of(tson.schemaRegistry());
        assertEquals(tson.dataBindContext(), composed.dataBindContext(), "the JSON reader binds under another context");
        assertEquals(new Note("t"), composed.objectReader().withSchema(id)
                .readAs("{\"title\": \"t\"}", "note", Note.class),
                "the JSON registry refuses the kernel under the composed context again");
    }

    // ── open: the JSON readers state one schema ─────────────────────────────────────────────────────

    /**
     * <b>The JSON readers state one schema, where the TSON readers state several.</b> A {@code TSON-Schema} List
     * names a binding of several schemas, read as one namespace ([TSON-JSON] §3.4, §3.5); a TSON body is read under
     * all of them through {@code withImports}, and a JSON body only under the one {@code withSchema} takes. Fails the
     * day either JSON reader can state several.
     */
    @Test
    void theJsonReadersStateOneSchema() {
        assertDoesNotThrow(() -> io.ltr8.tson.compiler.TsonObjectReader.class.getMethod("withImports", List.class));
        assertDoesNotThrow(() -> io.ltr8.tson.compiler.TsonTreeReader.class.getMethod("withImports", List.class));
        for (Class<?> reader : List.of(io.ltr8.tson.json.JsonObjectReader.class,
                io.ltr8.tson.json.JsonTreeReader.class)) {
            assertTrue(java.util.Arrays.stream(reader.getMethods()).noneMatch(method ->
                            method.getName().startsWith("with") && method.getParameterCount() == 1
                                    && method.getParameterTypes()[0] == List.class),
                    reader.getSimpleName() + " states several schemas now -- read a JSON body under its whole binding "
                            + "in TsonSchemaVersions.Routed, delete UPSTREAM.md's entry and flip this");
        }
    }

    // ── fixed upstream: the JSON bind registry binds a namespace-typed component in the closure ────────────────

    /**
     * <b>A closure holding a record whose field is a namespace binds in both encodings.</b> A schema importing {@code
     * service.tn}, read in bind mode with the layer's records bound, compiles {@code service.protocol} against {@link
     * io.ltr8.tson.service.schema.Protocol}, whose {@code exchanges} component is a {@code Namespace}: the TSON and the
     * JSON registry both bind it, so a JSON body read under a service description, here its own {@code note}, binds
     * as the same TSON body does.
     */
    @Test
    void jsonBindingBindsANamespaceComponentInTheClosure() {
        String id = "https://s.example.com/2027/41/described-1.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/described-1.tn"
                !!import:"https://tson.io/2027/41/io/ltr8/service/service.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                    note => { title: text }
                }""";
        Tson tson = TsonServiceSchema.tson(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, schema))))
                .withDataBindContext(TsonBindings.of(Map.of("note", Note.class))));
        tson.resolve(schema);
        TsonHttpCodec codec = new TsonHttpCodec(tson).acceptingJson();

        assertEquals(new Note("t"), codec.readObjectAs(new ByteArrayInputStream("{ title: t }"
                .getBytes(StandardCharsets.UTF_8)), "application/tson", id, "note", Note.class));
        assertEquals(new Note("t"), codec.readObjectAs(new ByteArrayInputStream("{\"title\": \"t\"}"
                        .getBytes(StandardCharsets.UTF_8)), "application/json", id, "note", Note.class),
                "the JSON registry refuses a namespace-typed component in the closure again");
    }

    // ── open: an unresolved name a bundled library declares does not name the library ────────────

    /**
     * <b>A schema naming {@code date} while importing {@code numeric.tn} and not {@code temporal.tn} is told only that
     * the reference is unresolved</b> -- which reads like a typo, where the fix is an import. A schema that writes
     * {@code date} having imported the libraries it reaches for other names, and not {@code temporal.tn}, meets
     * exactly this message, even under a processor composing the temporal library. The bundled documents are fixed
     * and known, so the resolver could say which one declares the name. {@code UPSTREAM.md}'s
     * entry "An unresolved name a library declares does not say which library". Fails the day the message
     * names the document.
     */
    @Test
    void anUnresolvedNameABundledLibraryDeclaresDoesNotNameTheLibrary() {
        String schema = """
                !!id:"https://example.com/2027/41/app/temporal-hint.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema { shift => { starts: date  hours: uint8 } }""";
        Tson tson = Tson.builder().standard().library(TsonTemporal.LIBRARY)
                .config(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(uri -> schema))).build();

        List<Diagnostic> problems = tson.validateSchema(schema);

        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList());
        assertTrue(problems.getFirst().message().contains("unresolved reference 'date'"), problems::toString);
        assertFalse(problems.getFirst().message().contains("temporal.tn"),
                "the message names the document now -- delete UPSTREAM.md's entry and flip this");
        // And the import is the whole fix.
        assertEquals(List.of(), tson.validateSchema(schema.replace("temporal-hint.tn", "temporal-hint-2.tn")
                .replace("!schema { shift", "!!import:\"https://tson.io/2027/41/m/temporal.tn\"\n!schema { shift")));
    }

    /**
     * <b>A schema importing nothing sees no kernel name, and is not told where {@code text} lives.</b> Valid, and
     * its namespace is its own entries alone, so {@code text} is unresolved with no word that {@code meta.tn}
     * declares it. Only the first unresolved field of the record is reported. Fails the day the message names the
     * document.
     */
    @Test
    void aSchemaImportingNothingSeesNoKernelName() {
        String nothing = """
                !!id:"https://example.com/2027/41/app/imports-nothing.tn"
                !schema { a => { b: text  c: integer } }""";
        Tson tson = Tson.of(ProcessorConfig.defaults());

        List<Diagnostic> problems = tson.validateSchema(nothing);

        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList());
        assertEquals("'a' field 'b' has an unresolved reference 'text'", problems.getFirst().message());
        assertFalse(problems.getFirst().message().contains("meta.tn"),
                "the message names the declaring document now -- update UPSTREAM.md's entry and flip this");
        // Its own entries resolve: importing nothing is valid.
        assertEquals(List.of(), tson.validateSchema("""
                !!id:"https://example.com/2027/41/app/imports-nothing-2.tn"
                !schema { a => { b: c }  c => { } }"""));
    }

    // ── fixed upstream, pinned here: a parametric record's bare name as a field type is refused ──────

    /**
     * <b>{@code x => { s: box }}, {@code box} a parametric record, is refused at the declaration</b> -- declared
     * locally or brought by an import. No parametric record is a type a position names ([TSON-SCHEMA] §5.10): the
     * refusal says how many type arguments the parametric record takes and names the remedy, {@code box<...>}, so the
     * slip is reported in the schema that made it rather than as every value at the field being refused.
     */
    @Test
    void aParametricRecordsBareNameAsAFieldTypeIsRefused() {
        String local = """
                !!id:"https://example.com/2027/41/app/bare-parametric.tn"
                !schema {
                  box => <T> { v: T }
                  x   => { s: box }
                }""";
        String library = """
                !!id:"https://example.com/2027/41/app/bare-parametric-lib.tn"
                !schema { box => <T> { v: T } }""";
        String importer = """
                !!id:"https://example.com/2027/41/app/bare-parametric-importer.tn"
                !!import:"https://example.com/2027/41/app/bare-parametric-lib.tn"
                !schema { x => { s: box } }""";
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(
                Map.of("https://example.com/2027/41/app/bare-parametric-lib.tn", library)))));

        for (String schema : List.of(local, importer)) {
            List<Diagnostic> problems = tson.validateSchema(schema);
            assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList(),
                    () -> "" + problems);
            String message = problems.getFirst().message();
            assertTrue(message.contains("'box' is a parametric record taking 1 type argument")
                    && message.contains("no position names a parametric record bare -- write 'box<...>'"), message);
        }
    }

    // ── open: Tson.validate on a schema document blames Class 1 ─────────────────────────────────────

    /**
     * <b>{@code Tson.validate} handed a {@code !schema}-rooted document reports a Class 1 limitation</b>, from a
     * schema-aware {@code Tson}. Refusing is right, since {@code validate} reads data; the message names the wrong
     * cause, and the validator demo shows it to whoever pasted a schema into the data box. Fails the day it names
     * {@code validateSchema}.
     */
    @Test
    void validateOnASchemaDocumentBlamesClassOne() {
        Tson tson = Tson.of(ProcessorConfig.defaults());

        List<Diagnostic> problems = tson.validate("""
                !!id:"https://example.com/2027/41/app/pasted-schema.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema { a => { b: text } }""");

        assertEquals(List.of(Diagnostic.Code.VALIDATION_ERROR), problems.stream().map(Diagnostic::code).toList());
        assertEquals("this is a TSON schema document (its root is tagged !schema); a Class 1 (data-format-only) "
                + "processor does not support schema documents", problems.getFirst().message());
        assertFalse(problems.getFirst().message().contains("validateSchema"),
                "the message points at validateSchema now -- delete UPSTREAM.md's entry and flip this");
    }

    // ── fixed upstream: an identity's host is a host value, in either label form ─────────────────────

    /**
     * <b>A non-ASCII host is one identity in either label form, and the allow-list takes it.</b> Canonical
     * identity reads an identity's host as a {@code host} value, so {@code bücher.example} and its A-label
     * spelling {@code xn--bcher-kva.example} are one identity, canonically the U-label; and {@link
     * HttpSchemaSource#builder()}'s {@code allowHost} accepts the U-label rather than refusing it as no host at
     * all. Pinned so a regression to two identities, or a refusal, fails here.
     */
    @Test
    void aNonAsciiHostIsOneIdentityInEitherLabelForm() {
        assertEquals(SchemaReference.parse("https://bücher.example/a.tn").identity(),
                SchemaReference.parse("https://xn--bcher-kva.example/a.tn").identity());
        assertEquals("bücher.example/a.tn", SchemaReference.parse("https://xn--bcher-kva.example/a.tn").identity());
        assertDoesNotThrow(() -> HttpSchemaSource.builder().allowHost("bücher.example").build().close());
    }

    // ── fixed upstream: an import crosses no level ──────────────────────────────────────────────────

    /**
     * <b>An import crosses no level</b>: a schema's namespace is its own entries and its import closure's, whatever
     * either declares: one namespace per schema ([TSON-SCHEMA] §2.2.3, §3.4). An import is held to no level, in either
     * direction, and each direction is pinned so a rule holding it to one fails here:
     *
     * <ul>
     *   <li>a layer declaring a namespace type imports an ordinary library and uses its atom in a record the
     *       namespace holds -- how {@code rest.tn} takes {@code http.tn}'s {@code media_type};</li>
     *   <li>an ordinary schema imports a library applying {@code numeric.tn}'s integer constructor and uses the
     *       type it builds.</li>
     * </ul>
     *
     * A kernel or a standard library's name reaches a schema only by import, so each schema imports the documents
     * whose names it writes and nothing else: the first library and the layer import {@code meta.tn} for its kernel
     * names, the second library {@code numeric.tn}, and the application only the library it names.
     */
    @Test
    void anImportCrossesNoLevel() {
        String library = """
                !!id:"https://example.com/2027/41/app/levels-lib.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema { stock_code => !unicode.text_type { pattern: "[A-Z]{3}" } }""";
        String layer = """
                !!id:"https://example.com/2027/41/app/levels-layer.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !!import:"https://example.com/2027/41/app/levels-lib.tn"
                !schema {
                  item  => { code: stock_code }
                  items => !meta.namespace { key_type: meta.identifier  value_type: item }
                }""";
        Tson layerOverLibrary = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(
                SchemaSource.ofMap(Map.of("https://example.com/2027/41/app/levels-lib.tn", library)))));
        assertEquals(List.of(), layerOverLibrary.validateSchema(layer));

        String kernelLibrary = """
                !!id:"https://example.com/2027/41/app/levels-kernel-lib.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema { status_code => !numeric.integer_type { min: 100  max: 599 } }""";
        String application = """
                !!id:"https://example.com/2027/41/app/levels-app.tn"
                !!import:"https://example.com/2027/41/app/levels-kernel-lib.tn"
                !schema { reply => { status: status_code } }""";
        Tson schemaOverLibrary = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(
                SchemaSource.ofMap(Map.of("https://example.com/2027/41/app/levels-kernel-lib.tn", kernelLibrary)))));
        assertEquals(List.of(), schemaOverLibrary.validateSchema(application));
    }

    // ── decided upstream: a stated schema overrides the document's own ──────────────────────────────

    /**
     * <b>{@code readAs} against a stated schema overrides the {@code !!import}s the document names itself</b> --
     * even one naming a different schema, which is read as the stated one with no diagnostic. Not a gap: upstream's
     * decision, stated on {@code TsonObjectReader.readAs(TsonDocumentPeek, …)} -- "any {@code !!import} the
     * document declares is overridden … a caller holding both … compares {@code peek.header()} against its own".
     *
     * <p>So the comparison is this project's to make, and {@code TsonHttpCodec} makes it: its out-of-band reads
     * peek a TSON body and answer imports that are not the stated set 400, the posture [TSON-JSON] §3.5 takes for
     * the header. Pinned because the codec's check exists only because the reader does not refuse -- if upstream ever
     * starts refusing, this fails and the codec's own check becomes a second copy of the rule.
     */
    @Test
    void aStatedSchemaSilentlyOverridesTheDocumentsOwn() {
        String id = "https://s.example.com/2027/41/j-1.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/j-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                    note => { title: text }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, schema))))
                .withDataBindContext(TsonBindings.of(Map.of("note", Note.class))));
        tson.resolve(schema);
        String elsewhere = """
                !!import:"https://s.example.com/2027/41/other-1.tn"
                !note { title: t }""";

        assertEquals(new Note("t"), tson.objectReader().withSchema(id).readAs(elsewhere, "note", Note.class),
                "the object reader read a document naming other-1.tn as j-1.tn, and said nothing");
        assertEquals("t", tson.treeReader().withSchema(id).readAs(elsewhere, "note")
                .get("title").asString().orElseThrow(), "and so did the tree reader");
    }

    /** Bound by {@link #aStatedSchemaSilentlyOverridesTheDocumentsOwn}. */
    public record Note(String title) {
    }

    // ── open: a component narrower than its field's value space binds, and fails at the read ─────────────

    /**
     * <b>A component narrower than its field's value space is a bind mismatch at startup, never a read-time
     * error</b> -- the contract wanted, and the one {@code TsonHttpCodec.prepareToRead} exists for. Today strict
     * binding accepts an {@code int} component against an {@code int64} field: the bind registry prepares the
     * schema, a value in {@code int} range reads, and a valid document stating one past it fails at the read with
     * a bare {@link ArithmeticException}, no {@code ReadException} and no {@link Diagnostic.Code} to classify, so
     * a server answers a document with nothing wrong with it with a 500. This project's exposure is upstream's {@code
     * io.ltr8.tson.policy.schema.Limits}, whose components are all {@code long} for this reason. Fails the day
     * preparing the schema refuses the component.
     */
    @Test
    void aComponentNarrowerThanItsFieldBindsAndFailsAtTheRead() {
        String id = "https://s.example.com/2027/41/narrow-1.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/narrow-1.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema {
                    x => { n: int64 }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, schema))))
                .withDataBindContext(TsonBindings.of(Map.of("x", Narrow.class))));
        tson.resolve(schema);

        assertDoesNotThrow(() -> tson.bindRegistry().get(id),
                "preparing the schema refuses the int component now -- delete UPSTREAM.md's entry and flip this");
        assertEquals(new Narrow(7), tson.objectReader().withSchema(id).readAs("{ n: 7 }", "x", Narrow.class));

        String past = "{ n: 3000000000 }";
        assertEquals(List.of(), tson.validate("!!import:\"" + id + "\"\n!x " + past), "the document is valid");
        ArithmeticException thrown = assertThrows(ArithmeticException.class,
                () -> tson.objectReader().withSchema(id).readAs(past, "x", Narrow.class));
        assertEquals("BigInteger out of int range", thrown.getMessage());
    }

    /** Bound by {@link #aComponentNarrowerThanItsFieldBindsAndFailsAtTheRead}: an {@code int} for an {@code int64}. */
    public record Narrow(int n) {
    }

    // ── fixed upstream: bind mode continues a peek against a stated type ──────────────────────────────

    /**
     * <b>The object reader continues a peek against a stated type</b> -- {@code readAs(TsonDocumentPeek, String,
     * Class)}, the counterpart of the tree reader's {@code readAs(peek, typeName)}. It is what lets a body whose
     * schema arrives in a {@code TSON-Schema} header be peeked, checked against its own {@code !!import}, and bound
     * in one pass, which {@code TsonHttpCodec.readObjectAs} and {@code TsonSchemaVersions.Routed.readObjectAs}
     * both rely on. Over a stream that cannot be rewound, so a peek that consumed the body would fail here.
     */
    @Test
    void theObjectReaderContinuesAPeekAgainstAStatedType() {
        String id = "https://s.example.com/2027/41/j-1.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/j-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                    note => { title: text }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, schema))))
                .withDataBindContext(TsonBindings.of(Map.of("note", Note.class))));
        tson.resolve(schema);
        java.io.InputStream unmarkable = new java.io.FilterInputStream(new java.io.ByteArrayInputStream(
                "{ title: t }".getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            @Override
            public boolean markSupported() {
                return false;
            }

            @Override
            public synchronized void reset() throws java.io.IOException {
                throw new java.io.IOException("this stream cannot be rewound");
            }
        };

        var peek = tson.begin(unmarkable);
        assertEquals(java.util.List.of(), peek.header().imports(), "the header imports no schema");
        assertEquals(new Note("t"), tson.objectReader().withSchema(id).readAs(peek, "note", Note.class));
    }

    // ── a dependent field: the sender chooses the type a value is read against ─────────────────────────

    private static final String NOTES_ID = "https://s.example.com/2027/41/notes-1.tn";

    /** A free sibling over the whole closure, beside a record no class binds. */
    private static final String NOTES = """
            !!id:"https://s.example.com/2027/41/notes-1.tn"
            !!import:"https://tson.io/2027/41/m/meta.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema {
                point      => { x: int32  y: int32 }
                secret     => { s: text }
                typed_note => { note_id: text  kind: meta.type_ref  payload: kind! }
            }""";

    /** The bind target for {@code typed_note}: a dependent field binds to {@code Object}, what the named type reads to. */
    public record TypedNote(String note_id, TypeRef kind, Object payload) {
    }

    /** The bind target for {@code point}. */
    public record Point(int x, int y) {
    }

    private static Tson notes(io.ltr8.bind.DataBindContext context) {
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(NOTES_ID, NOTES))))
                .withDataBindContext(context));
        tson.resolve(NOTES);
        return tson;
    }

    /**
     * <b>A dependent field lets the sender choose a type nothing binds, and the read throws {@code
     * MissingBindingException}</b>, which {@link TsonHttpException#from} answers 500: a server-fault status a client
     * produces at will by naming a type of the closure the application never mapped ([TSON-SCHEMA] §5.2 says nothing
     * of a sender choosing the type). {@code TsonServiceDescription} closes it at startup ({@code ChosenTypes}); this pins
     * the raw read, so a library that refuses the choice as the sender's fault flips it.
     */
    @Test
    void aDependentFieldsSiblingNamingATypeNothingBindsIsAMissingBinding() {
        Tson tson = notes(TsonBindings.of(Map.of("typed_note", TypedNote.class, "point", Point.class)));
        String header = "!!import:\"" + NOTES_ID + "\"\n";
        TypedNote point = tson.objectReader().read(header
                + "!typed_note { note_id: n  kind: point  payload: { x: 1  y: 2 } }", TypedNote.class);
        assertEquals(new Point(1, 2), point.payload());

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> tson.objectReader().read(header
                + "!typed_note { note_id: n  kind: secret  payload: { s: x } }", TypedNote.class));
        assertInstanceOf(io.ltr8.tson.base.MissingBindingException.class, thrown,
                "the chosen type is refused as the sender's now -- flip this and revisit ChosenTypes");
        assertTrue(thrown.getMessage().startsWith("no bound Java class for 'secret': nothing in this bind context"
                + " resolves that schema type name"), thrown.getMessage());
        assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, TsonHttpException.from(thrown).status());
    }

    /**
     * <b>Over the JSON encoding a free sibling is written before its dependent field</b> ([TSON-JSON] §6.1.6), so
     * member order decides validity where RFC 8259 §4 calls an object an unordered collection: a client that sorts
     * its keys writes {@code payload} before {@code kind} and is refused, {@code VALIDATION_ERROR} at {@code
     * /payload}, a 400. The status is the spec's rule, kept; this pins it so a change of rule is seen.
     */
    @Test
    void aJsonBodyWritingADependentFieldBeforeItsSiblingIsRefused() {
        TsonHttpCodec json = new TsonHttpCodec(notes(TsonBindings.of(
                Map.of("typed_note", TypedNote.class, "point", Point.class)))).acceptingJson();
        java.util.function.Function<String, java.io.InputStream> body =
                text -> new java.io.ByteArrayInputStream(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(new Point(1, 2), json.readObjectAs(body.apply(
                "{\"note_id\":\"n\",\"kind\":\"point\",\"payload\":{\"x\":1,\"y\":2}}"),
                "application/json", NOTES_ID, "typed_note", TypedNote.class).payload());

        TsonHttpException sorted = assertThrows(TsonHttpException.class, () -> json.readObjectAs(body.apply(
                "{\"note_id\":\"n\",\"payload\":{\"x\":1,\"y\":2},\"kind\":\"point\"}"),
                "application/json", NOTES_ID, "typed_note", TypedNote.class));
        assertEquals(TsonHttpException.BAD_REQUEST, sorted.status());
        TsonProblemDiagnostic only = sorted.problem().errors().getFirst();
        assertEquals(1, sorted.problem().errors().size(), () -> "" + sorted.problem().errors());
        assertEquals(Diagnostic.Code.VALIDATION_ERROR, only.code());
        assertEquals(java.util.Optional.of("/payload"), only.path());
        assertTrue(only.message().startsWith("field 'payload' on 'typed_note' is written before 'kind', the sibling"
                + " whose value names its type -- a sibling that is neither pinned nor a discriminator is written"
                + " before the field that depends on it"), only.message());
    }

    /**
     * <b>A mapped class the context cannot analyse is refused when the schema is prepared</b>: a dependent field binds
     * to {@code Object}, which a context binds only where it registers {@code Object} as an atom. Without it, preparing
     * the schema in the bind registry throws a {@link BindMismatchException} naming the entry and the class, so the
     * mismatch is a startup failure rather than a 500 per request. The context binds names through {@link
     * DataNameBinder#ofMap}, which throws for a name it does not map, as a binder's contract asks. {@link
     * TsonBindings} registers the atom, so this project is not exposed either way.
     */
    @Test
    void aMappedClassThatCannotBeAnalysedIsRefusedWhenTheSchemaIsPrepared() {
        Map<String, Class<?>> map = Map.of("typed_note", TypedNote.class, "point", Point.class);
        Tson tson = notes(DataBindContext.builder().nameBinder(DataNameBinder.ofMap(map)).build());

        BindMismatchException refused = assertThrows(BindMismatchException.class,
                () -> tson.bindRegistry().get(NOTES_ID),
                "preparing the schema defers the class to each read again");
        assertTrue(refused.getMessage().contains("'typed_note' of s.example.com/2027/41/notes-1.tn binds "
                + TypedNote.class.getName() + ", which cannot be analysed: Unable to find a valid data conversion for "
                + "class: class java.lang.Object"), refused.getMessage());
    }

    // ── open: what a dependent field's sender may name, and whether a name binds, through casts and catches ──

    /**
     * <b>Whether a name is the kernel's vocabulary is answered only by catching a {@link DataBindException} from
     * {@code SchemaModelNameBinder.INSTANCE.resolve(name)}</b>: the set it consults is private, and no public method
     * of {@code SchemaModelNameBinder} tests a name against it or hands it out. The catch answers a nearby question
     * instead: a name the vocabulary holds and binds to no class ({@code text}) is refused with the same exception
     * class as a name it does not hold ({@code order}), told apart only by the message, so the catch reads it as no
     * vocabulary. {@code ChosenTypes} carries the catch as {@code isKernelVocabulary}.
     * {@code UPSTREAM.md}'s entry "What a dependent field's sender may name, and whether a name binds, are reached
     * through casts and catches". Fails the day {@code SchemaModelNameBinder} answers membership by value.
     */
    @Test
    void whetherANameIsTheKernelsVocabularyIsAnsweredOnlyByACatch() {
        assertTrue(Arrays.stream(SchemaModelNameBinder.class.getMethods()).noneMatch(UpstreamGapsTest::testsMembership),
                "SchemaModelNameBinder answers vocabulary membership now -- ask it in place of the catch, delete "
                        + "ChosenTypes.isKernelVocabulary, update UPSTREAM.md's entry and flip this");

        assertEquals(RecordBody.class, assertDoesNotThrow(() -> SchemaModelNameBinder.INSTANCE.resolve("meta.record")));
        DataBindException held = assertThrows(DataBindException.class,
                () -> SchemaModelNameBinder.INSTANCE.resolve("text"));
        DataBindException notHeld = assertThrows(DataBindException.class,
                () -> SchemaModelNameBinder.INSTANCE.resolve("order"));
        assertEquals(notHeld.getClass(), held.getClass(),
                "a vocabulary name binding no class is refused apart from a name outside it now -- update UPSTREAM.md");
        assertTrue(notHeld.getMessage().contains("is declared by neither the kernel"), notHeld.getMessage());
        assertFalse(held.getMessage().contains("is declared by neither the kernel"),
                "'text' is outside the vocabulary now: " + held.getMessage());
    }

    /**
     * A public method that tests a name against a set or hands the set out: a {@code String} to {@code boolean}, or a
     * collection or predicate taken with no argument. A method of any other shape is not this.
     */
    private static boolean testsMembership(Method method) {
        Class<?>[] parameters = method.getParameterTypes();
        Class<?> returned = method.getReturnType();
        return parameters.length == 1 && parameters[0] == String.class && returned == boolean.class
                || parameters.length == 0 && (Collection.class.isAssignableFrom(returned)
                        || java.util.function.Predicate.class.isAssignableFrom(returned));
    }

    /** Mapped to {@code hidden} below; package-private, so binding cannot analyse it. */
    record Unanalysable(int x) {
    }

    /**
     * <b>Whether a type binds is answered only by an exception</b>: {@code DataBindContext.getDescriptor(namespace,
     * name)} returns the descriptor or throws, and no public method of {@code DataBindContext} taking a name answers
     * with anything but a descriptor, so the descriptor or the reason never arrives as a value. The two failures
     * arrive as two exception types: a name no class is mapped to is an {@link UnboundNameException}, and a mapped
     * class that cannot be analysed a plain {@link DataBindException} naming the class. {@code ChosenTypes} catches
     * both, and asks {@code nameBinder().resolve} the same way first to name the reason. {@code UPSTREAM.md}'s entry
     * "What a dependent field's sender may name, and whether a name binds, are reached through casts and catches".
     * Fails the day a query by name answers by value.
     */
    @Test
    void whetherATypeBindsIsAnsweredOnlyByAnException() {
        assertTrue(Arrays.stream(DataBindContext.class.getMethods()).noneMatch(UpstreamGapsTest::asksByNameForAValue),
                "DataBindContext answers whether a name binds by value now -- ask it in place of the catches in "
                        + "ChosenTypes.binds and ChosenTypes.whyNot, delete them, update UPSTREAM.md's entry and flip this");

        DataBindContext context = TsonBindings.of(Map.of("point", Point.class, "hidden", Unanalysable.class));
        assertDoesNotThrow(() -> context.getDescriptor(NOTES_ID, "point"));
        DataBindException unmapped = assertThrows(DataBindException.class,
                () -> context.getDescriptor(NOTES_ID, "secret"));
        assertInstanceOf(UnboundNameException.class, unmapped,
                "an unmapped name arrives as a plain DataBindException now -- update UPSTREAM.md's entry");
        DataBindException unanalysable = assertThrows(DataBindException.class,
                () -> context.getDescriptor(NOTES_ID, "hidden"));
        assertFalse(unanalysable instanceof UnboundNameException,
                "an unanalysable class arrives as an unbound name now -- update UPSTREAM.md's entry");
        assertTrue(unanalysable.getMessage().contains("'hidden' binds " + Unanalysable.class.getName()
                + ", which cannot be analysed"), unanalysable.getMessage());
    }

    /** A public method taking a name, alone or with its namespace, and answering anything but a descriptor. */
    private static boolean asksByNameForAValue(Method method) {
        Class<?>[] parameters = method.getParameterTypes();
        return parameters.length >= 1 && parameters.length <= 2
                && Arrays.stream(parameters).allMatch(String.class::equals)
                && method.getReturnType() != DataClass.class;
    }

    private static final String CHOSEN_ID = "https://s.example.com/2027/41/chosen-1.tn";

    /** A dependent field whose sibling reaches {@code meta.type_ref} through an alias of it. */
    private static final String CHOSEN = """
            !!id:"https://s.example.com/2027/41/chosen-1.tn"
            !!import:"https://tson.io/2027/41/m/meta.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema {
                point      => { x: int32  y: int32 }
                kind_alias => meta.type_ref
                aliased    => { kind: kind_alias  payload: kind! }
            }""";

    /**
     * <b>No accessor answers the types a dependent field admits</b>, the set a sibling is judged against. {@code
     * ChosenTypes} assembles it: the sibling's type looked up as an entry of the linked schema, its {@link Alias}
     * hops followed, the body cast to {@link RefBody} and {@code memberNames()} read, with a pin and a discriminator
     * worked out again from {@code FieldRole.FIXED} and {@code chain().subtypes()}. Here {@code aliased}'s sibling
     * {@code kind_alias} reaches {@code meta.type_ref} in one hop, whose members hold {@code point} and the kernel's
     * {@code meta.record}, and nothing on {@code TsonCompiledSchema}, {@code TsonSchema}, {@code RecordBody} or
     * {@code RecordField} answers it. {@code UPSTREAM.md}'s entry "What a dependent field's sender may name, and
     * whether a name binds, are reached through casts and catches". Fails the day one does, or the walk stops reaching
     * a reference.
     */
    @Test
    void noAccessorAnswersTheTypesADependentFieldAdmits() {
        for (Class<?> holder : List.of(TsonCompiledSchema.class, TsonSchema.class, RecordBody.class,
                RecordField.class)) {
            assertTrue(Arrays.stream(holder.getMethods()).noneMatch(UpstreamGapsTest::answersAdmittedTypes),
                    holder.getSimpleName() + " answers the types a dependent field admits now -- ask it in "
                            + "ChosenTypes.offered in place of the alias walk and the RefBody cast, update UPSTREAM.md's "
                            + "entry and flip this");
        }

        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(CHOSEN_ID, CHOSEN)))));
        tson.resolve(CHOSEN);
        TsonSchema linked = tson.loader().resolveLinked(CHOSEN_ID);
        RecordField kind = ((RecordBody) linked.entries().get("aliased")).fields().get("kind");
        assertEquals(Optional.of("kind"), ((RecordBody) linked.entries().get("aliased")).fields()
                .get("payload").sibling());
        Top type = linked.entries().get(assertInstanceOf(TypeRef.class, kind.type()).name());
        int hops = 0;
        while (type instanceof Alias(TypeRef target)) {
            type = linked.entries().get(target.name());
            hops++;
        }
        assertEquals(1, hops);
        List<String> members = assertInstanceOf(RefBody.class, type,
                "the sibling's type no longer reaches a RefBody -- revisit ChosenTypes.offered").memberNames();
        assertTrue(members.contains("point") && members.contains("meta.record"), () -> "" + members);
    }

    /**
     * A public method answering a set of types for a dependent field: one whose name says so, or one taking a
     * record's and a field's names (or the field itself) and answering a collection. {@code
     * TsonSchema.bindingCandidates} is not one: it answers the entries a binder is asked for one type name, which
     * no field's sibling enters.
     */
    private static boolean answersAdmittedTypes(Method method) {
        if (method.getDeclaringClass() == TsonSchema.class && method.getName().equals("bindingCandidates")) {
            return false;
        }
        String name = method.getName().toLowerCase(java.util.Locale.ROOT);
        if (name.contains("admit") || name.contains("chosen") || name.contains("candidate")
                || name.contains("dependent")) {
            return true;
        }
        Class<?>[] parameters = method.getParameterTypes();
        return parameters.length >= 1 && Collection.class.isAssignableFrom(method.getReturnType())
                && Arrays.stream(parameters).allMatch(type -> type == String.class || type == RecordField.class
                        || type == RecordBody.class || type == io.ltr8.tson.schema.meta.TypeExpr.class);
    }

    // ── open: the compiler's agreement verdict at a typed position is not a public question ─────────────────

    private static final String LANDING_ID = "https://schemas.example.com/2027/41/app/landing-1.tn";
    private static final String WARE_ID = "https://schemas.example.com/2027/41/app/ware-1.tn";

    /** The foreign schema an extern of {@link #LANDING} names. */
    private static final String WARE = """
            !!id:"https://schemas.example.com/2027/41/app/ware-1.tn"
            !!import:"https://tson.io/2027/41/m/meta.tn"
            !schema {
                ware => { sku: text }
            }""";

    /** A record reached by a plain alias and by an alias of it, and a foreign record by an extern and an alias of it. */
    private static final String LANDING = """
            !!id:"https://schemas.example.com/2027/41/app/landing-1.tn"
            !!import:"https://tson.io/2027/41/m/meta.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema {
                item        => { sku: text  quantity: int32 }
                item_alias  => item
                item_alias2 => item_alias
                ware_v1     => !meta.extern { schema: "https://schemas.example.com/2027/41/app/ware-1.tn"  type: ware }
                ware_alias  => ware_v1
            }""";

    /**
     * One way a document names a type: the name it writes as the tag, the entry a bind-mode read asks the binder for
     * ({@code identity} and {@code entry}), the class bound there, the body written and the value read.
     */
    private record WrittenName(String written, String identity, String entry, Class<?> bound, String body,
                               Object read) {
    }

    /** A plain alias of a record, an alias of an alias, an extern of a foreign record, and an alias of an extern. */
    private static final List<WrittenName> WRITTEN_NAMES = List.of(
            new WrittenName("item_alias", LANDING_ID, "item", LandedItem.class, "{ sku: A  quantity: 2 }",
                    new LandedItem("A", 2)),
            new WrittenName("item_alias2", LANDING_ID, "item", LandedItem.class, "{ sku: A  quantity: 2 }",
                    new LandedItem("A", 2)),
            new WrittenName("ware_v1", WARE_ID, "ware", LandedWare.class, "{ sku: B }", new LandedWare("B")),
            new WrittenName("ware_alias", WARE_ID, "ware", LandedWare.class, "{ sku: B }", new LandedWare("B")));

    /** {@link #LANDING} resolved under {@code bindings}, keyed per schema so the binder is held to the identity too. */
    private static Tson landing(String identity, String name, Class<?> bound) {
        Map<String, Map<String, Class<?>>> bindings = new LinkedHashMap<>();
        bindings.put(LANDING_ID, Map.of());
        bindings.put(WARE_ID, Map.of());
        bindings.put(identity, Map.of(name, bound));
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(LANDING_ID, LANDING, WARE_ID, WARE))))
                .withDataBindContext(TsonBindings.bySchema(bindings)));
        tson.resolve(LANDING);
        return tson;
    }

    /** A bind-mode read of {@code shape}'s body tagged with the name it writes, into {@code Object}. */
    private static Object readTagged(Tson tson, WrittenName shape) {
        return tson.objectReader().read("!!import:\"" + LANDING_ID + "\"\n!" + shape.written() + " " + shape.body(),
                Object.class);
    }

    /**
     * <b>What {@code Landed} rebuilds agrees with what a bind-mode read does</b>: a read of a document tagged with a
     * plain alias, an alias of an alias, an extern or an alias of an extern asks the binder for the entry the name
     * reaches, by the canonical identity of the schema declaring it and its name there -- the terminal of the alias
     * hops, or the foreign entry the extern lands on -- and {@code Landed.of(scope, written).pastAliases()} names that
     * same entry, and {@code boundClass} gives the class bound there. With only that entry bound, each read delivers
     * its class. {@code Landed}, {@code TsonServiceProtocol} and {@code ChosenTypes} rebuild the relationship from the
     * alias walk, the extern landing, {@code declaringIdentity} and the name binder, where the library answers it
     * through {@code TsonCompiledSchema.binding} ({@link #aPublicCallAnswersTheEntryAndClassABindReadUsesForAType}).
     * {@code UPSTREAM.md}'s entry "The compiler's agreement verdict at a typed position is not a public question".
     * Fails the day a read asks another entry; then {@code Landed} follows it.
     */
    @Test
    void aBindReadAsksTheBinderForTheEntryAnAliasOrAnExternReaches() {
        for (WrittenName shape : WRITTEN_NAMES) {
            Tson tson = landing(shape.identity(), shape.entry(), shape.bound());

            assertEquals(shape.read(), readTagged(tson, shape), () -> "'" + shape.written() + "' read as another "
                    + "entry now -- move Landed.pastAliases to the entry the read asks");

            Landed landed = Landed.of(tson.loader().resolveLinked(LANDING_ID), shape.written()).pastAliases();
            assertEquals(SchemaReference.parse(shape.identity()).identity(), landed.identity(), shape.written());
            assertEquals(shape.entry(), landed.name(), shape.written());
            assertEquals(Optional.of(shape.bound()), landed.boundClass(tson.dataBindContext()), shape.written());
        }
    }

    /**
     * And the converse the rule implies: a class bound by the name a document writes, an alias's or an extern's own,
     * binds nothing a read of it asks, so each read is a {@code MissingBindingException} naming the entry reached, and
     * {@code Landed}'s entry finds no class either. {@code UPSTREAM.md}'s entry "The compiler's agreement verdict at a
     * typed position is not a public question". Fails the day a read asks the written name; then {@code Landed}
     * follows it.
     */
    @Test
    void aBindReadDoesNotAskTheBinderForTheNameAnAliasOrAnExternWrites() {
        for (WrittenName shape : WRITTEN_NAMES) {
            Tson tson = landing(LANDING_ID, shape.written(), shape.bound());

            RuntimeException thrown = assertThrows(RuntimeException.class, () -> readTagged(tson, shape),
                    () -> "'" + shape.written() + "' binds by its own name now -- move Landed.pastAliases to it");
            assertInstanceOf(io.ltr8.tson.base.MissingBindingException.class, thrown, shape.written());
            assertTrue(thrown.getMessage().startsWith("no bound Java class for '" + shape.entry() + "'"),
                    thrown.getMessage());

            Landed landed = Landed.of(tson.loader().resolveLinked(LANDING_ID), shape.written()).pastAliases();
            assertEquals(Optional.empty(), landed.boundClass(tson.dataBindContext()), shape.written());
        }
    }

    /**
     * <b>{@link TsonCompiledSchema#binding(String)} answers the entry and the class a bind-mode read uses for a
     * type</b>, from the bindings its readers were built from: for a plain alias, an alias of an alias, an extern and
     * an alias of an extern, the entry the written name reaches, by the canonical identity of the schema declaring it,
     * and the class bound there, the same entry and class {@code Landed.of(scope, written).pastAliases()} rebuilds from
     * the alias walk, the extern landing and the name binder. {@code Landed} and {@code ChosenTypes} still rebuild the
     * answer, which this call now gives.
     */
    @Test
    void aPublicCallAnswersTheEntryAndClassABindReadUsesForAType() {
        assertTrue(Arrays.stream(TsonCompiledSchema.class.getMethods())
                        .anyMatch(UpstreamGapsTest::answersTheBoundEntryOrClass),
                "TsonCompiledSchema no longer answers the class a bind-mode read uses for a type");

        for (WrittenName shape : WRITTEN_NAMES) {
            Tson tson = landing(shape.identity(), shape.entry(), shape.bound());
            var binding = tson.bindRegistry().get(LANDING_ID).binding(shape.written())
                    .orElseThrow(() -> new AssertionError("'" + shape.written() + "' answers no binding"));
            assertEquals(SchemaReference.parse(shape.identity()).identity(), binding.key().declaringSchema(),
                    shape.written());
            assertEquals(shape.entry(), binding.key().name(), shape.written());
            assertEquals(shape.bound(), binding.dataClass().typeClass(), shape.written());

            Landed landed = Landed.of(tson.loader().resolveLinked(LANDING_ID), shape.written()).pastAliases();
            assertEquals(landed.identity(), binding.key().declaringSchema(), shape.written());
            assertEquals(landed.name(), binding.key().name(), shape.written());
            assertEquals(landed.boundClass(tson.dataBindContext()), Optional.of(binding.dataClass().typeClass()),
                    shape.written());
        }
    }

    /**
     * A public method answering the class bound to a name, or the entry an alias reaches: one taking an argument and
     * answering a {@link Class} or a {@link DataClass}, alone or in an {@code Optional}, or one whose name says it
     * walks an alias or names a binding.
     */
    private static boolean answersTheBoundEntryOrClass(Method method) {
        String name = method.getName().toLowerCase(java.util.Locale.ROOT);
        if (name.contains("terminal") || name.contains("alias") || name.contains("boundclass")
                || name.contains("binding") || name.contains("classfor")) {
            return true;
        }
        String returned = method.getGenericReturnType().getTypeName();
        return method.getParameterCount() >= 1
                && (returned.contains(Class.class.getName()) || returned.contains(DataClass.class.getName()));
    }

    /** Bound to {@link #LANDING}'s {@code item}, or by the name an alias of it writes. */
    public record LandedItem(String sku, int quantity) {
    }

    /** Bound to {@link #WARE}'s {@code ware}, or by the name an extern of it writes. */
    public record LandedWare(String sku) {
    }

    // ── open: a record field's type through an accessor that throws on a dependent field ────────────────

    /**
     * <b>{@code RecordField.typeExpr()} throws on a dependent field</b>, whose type is a dependent type: one fact of a
     * schema that loaded clean, answered through an accessor that turns it into an {@code IllegalStateException} for
     * a consumer that reads a schema it did not write. {@code type()} answers every field, a dependent one with a
     * {@link TypeInline} over a {@code DependentBody} spelled {@code kind!}; {@code ownType()} answers with an {@code
     * Optional}, empty on a dependent field; and {@code sibling()} names the field whose value types it, which is what
     * {@code TsonRequestPlacement} and {@code ChosenTypes} ask. The contract wanted is no accessor that throws on a valid
     * schema. Fails the day the call returns, or stops compiling when the accessor changes.
     */
    @Test
    void aDependentFieldsTypeExprThrowsWhereItsTypeIsADependentType() {
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(NOTES_ID, NOTES)))));
        tson.resolve(NOTES);
        RecordField payload = ((RecordBody) tson.schemaRegistry().get(NOTES_ID).orElseThrow().entries()
                .get("typed_note")).fields().get("payload");

        assertEquals(Optional.of("kind"), assertInstanceOf(TypeInline.class, payload.type()).dependentOn());
        assertEquals(Optional.of("kind"), payload.sibling());
        assertTrue(payload.ownType().isEmpty(), "ownType() answers a dependent field with nothing of its own");
        IllegalStateException thrown = assertThrows(IllegalStateException.class, payload::typeExpr,
                "typeExpr() answers a dependent field now -- update UPSTREAM.md's entry and flip this");
        assertTrue(thrown.getMessage().startsWith("a dependent field ('kind!') names no type of its own"),
                thrown.getMessage());
    }

    // ── fixed upstream, pinned here: a sibling typed by a reference written in place is refused as written ─

    /** A protocol layer of namespace values: exchanges, each naming its request type, keyed under a protocol. */
    private static final String EXCHANGES = meta("""
              exchange      => { request?: meta.type_ref }
              exchange_name => meta.identifier
              protocol      => !meta.namespace { key_type: exchange_name  value_type: exchange }""");

    /**
     * <b>A sibling typed by a reference written in place, {@code meta.ref<exchange>}, is refused as written.</b> The
     * refusal is right: a reference over values names no type, so no value of the sibling names a type to read the
     * dependent field against ([TSON-SCHEMA] §5.2). The message names the reference as the author wrote it, {@code
     * meta.ref<exchange>}, which is the spelling the author can find. {@code DependentEnvelopeProbe} measures the same
     * over the orders protocol.
     */
    @Test
    void aSiblingTypedByAnInlineValueReferenceIsRefusedAsWritten() {
        String doc = governed("  by_exchange => { exchange: meta.ref<exchange>  body: exchange! }");

        List<Diagnostic> problems = tson(EXCHANGES, doc).validateSchema(doc);

        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList(),
                () -> "" + problems);
        String message = problems.getFirst().message();
        assertTrue(message.startsWith("'by_exchange': field 'body' takes its type from 'exchange', which is typed"
                + " 'meta.ref<exchange>'"), message);
        assertTrue(message.contains("a sibling is typed by a reference whose values name types"), message);
    }

    // ── open: an exchange's name at a type_ref slot is refused listing the closure twice ────────────────

    /**
     * <b>An exchange's qualified name at a {@code meta.type_ref} slot is refused with every member of the closure
     * and no word of the fault</b>: {@code orders.place_order} resolves, to a value of {@code exchange}, and a value
     * names no type. The message lists every member of the closure, and {@code expected} repeats the list, so a
     * diagnostic printed whole carries it twice. The contract
     * wanted is the fault named ("names a value of 'exchange', not a type") and the list dropped or capped. Fails the
     * day the message says the name is a value's, or stops repeating the list in {@code expected}.
     */
    @Test
    void anExchangesNameAtATypeRefSlotIsRefusedWithTheClosureListedTwice() {
        String doc = governed("""
                  point   => { x: int32  y: int32 }
                  orders  => !protocol { place_order => { request: point } }
                  by_type => { request: meta.type_ref  body: request! }""", "https://tson.io/2027/41/m/numeric.tn");
        Tson tson = tson(EXCHANGES, doc);
        tson.resolve(doc);

        List<Diagnostic> problems = tson.validate("!!import:\"" + API_ID + "\"\n"
                + "!by_type { request: orders.place_order  body: { x: 1  y: 2 } }");

        assertEquals(List.of(Diagnostic.Code.ATOM_CONSTRAINT_VIOLATION), problems.stream().map(Diagnostic::code)
                .toList(), () -> "" + problems);
        Diagnostic refused = problems.getFirst();
        assertEquals(java.util.Optional.of("/request"), refused.path());
        String message = refused.message();
        String opening = "'meta.type_ref': \"orders.place_order\" is not a member of this kind -- expected the name of"
                + " a type whose value IS-A 'meta.type', one of [";
        assertTrue(message.startsWith(opening), message);
        String listed = message.substring(opening.length() - 1);
        assertEquals("one of (" + listed.substring(1, listed.length() - 1) + ")", refused.expected(),
                "expected no longer repeats the member list -- update UPSTREAM.md's entry");
        assertFalse(message.contains("names a value") || message.contains("not a type"),
                "the message names the fault now -- update UPSTREAM.md's entry and flip this");
    }

    // ── constraint: an omitted optional list reaches a bound constructor as null ───────────────────────────────

    /**
     * <b>An optional list a document omits reaches a bound record's {@code List} component as {@code null}</b>: the
     * binder does not normalise it, and the convention upstream follows is that the record does, in its compact
     * constructor. {@code TsonProblem} relies on it for {@code problem.details}'s optional {@code errors}, which a
     * business error omits, as {@code TsonDeployment} and the records bound to {@code service.tn} and {@code rest.tn}
     * do for theirs. Fails the day the binder delivers an empty list, or refuses a {@code List} component for an
     * optional field.
     */
    @Test
    void anOmittedOptionalListReachesTheConstructorAsNull() {
        String id = "https://s.example.com/2027/41/optional-list-1.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/optional-list-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                    tagged => { name: text  tags?: [text] }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, schema))))
                .withDataBindContext(TsonBindings.of(Map.of("tagged", Tagged.class))));
        tson.resolve(schema);
        assertEquals(new Tagged("a", null), tson.objectReader().withSchema(id).readAs("{ name: a }", "tagged",
                Tagged.class), "an omitted list arrives as something other than null now -- update the records' guards");
        assertEquals(new Tagged("a", List.of()), tson.objectReader().withSchema(id).readAs("{ name: a  tags: [] }",
                "tagged", Tagged.class));
    }

    /** Bound by {@link #anOmittedOptionalListReachesTheConstructorAsNull}, its list left unguarded. */
    public record Tagged(String name, List<String> tags) {
    }

    // ── fixed upstream: the atom family a bind-mode read uses for an entry is one public call ──────────────────

    /**
     * <b>{@code AtomParsers.forEntry} answers for an entry as a bind-mode read does</b>, the kernel's {@code boolean}
     * included: on its body, the enum {@code [true false]}, it hands back the vocabulary's own boolean parser, which
     * produces a Java {@code boolean}, where {@code AtomParsers.forRead} on the same body hands back the enum's parser,
     * which produces the member's text. The compiler's {@code AtomTypeReader} reads through the same call, so {@code
     * TsonServiceProtocol}'s atom check asks it rather than copying the rule, and an exchange answering {@code
     * boolean} agrees with a method returning one.
     */
    @Test
    void thePublicAtomRouteProducesTheBooleanABindModeReadDelivers() {
        String id = "https://s.example.com/2027/41/boolean-field-1.tn";
        String schema = """
                !!id:"https://s.example.com/2027/41/boolean-field-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                    flagged => { on: boolean }
                }""";
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, schema))))
                .withDataBindContext(TsonBindings.of(Map.of("flagged", Flagged.class))));
        tson.resolve(schema);
        TsonSchema linked = tson.loader().resolveLinked(id);
        Top body = linked.entries().get("boolean");
        assertInstanceOf(io.ltr8.tson.schema.meta.EnumBody.class, body, "the kernel's boolean is an enum");

        io.ltr8.tson.schema.atom.AtomVocabulary atoms = linked.registry().atoms();
        assertTrue(io.ltr8.tson.schema.atom.AtomParsers.forEntry(atoms, "boolean", body, linked.enumForm("boolean"))
                .orElseThrow().boundTo(boolean.class).isPresent(), "the public route for an entry no longer produces "
                + "a boolean -- TsonServiceProtocol.agreeAtom refuses an exchange answering boolean again");
        assertTrue(io.ltr8.tson.schema.atom.AtomParsers.forRead(atoms, body, linked.enumForm("boolean")).orElseThrow()
                .boundTo(boolean.class).isEmpty(), "the body alone reads as the enum it is declared");
        assertEquals(new Flagged(true), tson.objectReader().withSchema(id).readAs("{ on: true }", "flagged",
                Flagged.class), "a bind-mode read delivers the boolean the public route produces");
    }

    /** Bound by {@link #thePublicAtomRouteProducesTheBooleanABindModeReadDelivers}. */
    public record Flagged(boolean on) {
    }

    // ── fixed upstream: a union read from a sealed hierarchy with final leaves is reported sealed ────────────────

    /**
     * <b>Bind builds the union of a sealed hierarchy whose leaves are all final with {@code isSealed()} true</b>, so
     * the flag tells such a union closed: {@code addMemberType} refuses a class outside the hierarchy, and {@code
     * isMemberType} admits none. {@code TsonServiceProtocol}'s {@code closed()} still judges closure from the Java
     * class, sealed with every member final, which this flag now answers alone.
     */
    @Test
    void aUnionReadFromASealedHierarchyWithFinalLeavesIsReportedSealed() throws DataBindException {
        DataClassUnion union = assertInstanceOf(DataClassUnion.class,
                TsonBindings.of(Map.of()).getDescriptor(SealedShape.class));
        assertEquals(Set.of(SealedSquare.class, SealedCircle.class), Set.of(union.memberTypes()));
        assertTrue(union.isSealed(), "bind no longer reports an all-final sealed hierarchy sealed");
        assertFalse(union.isMemberType(String.class), "nothing outside the hierarchy is admitted");
        assertThrows(DataBindException.class, () -> union.addMemberType(String.class),
                "addMemberType admits a class outside an all-final sealed hierarchy again");
        assertEquals(Set.of(SealedSquare.class, SealedCircle.class), Set.of(union.memberTypes()));
    }

    /** A sealed hierarchy whose members are all final, as records are. */
    public sealed interface SealedShape permits SealedSquare, SealedCircle {
    }

    /** One final member. */
    public record SealedSquare(int side) implements SealedShape {
    }

    /** The other. */
    public record SealedCircle(int radius) implements SealedShape {
    }

    // ── open: a subtype nothing binds, at an abstract base's slot in a value entry, leaves the value a tree ──────

    /**
     * <b>A subtype nothing binds is refused at load wherever its value is read</b> -- the contract wanted, and what
     * an OPEN base does: a value entry holding {@code !two {}} at a {@code base}-typed slot, {@code base} bound to a
     * sealed interface and {@code two} bound to nothing, is refused as no member of the union the interface closes.
     * Mark the base {@code abstract} and the same schema loads clean, the entry's value held as a tree rather than
     * the bound {@code Holder}, so a reader looking for the bound class finds nothing to read. {@code
     * TsonServiceDescription} refuses a {@code rest.projection} entry whose value did not bind for that reason. Fails
     * the day the abstract case is refused as the open one is. {@code UPSTREAM.md}'s entry "A subtype nothing binds, at
     * an abstract base's slot in a value entry, leaves the value a tree" stages it.
     */
    @Test
    void aSubtypeNothingBindsAtAnAbstractBasesSlotLeavesAValueEntryATree() {
        String id = "https://s.example.com/2027/41/abstract-slot-1.tn";
        Map<String, Class<?>> bound = Map.of("base", SlotBase.class, "one", SlotOne.class, "holder", SlotHolder.class);
        java.util.function.Function<String, String> schema = mark -> """
                !!id:"https://s.example.com/2027/41/abstract-slot-1.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema {
                    base   => %s{ a?: int32 }
                    one    => base & {}
                    two    => base & {}
                    holder => { b: base }
                    h      => !holder { b: !two {} }
                }""".formatted(mark);

        String open = schema.apply("");
        List<Diagnostic> refused = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, open))))
                .withDataBindContext(TsonBindings.of(bound))).validateSchema(open);
        assertEquals(1, refused.size(), () -> "" + refused);
        assertEquals("'h': the body is no value of the type 'holder' -- at /b: 'two' is not a member of the union "
                + "'base' binds against [SlotOne]", refused.getFirst().message());

        String marked = schema.apply("abstract ");
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(id, marked))))
                .withDataBindContext(TsonBindings.of(bound)));
        assertEquals(List.of(), tson.validateSchema(marked),
                "the abstract base refuses the unbound subtype now -- delete UPSTREAM.md's entry and flip this");
        Object value = assertInstanceOf(ValueEntry.class,
                tson.schemaRegistry().get(id).orElseThrow().entries().get("h")).value();
        assertInstanceOf(io.ltr8.tson.tree.TsonValue.class, value, "held as a tree, not a SlotHolder");
    }

    // ── fixed upstream: the standard libraries after the kernel are one builder step ──────────────────────────

    /**
     * <b>{@code Tson.Builder.standard()} appends the standard libraries after the kernel</b>, so a {@code Tson} of this
     * project is {@code Tson.builder().standard()} and then its layers' libraries, with no list of its own. {@code
     * StandardLibraries.ALL} opens with {@link TsonKernel#LIBRARY}; a processor built over the step alone holds
     * every member's document, and a second copy of any of them, the kernel included, is refused as a second library
     * of one identity. It holds neither {@code policy.tn} nor the temporal library, which this project adds after the
     * step: were either standard, every {@code Tson} of this project would be refused at startup as holding a second
     * library of one identity. Fails when the step leaves out a member of {@code StandardLibraries.ALL}, or takes in
     * either of those two.
     */
    @Test
    void theStandardStepAppendsTheStandardLibrariesAfterTheKernel() {
        Tson standard = Tson.builder().standard().build();
        for (TsonLibrary library : StandardLibraries.ALL) {
            assertTrue(standard.schemaRegistry().getByCanonicalIdentity(SchemaReference.parse(library.id()).identity())
                    .isPresent(), () -> library.id() + " is not among what standard() appends");
            assertThrows(IllegalArgumentException.class, () -> Tson.builder().standard().library(library).build(),
                    () -> library.id() + " is not appended by standard() -- a second copy of it was admitted");
        }
        assertEquals(TsonKernel.LIBRARY, StandardLibraries.ALL.getFirst());
        for (String added : List.of(TsonPolicy.ID, TsonTemporal.ID)) {
            assertTrue(standard.schemaRegistry().getByCanonicalIdentity(SchemaReference.parse(added).identity())
                    .isEmpty(), () -> added + " is standard now -- adding it after standard() is a second copy");
        }
    }

    // ── open: a library's text is read for its declarations before its digest is checked ──────────────────────

    /**
     * <b>A library handed another document is refused for the names it binds, not for its digest.</b> {@code
     * Tson.Builder.build()} reads each library's text for its declarations ({@code SchemaModelNameBinder.over}) before
     * {@code TsonCompiledVocabularyRegistry.withLibraries} checks the text against the library's digest, so a library
     * whose text is not its document and which binds a class is reported as binding a name no entry of its document
     * declares -- a fault in its bindings, where the fault is its text. The same library binding nothing reaches the
     * digest check, which names the real fault. {@code UPSTREAM.md}'s entry "A library's text is read for its
     * declarations before its digest is checked". Fails the day the digest is checked first.
     */
    @Test
    void aLibraryHandedAnotherDocumentIsRefusedForItsBindingsNotItsDigest() {
        TsonLibrary misread = TsonLibrary.of(TsonServiceSchema.ID, TsonServiceSchema.SHA256, TsonProblemSchema::source)
                .binds(io.ltr8.tson.service.schema.Protocol.class).build();
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> Tson.builder().standard().library(TsonProblemSchema.LIBRARY).library(misread).build(),
                "the digest is checked first now -- delete UPSTREAM.md's entry and flip this");
        assertTrue(refused.getMessage().contains("which no entry of its document declares"), refused.getMessage());
        assertFalse(refused.getMessage().contains("digest"), refused.getMessage());

        TsonLibrary bindingNothing = TsonLibrary.of(TsonServiceSchema.ID, TsonServiceSchema.SHA256,
                TsonProblemSchema::source).build();
        IllegalStateException digest = assertThrows(IllegalStateException.class,
                () -> Tson.builder().standard().library(TsonProblemSchema.LIBRARY).library(bindingNothing).build());
        assertTrue(digest.getMessage().contains("has text hashing to"), digest.getMessage());
    }

    // ── open: a library's document is a class-path root resource, which the first entry holding it supplies ──────

    /**
     * <b>On the class path, a consumer's root resource of a standard library's name is that library's text.</b>
     * Upstream's libraries read their document through {@code anchor.getResourceAsStream("/http.tn")} and the like, a
     * resource outside every package. In a named module that finds the anchor's own module, but on the class path, where
     * this project's tests run, it asks the class loader, and the first class-path entry holding the name wins: here a
     * directory ahead of upstream's own output supplies {@code /http.tn}, and {@code TsonHttp.LIBRARY.text()} is that
     * directory's file, so no processor builds over the standard libraries. In the test's own loader the text is
     * upstream's, which hashes to its digest. {@code UPSTREAM.md}'s entry "A standard library's document is a
     * class-path root resource, so a consumer's resource can shadow it". Fails the day the library reads its own
     * document whatever precedes it on the class path.
     */
    @Test
    void aRootResourceAheadOnTheClassPathIsAStandardLibrarysText(@TempDir java.nio.file.Path ahead) throws Exception {
        String genuine = io.ltr8.tson.http.TsonHttp.LIBRARY.text();
        assertEquals(io.ltr8.tson.http.TsonHttp.SHA256,
                io.ltr8.tson.compiler.TsonContentHash.sha256(genuine.getBytes(StandardCharsets.UTF_8)));

        String shadow = "!!id:\"https://tson.io/2027/41/m/http.tn\"\n!!import:\"https://tson.io/2027/41/m/meta.tn\"\n"
                + "!schema { shadow => text }\n";
        java.nio.file.Files.writeString(ahead.resolve("http.tn"), shadow);
        List<java.net.URL> path = new java.util.ArrayList<>(List.of(ahead.toUri().toURL()));
        for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
            path.add(java.nio.file.Path.of(entry).toUri().toURL());
        }
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(path.toArray(java.net.URL[]::new),
                ClassLoader.getPlatformClassLoader())) {
            Object library = Class.forName("io.ltr8.tson.http.TsonHttp", true, loader).getField("LIBRARY").get(null);
            assertEquals(shadow, library.getClass().getMethod("text").invoke(library),
                    "the library reads its own document whatever precedes it -- delete UPSTREAM.md's entry and flip this");
            Method standard = Class.forName("io.ltr8.tson.Tson", true, loader).getMethod("standard");
            Throwable refused = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> standard.invoke(null)).getCause();
            assertTrue(refused.getMessage().contains("tson.io/2027/41/m/http.tn"), refused::toString);
        }
    }

    /** The base {@link #aSubtypeNothingBindsAtAnAbstractBasesSlotLeavesAValueEntryATree} binds. */
    public sealed interface SlotBase permits SlotOne {
    }

    /** The one subtype bound. */
    public record SlotOne(Optional<Integer> a) implements SlotBase {
    }

    /** The record holding a base-typed field. */
    public record SlotHolder(SlotBase b) {
    }
}
