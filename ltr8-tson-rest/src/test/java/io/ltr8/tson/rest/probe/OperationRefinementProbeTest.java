package io.ltr8.tson.rest.probe;

import io.ltr8.bind.DataBindContext;
import io.ltr8.bind.DataNameBinder;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.DiagnosticsReceiver;
import io.ltr8.tson.base.MissingBindingException;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.ReadException;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.rest.OrdersExamples;
import io.ltr8.tson.rest.TsonRoute;
import io.ltr8.tson.rest.TsonRestSchema;
import io.ltr8.tson.rest.probe.operationrefinement.Binding;
import io.ltr8.tson.rest.probe.operationrefinement.Document;
import io.ltr8.tson.rest.probe.operationrefinement.Endpoint;
import io.ltr8.tson.rest.probe.operationrefinement.Exchange;
import io.ltr8.tson.rest.probe.operationrefinement.Http;
import io.ltr8.tson.rest.probe.operationrefinement.Operation;
import io.ltr8.tson.rest.probe.operationrefinement.Protocol;
import io.ltr8.tson.rest.probe.operationrefinement.Resource;
import io.ltr8.tson.rest.probe.operationrefinement.Wrapper;
import io.ltr8.tson.rest.schema.HttpVerb;
import io.ltr8.tson.schema.meta.ValueEntry;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.tree.TsonValue;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether a description can declare an endpoint shape of its own -- {@code paged_get => operation & { … }} -- and
 * write its endpoints {@code !paged_get { … }}, so what every paged list shares is fixed once. Measured against a
 * minimal layer written here, mirroring {@code rest.endpoint}'s pattern, and once against {@code rest.tn}
 * itself; {@code proposal/operation-refinement.md} is the proposal it measures. Every test pins Revision 41's outcome,
 * and one failing after a library change means the answer has moved.
 *
 * <p>The answers measured: one spelling derives an endpoint shape, the composition. An empty composition and one pinning
 * {@code status} or {@code request} load; {@code status: = 200} unmarked is refused as moving a default to required, and a
 * list cannot be pinned at all ([TSON-SCHEMA] §5.2). {@code ^} follows {@code !name} and takes values, so {@code operation ^
 * { … }} is a parse error and {@code !operation ^ { … }} a resolver error, each naming {@code operation & { … }}. A
 * composition adding a field loads, and a subtype adding one does not bind to the base's class. A parametric record cannot
 * fix an operation's response: a parameter is a type, so {@code response: T} restates the field's type and is refused where
 * it is applied, and {@code response?: = T} is refused at the declaration. The description's own subtype is admitted, and
 * binds to the base's class once it is bound to it, wherever the slot is: at a record the description declares, at the
 * layer's record in the description's own value entry, and at the layer's record in a data document importing the
 * description. The real layer admits it the same way through {@code TsonRestSchema}, and {@code describedBy} reads
 * the endpoint. The base is {@code abstract}, as {@code rest.endpoint} is, so a subtype bound to nothing leaves a value
 * entry holding it a tree, which {@code describedBy} refuses, and is a missing binding to the object reader in a data
 * document.
 * What paged lists share is a response shape, and a parametric record over the response record says it too.
 */
class OperationRefinementProbeTest {

    static final String META = "https://tson.io/2027/41/m/meta.tn";
    static final String NUMERIC = "https://tson.io/2027/41/m/numeric.tn";
    static final String HTTP_TN = "https://tson.io/2027/41/m/http.tn";
    static final String LAYER_ID = "https://schemas.example.com/2027/41/refinement/layer-1.tn";
    static final String ID = "https://schemas.example.com/2027/41/refinement/s-1.tn";

    /**
     * The layer: {@code rest.tn}'s endpoint pattern at the root. A base, {@code endpoint}, {@code abstract} and
     * bound to a sealed interface; {@code operation}, {@code binding} and {@code document} composing it; a
     * resource holding {@code {http_verb => endpoint}}; and a projection whose resources are a map keyed by path.
     */
    static final String LAYER = "!!id:\"" + LAYER_ID + "\"\n!!import:\"" + META + "\"\n!!import:\"" + NUMERIC + "\"\n"
            + "!!import:\"" + HTTP_TN + "\"\n" + """
            !schema {
              signature     => { request?: meta.type_ref  response?: meta.type_ref  errors?: [meta.type_ref] }
              exchange      => signature & {}
              exchange_name => meta.identifier
              exchanges     => !meta.namespace { key_type: exchange_name  value_type: exchange }
              protocol      => { exchanges: exchanges }
              path_template => !unicode.text_type {
                pattern: "/([A-Za-z0-9._~-]|[!$&'()*+,;=]|[:@/]|%[0-9A-Fa-f]{2}|\\\\{[+]?[A-Za-z0-9_]+\\\\})*" }
              http_verb     => !enum [GET POST]
              endpoint      => abstract { status?: integer ~ 200  media_types?: [media_type] }
              operation     => endpoint & signature
              binding       => endpoint & { exchange: meta.ref<exchange> }
              document      => endpoint & { request?: meta.type_ref }
              resource      => { endpoints: {http_verb => endpoint} }
              resources     => {path_template => resource}
              projection    => { resources: resources }
            }""";

    /** The paged shape every case declares unless it says otherwise: the status and the query record pinned. */
    static final String PAGED = "  paged_get => operation & { status?: = 200  request?: = order_query }";

    /**
     * A description importing the kernel, the layer and {@code numeric.tn}, declaring the orders records, then {@code
     * entries}.
     */
    static String schema(String... entries) {
        return "!!id:\"" + ID + "\"\n!!import:\"" + META + "\"\n!!import:\"" + LAYER_ID + "\"\n!!import:\"" + NUMERIC
                + "\"\n!schema {\n"
                + "  order       => { sku: text }\n"
                + "  order_query => { status?: text  page?: int32 ~ 1 }\n"
                + "  order_page  => { items: [order]  next_page?: int32 }\n"
                + String.join("\n", entries) + "\n}";
    }

    /** The projection {@code orders_http}, its one endpoint {@code GET /orders} written as {@code endpoint}. */
    static String http(String endpoint) {
        return "  orders_http => !projection { resources: { \"/orders\" => { GET => " + endpoint + " } } }";
    }

    /** A record the description declares, holding an endpoint, and a value of it holding {@code endpoint}. */
    static String wrapper(String endpoint) {
        return "  wrapper => { e: endpoint }\n  w => !wrapper { e: " + endpoint + " }";
    }

    /** A data document importing the description: the projection, its one endpoint written as {@code endpoint}. */
    static String data(String endpoint) {
        return "!!import:\"" + ID + "\"\n!projection { resources: { \"/orders\" => { endpoints: { GET => " + endpoint
                + " } } } }";
    }

    /** The layer's records bound, and {@code extra} beside them. */
    static Map<String, Class<?>> bound(Map<String, Class<?>> extra) {
        Map<String, Class<?>> bound = new LinkedHashMap<>();
        bound.put("exchange", Exchange.class);
        bound.put("protocol", Protocol.class);
        bound.put("endpoint", Endpoint.class);
        bound.put("operation", Operation.class);
        bound.put("binding", Binding.class);
        bound.put("document", Document.class);
        bound.put("resource", Resource.class);
        bound.put("projection", Http.class);
        bound.putAll(extra);
        return bound;
    }

    static final Map<String, Class<?>> LAYER_BOUND = bound(Map.of());
    static final Map<String, Class<?>> PAGED_BOUND = bound(Map.of("paged_get", Operation.class));

    static Tson tson(String schema, Map<String, Class<?>> bound) {
        Map<String, String> documents = new LinkedHashMap<>();
        documents.put(LAYER_ID, LAYER);
        documents.put(ID, schema);
        return Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(documents)))
                .withDataBindContext(DataBindContext.builder()
                        .nameBinder(DataNameBinder.ofMap(bound)).build()));
    }

    static Diagnostic only(List<Diagnostic> problems) {
        assertEquals(1, problems.size(), () -> "" + problems);
        return problems.getFirst();
    }

    /** The one diagnostic resolving {@code schema} under {@code bound} yields, asserted of {@code code}. */
    static String refusal(String schema, Map<String, Class<?>> bound, Diagnostic.Code code) {
        Diagnostic problem = only(tson(schema, bound).validateSchema(schema));
        assertEquals(code, problem.code(), problem::message);
        return problem.message();
    }

    /** The value the resolved description's entry {@code name} holds: bound, or a tree where nothing binds it. */
    static Object entry(Tson tson, String name) {
        return assertInstanceOf(ValueEntry.class,
                tson.schemaRegistry().get(ID).orElseThrow().entries().get(name)).value();
    }

    // ── 1: which forms load ─────────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A composition of the layer's {@code operation} loads in an importing description, and a refinement of it is
     * refused</b>: a record derives by {@code &} alone. Empty, or pinning {@code status} and {@code request}, it loads:
     * a pin moves {@code status?: integer ~ 200} from DEFAULT to FIXED, and {@code request} is a {@code
     * meta.type_ref}, a reference atom, so it takes a value. Two spellings of a restated field are refused: {@code
     * status: = 200} unmarked, which moves an injected field back to required (§5.8), and a pin on {@code
     * media_types}, a list, which the grammar refuses at the {@code [} since a value modifier is a scalar token
     * (§5.2). {@code ^} follows {@code !name} and its body is values, so {@code operation ^ { … }} is a parse error
     * whatever its body, and {@code !operation ^ { … }} a resolver error, a record stating no rule for a body of values
     * (§4.3); each names {@code operation & { … }}. A composition adding a field, {@code page_size?: int32}, loads:
     * nothing refuses a field naming no inherited one, so a misspelt restatement adds a field as well.
     */
    @Test
    void aCompositionOfOperationLoadsAndARefinementOfItIsRefused() {
        for (String form : List.of("  paged_get => operation & {}", PAGED,
                "  paged_get => operation & { page_size?: int32 }")) {
            String schema = schema(form);
            assertEquals(List.of(), tson(schema, LAYER_BOUND).validateSchema(schema), form);
        }
        assertEquals("'paged_get': tightening 'status' from defaulted to required is not a permitted state transition "
                        + "-- a refinement can only restrict, never expand (§5.8)",
                refusal(schema("  paged_get => operation & { status: = 200 }"), LAYER_BOUND,
                        Diagnostic.Code.SCHEMA_ERROR));
        assertEquals("expected a scalar token, the void sentinel '_', or '?' after '=', found '['",
                refusal(schema("  paged_get => operation & { media_types?: = [\"application/tson\"] }"), LAYER_BOUND,
                        Diagnostic.Code.VALIDATION_ERROR));
        String caret = "'^' follows '!name' and takes values (§5.5, §5.7), and 'operation' has no '!': a record's "
                + "fields are restated in a composition, 'operation & { ... }' (§5.8)";
        for (String form : List.of("  paged_get => operation ^ { status?: = 200  request?: = order_query }",
                "  paged_get => operation ^ { page_size?: int32 }")) {
            assertEquals(caret, refusal(schema(form), LAYER_BOUND, Diagnostic.Code.VALIDATION_ERROR), form);
        }
        assertEquals("'paged_get': '!operation ^ { ... }' needs an atom instance, an array or a map type to narrow, or "
                        + "a constructor of types to build from (§5.5), and 'operation' is a record, which takes no "
                        + "'^' -- its fields are restated in a composition, 'operation & { ... }' (§5.8)",
                refusal(schema("  paged_get => !operation ^ { status: 200 }"), LAYER_BOUND,
                        Diagnostic.Code.SCHEMA_ERROR));
    }

    /**
     * <b>A parametric record cannot fix an operation's response.</b> A parameter is a type, and {@code response} holds
     * a type <em>reference</em> as its value. {@code paged => <T> operation & { response: T }} loads, since nothing is
     * judged until it is applied, but {@code response: T} restates the field's type, so {@code paged_orders =>
     * paged<order>} is refused: {@code order} is no {@code meta.type_ref}. Writing the parameter as the value, {@code
     * response?: = T}, is refused at the declaration (§5.10). A tag carries no arguments, so {@code !paged<order>} is
     * refused where it is written.
     */
    @Test
    void aParametricRecordCannotFixAnOperationsResponse() {
        String parametric = "  paged => <T> operation & { response: T }";
        assertEquals(List.of(), tson(schema(parametric), LAYER_BOUND).validateSchema(schema(parametric)));
        assertEquals("'paged_orders': not a valid restatement of 'operation''s fields (§5.8): field 'response' is typed "
                        + "'order', which is not 'meta.type_ref' or IS-A it",
                refusal(schema(parametric, "  paged_orders => paged<order>"), Map.of(), Diagnostic.Code.SCHEMA_ERROR));
        assertEquals("parameter 'T' stands at the value of field 'response' (meta.record_field.value) -- a parameter is "
                        + "a type, and stands only at a field's type or as an argument of an application there or in "
                        + "a parent, so a field's value is never one (§5.10). State the value where the application "
                        + "is declared: 'name => head<argument> & { response?: = value }'",
                refusal(schema("  paged => <T> operation & { response?: = T }"), Map.of(),
                        Diagnostic.Code.SCHEMA_ERROR));
        assertEquals("'!paged<...>' applies type arguments, which are schema syntax and not available in a data value "
                        + "(§3.2): a data type-ref is a bare name. Name the application in the schema ('my_type => "
                        + "paged<...>') and write '!my_type' here",
                refusal(schema(parametric, http("!paged<order> { request: order_query }")), PAGED_BOUND,
                        Diagnostic.Code.VALIDATION_ERROR));
    }

    // ── 2 and 4: admission, and what the pins buy, at a slot the description declares ───────────────────────────

    /**
     * <b>At a slot of a record the description declares, its own subtype is admitted, pinned and bound.</b> {@code
     * wrapper => { e: endpoint }} beside {@code paged_get}: {@code !paged_get { response: order_page }} at {@code e}
     * is admitted as IS-A {@code endpoint} through {@code operation}, across the import (§7.2), and arrives with
     * {@code status} 200 and {@code request} {@code order_query} filled from the pins. Unbound it is a tree tagged
     * {@code paged_get}; with {@code paged_get} bound to the base's {@code Operation} class it is an {@code
     * Operation}. {@code status: 201} contradicting the pin is refused, naming the subtype.
     */
    @Test
    void theDescriptionsSubtypeIsAdmittedAtItsOwnRecordsSlot() {
        String schema = schema(PAGED, wrapper("!paged_get { response: order_page }"));
        Tson unbound = tson(schema, Map.of());
        assertEquals(List.of(), unbound.validateSchema(schema));
        TsonValue e = assertInstanceOf(TsonValue.class, entry(unbound, "w")).get("e");
        assertEquals(Optional.of("paged_get"), e.typeRef());
        assertEquals(200, e.get("status").asInt().orElseThrow());
        assertEquals(List.of("response", "status", "request"), List.copyOf(e.fields().keySet()));

        Tson bound = tson(schema, bound(Map.of("paged_get", Operation.class, "wrapper", Wrapper.class)));
        assertEquals(List.of(), bound.validateSchema(schema));
        Operation op = assertInstanceOf(Operation.class, assertInstanceOf(Wrapper.class, entry(bound, "w")).e());
        assertEquals(200, op.status());
        assertEquals("order_query", op.request().orElseThrow().name());
        assertEquals("order_page", op.response().orElseThrow().name());

        assertEquals("'w': the body is no value of the type 'wrapper' -- at /e/status: 'status' is fixed on "
                        + "'paged_get' and cannot be given another value -- the schema declares it with '=' (fixed); "
                        + "for a default the data may override, use '~'",
                refusal(schema(PAGED, wrapper("!paged_get { status: 201 }")), Map.of(), Diagnostic.Code.SCHEMA_ERROR));
    }

    // ── 2 and 3: admission and binding at a slot the layer declares ─────────────────────────────────────────────

    /**
     * <b>At a slot of a record the layer declares, read in the description's own value entry, the description's
     * subtype is admitted</b>, as [TSON-SCHEMA] §3.3.4 computes {@code subtypes} over the namespace of the schema
     * being resolved and §7.2 admits by the tag's chain, and as a data document importing the description admits it.
     * Unbound, the endpoint is a tree tagged {@code paged_get}, its {@code status} and {@code request} filled from the
     * pins. The layer bound and {@code paged_get} bound to nothing: the schema loads and the entry's value is held
     * as a tree, the abstract base keeping it from the union refusal an open base gives ({@code UPSTREAM.md}'s entry
     * "A subtype nothing binds, at an abstract base's slot in a value entry, leaves the value a tree"). {@code
     * paged_get} bound to {@code Operation} too: an {@code Operation} with the pinned status and request. A subtype
     * one level down ({@code endpoint & { … }}) is admitted alike, and refused as a {@code BIND_MISMATCH} under
     * {@code Operation}, whose {@code response} and {@code errors} no field of it fills. An untagged endpoint is
     * refused by the resolver, the base being abstract, naming the subtypes it has indexed when it reads the value:
     * the layer's alone in this description, where {@code paged_get} is declared after the records it pins, and
     * {@code paged_get} beside them when it is declared first, as a data document always names it. {@code
     * UPSTREAM.md}'s entry "An importer's subtype is left out of an untagged refusal at an imported record's slot"
     * stages that difference.
     */
    @Test
    void theDescriptionsSubtypeIsAdmittedAtTheLayersSlot() {
        String schema = schema(PAGED, http("!paged_get { response: order_page }"));
        Tson unbound = tson(schema, Map.of());
        assertEquals(List.of(), unbound.validateSchema(schema));
        TsonValue tree = assertInstanceOf(TsonValue.class, entry(unbound, "orders_http"))
                .at("/resources/~1orders/endpoints/GET");
        assertEquals(Optional.of("paged_get"), tree.typeRef());
        assertEquals(200, tree.get("status").asInt().orElseThrow());
        assertEquals(List.of("response", "status", "request"), List.copyOf(tree.fields().keySet()));

        String prefix = "'orders_http': the body is no value of the type 'projection' -- at "
                + "/resources/~1orders/endpoints/GET: ";
        Tson layerBound = tson(schema, LAYER_BOUND);
        assertEquals(List.of(), layerBound.validateSchema(schema),
                "an unbound subtype at the abstract base is refused now -- update UPSTREAM.md's entry");
        assertInstanceOf(TsonValue.class, entry(layerBound, "orders_http"));

        Tson bound = tson(schema, PAGED_BOUND);
        assertEquals(List.of(), bound.validateSchema(schema));
        Operation op = assertInstanceOf(Operation.class, assertInstanceOf(Http.class, entry(bound, "orders_http"))
                .resources().get("/orders").endpoints().get("GET"));
        assertEquals(200, op.status());
        assertEquals("order_query", op.request().orElseThrow().name());
        assertEquals("order_page", op.response().orElseThrow().name());

        String oneLevel = schema("  paged_get => endpoint & { request?: meta.type_ref }",
                http("!paged_get { request: order_query }"));
        Tson oneUnbound = tson(oneLevel, Map.of());
        assertEquals(List.of(), oneUnbound.validateSchema(oneLevel));
        assertEquals(Optional.of("paged_get"), assertInstanceOf(TsonValue.class, entry(oneUnbound, "orders_http"))
                .at("/resources/~1orders/endpoints/GET").typeRef());
        Diagnostic mismatch = only(tson(oneLevel, PAGED_BOUND).validateSchema(oneLevel));
        assertEquals(Diagnostic.Code.BIND_MISMATCH, mismatch.code(), mismatch::message);
        assertTrue(mismatch.message().startsWith("'orders_http': 'paged_get' and " + Operation.class.getName()
                + " do not agree: component 'response' is filled by no field"), mismatch::message);

        String untagged = prefix + "'endpoint' is abstract and has no direct instances, so a value here must name its "
                + "type -- one of (binding | document | operation";
        assertEquals(untagged + ")",
                refusal(schema(PAGED, http("{ response: order_page }")), PAGED_BOUND, Diagnostic.Code.SCHEMA_ERROR),
                "the description's subtype is named now -- update UPSTREAM.md's entry and flip this");
        String declaredFirst = schema(PAGED, http("{ response: order_page }"))
                .replace(PAGED + "\n", "").replace("!schema {\n", "!schema {\n" + PAGED + "\n");
        assertEquals(untagged + " | paged_get)", refusal(declaredFirst, PAGED_BOUND, Diagnostic.Code.SCHEMA_ERROR));
    }

    /**
     * <b>A data document importing the description admits the subtype at the layer's slot, and binds it to the base's
     * class.</b> The tree reader delivers the endpoint tagged {@code paged_get}, its {@code status} and {@code
     * request} filled from the pins. The object reader refuses it as a missing binding while {@code paged_get} binds
     * nothing, and delivers an {@code Operation} once it is bound to {@code Operation}. An untagged endpoint is
     * refused as an abstract base's value naming the description's subtype beside the layer's, and a value
     * contradicting a pin is refused as {@code FIELD_FIXED} by both readers.
     */
    @Test
    void aDataDocumentAdmitsAndBindsTheSubtypeAtTheLayersSlot() {
        String schema = schema(PAGED);
        String paged = data("!paged_get { response: order_page }");
        Tson unbound = tson(schema, LAYER_BOUND);
        assertEquals(List.of(), unbound.validateSchema(schema));
        var problems = DiagnosticsReceiver.collecting();
        TsonValue endpoint = unbound.treeReader().withDiagnostics(problems).read(paged)
                .at("/resources/~1orders/endpoints/GET");
        assertEquals(List.of(), problems.diagnostics());
        assertEquals(Optional.of("paged_get"), endpoint.typeRef());
        assertEquals(200, endpoint.get("status").asInt().orElseThrow());
        assertEquals(List.of("response", "status", "request"), List.copyOf(endpoint.fields().keySet()));

        MissingBindingException notBound = assertThrows(MissingBindingException.class,
                () -> unbound.objectReader().read(paged, Http.class));
        assertTrue(notBound.getMessage().startsWith("no bound Java class for 'paged_get': nothing in this bind context "
                + "resolves that schema type name."), notBound::getMessage);

        Tson bound = tson(schema, PAGED_BOUND);
        assertEquals(List.of(), bound.validateSchema(schema));
        Operation op = assertInstanceOf(Operation.class,
                bound.objectReader().read(paged, Http.class).resources().get("/orders").endpoints().get("GET"));
        assertEquals(200, op.status());
        assertEquals("order_query", op.request().orElseThrow().name());

        ReadException untagged = assertThrows(ReadException.class,
                () -> bound.objectReader().read(data("{ response: order_page }"), Http.class));
        assertEquals(Diagnostic.Code.TYPE_MISMATCH, untagged.diagnostic().code());
        assertEquals("'endpoint' is abstract and has no direct instances, so a value here must name its type -- one "
                + "of (binding | document | operation | paged_get)", untagged.diagnostic().message());

        String fixed = "'request' is fixed on 'paged_get' and cannot be given another value -- the schema declares it "
                + "with '=' (fixed); for a default the data may override, use '~'";
        String contradicting = data("!paged_get { request: order  response: order_page }");
        var refused = DiagnosticsReceiver.collecting();
        bound.treeReader().withDiagnostics(refused).read(contradicting);
        Diagnostic pin = only(refused.diagnostics());
        assertEquals(Diagnostic.Code.FIELD_FIXED, pin.code());
        assertEquals(fixed, pin.message());
        assertEquals(fixed, assertThrows(ReadException.class,
                () -> bound.objectReader().read(contradicting, Http.class)).diagnostic().message());
    }

    /**
     * <b>Only a subtype with the base's field set binds to the base's class.</b> A composition adding a field, {@code
     * operation & { page_size?: int32 }}, is admitted at the layer's slot whether or not a value writes the field. In
     * the description's own value entry it is a tree tagged {@code paged_get} unbound and with the layer bound, and a
     * {@code BIND_MISMATCH} naming {@code page_size} once {@code paged_get} is bound to {@code Operation}, which has no
     * component for it: the mismatch is the type's, so a value leaving the field out is refused alike. In a data
     * document the tree reader admits it and the object reader refuses it the same way. Binding a description's subtype
     * to the layer's class works for a composition that restates or pins inherited fields only.
     */
    @Test
    void aSubtypeAddingAFieldDoesNotBindToTheBasesClass() {
        String adding = "  paged_get => operation & { page_size?: int32 }";
        String mismatchPrefix = "'paged_get' and " + Operation.class.getName()
                + " do not agree: no component for field 'page_size'";
        for (String endpoint : List.of("!paged_get { response: order_page }",
                "!paged_get { response: order_page  page_size: 50 }")) {
            String described = schema(adding, http(endpoint));
            for (Map<String, Class<?>> bound : List.of(Map.<String, Class<?>>of(), LAYER_BOUND)) {
                Tson tson = tson(described, bound);
                assertEquals(List.of(), tson.validateSchema(described), endpoint);
                TsonValue tree = assertInstanceOf(TsonValue.class, entry(tson, "orders_http"))
                        .at("/resources/~1orders/endpoints/GET");
                assertEquals(Optional.of("paged_get"), tree.typeRef());
                assertEquals(endpoint.contains("page_size"), tree.fields().containsKey("page_size"), endpoint);
            }
            Diagnostic mismatch = only(tson(described, PAGED_BOUND).validateSchema(described));
            assertEquals(Diagnostic.Code.BIND_MISMATCH, mismatch.code(), mismatch::message);
            assertTrue(mismatch.message().startsWith("'orders_http': " + mismatchPrefix), mismatch::message);
        }

        String schema = schema(adding);
        Tson tson = tson(schema, PAGED_BOUND);
        assertEquals(List.of(), tson.validateSchema(schema));
        String doc = data("!paged_get { response: order_page  page_size: 50 }");
        var problems = DiagnosticsReceiver.collecting();
        assertEquals(Optional.of("paged_get"), tson.treeReader().withDiagnostics(problems).read(doc)
                .at("/resources/~1orders/endpoints/GET").typeRef());
        assertEquals(List.of(), problems.diagnostics());
        ReadException mismatch = assertThrows(ReadException.class, () -> tson.objectReader().read(doc, Http.class));
        assertEquals(Diagnostic.Code.BIND_MISMATCH, mismatch.diagnostic().code());
        assertTrue(mismatch.diagnostic().message().startsWith(mismatchPrefix), mismatch.diagnostic()::message);
    }

    // ── what paged lists share ──────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>What paged lists share is a response shape, and a parametric record over the response record says it</b>,
     * with no change to the layer: {@code page => <T> { items: [T]  next_page?: int32 }} and {@code order_list =>
     * page<order>}, named by a plain {@code !operation} at the layer's slot, load and bind in the description's own
     * value entry.
     */
    @Test
    void aParametricRecordOverTheResponseRecordSaysWhatPagedListsShare() {
        String schema = schema("  page => <T> { items: [T]  next_page?: int32 }", "  order_list => page<order>",
                http("!operation { request: order_query  response: order_list }"));
        Tson tson = tson(schema, LAYER_BOUND);
        assertEquals(List.of(), tson.validateSchema(schema));
        Operation op = assertInstanceOf(Operation.class,
                assertInstanceOf(Http.class, entry(tson, "orders_http")).resources().get("/orders").endpoints()
                        .get("GET"));
        assertEquals("order_list", op.response().orElseThrow().name());
        assertEquals(200, op.status());
    }

    // ── 5: the real layer ───────────────────────────────────────────────────────────────────────────────────────

    static final String PAGED_ID = OrdersExamples.id("orders-api-paged-1.tn");

    /**
     * {@code orders-api-inline-1.tn} under a new identity, declaring {@code paged_get => rest.operation & {
     * status?: = 200 }} and writing {@code GET /orders/{id}/items} as {@code !paged_get}.
     */
    static String pagedDescription() {
        String inline = OrdersExamples.source("orders-api-inline-1.tn");
        String paged = inline.replace(OrdersExamples.id("orders-api-inline-1.tn"), PAGED_ID)
                .replace("!schema {\n", "!schema {\n  paged_get => rest.operation & { status?: = 200 }\n")
                .replace("GET => !rest.operation { request: order_ref  response: order_page }",
                        "GET => !paged_get { request: order_ref  response: order_page }");
        assertFalse(paged.equals(inline));
        assertTrue(paged.contains("!paged_get {"));
        return paged;
    }

    /** A {@code Tson} over the layers' libraries, binding {@code application}, that resolves {@code paged}. */
    static Tson real(String paged, Map<String, Class<?>> application) {
        return TsonRestSchema.tson(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(pagedLibrary(paged))))
                .withDataBindContext(TsonBindings.of(application)));
    }

    /** A {@code Tson} reaching the layers through the schema source rather than their libraries, binding nothing. */
    static Tson unbound(String paged) {
        Map<String, String> library = pagedLibrary(paged);
        library.putAll(TsonRestSchema.publishedById());
        return Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(library))));
    }

    private static Map<String, String> pagedLibrary(String paged) {
        Map<String, String> library = OrdersExamples.library();
        library.put(PAGED_ID, paged);
        return library;
    }

    /**
     * <b>Through {@code rest.tn} and {@code TsonRestSchema} as they stand, a description's own operation loads once
     * it is bound.</b> Over the layers' libraries and binding nothing of its own, as a server does by default: the
     * description loads, its projection held as a tree since {@code paged_get} binds to nothing, and {@code
     * describedBy} refuses the projection rather than reading a description with its routes missing. With the layers
     * reached through the schema source and nothing bound: admitted, a tree tagged {@code paged_get} with the pinned
     * status. With {@code paged_get} bound to {@code http.Operation} in the application's map: the endpoint is an
     * {@code http.Operation}, and {@code describedBy} reads its route with status 200 and the request and response it
     * names. Written untagged, the endpoint is refused naming
     * {@code paged_get} beside the layer's subtypes, the description declaring it first.
     */
    @Test
    void theRealLayerAdmitsADescriptionsOwnOperation() {
        String paged = pagedDescription();
        String path = "/orders/{id}/items";
        String at = "'orders_http': the body is no value of the type 'rest.projection' -- at "
                + "/resources/~1orders~1{id}~1items/endpoints/GET: ";

        Tson layerOnly = real(paged, Map.of());
        assertEquals(List.of(), layerOnly.validateSchema(paged));
        assertInstanceOf(TsonValue.class, assertInstanceOf(ValueEntry.class, layerOnly.schemaRegistry().get(PAGED_ID)
                .orElseThrow().entries().get("orders_http")).value());
        assertEquals("'orders_http' applies rest.projection, and its value did not bind to "
                + io.ltr8.tson.rest.schema.HttpProjection.class.getName() + " but is held as TsonRecord -- a type "
                + "written in it binds to no class: build the Tson over TsonRestSchema.LIBRARIES, so rest.tn's "
                + "records bind, and bind a description's own endpoint subtype in the application's bind context",
                assertThrows(IllegalArgumentException.class, () -> TsonRestSchema.describedBy(layerOnly, PAGED_ID))
                        .getMessage());

        Tson unbound = unbound(paged);
        assertEquals(List.of(), unbound.validateSchema(paged));
        TsonValue tree = assertInstanceOf(TsonValue.class, assertInstanceOf(ValueEntry.class,
                unbound.schemaRegistry().get(PAGED_ID).orElseThrow().entries().get("orders_http")).value())
                .at("/resources/~1orders~1{id}~1items/endpoints/GET");
        assertEquals(Optional.of("paged_get"), tree.typeRef());
        assertEquals(200, tree.get("status").asInt().orElseThrow());

        Tson withPaged = real(paged, Map.of("paged_get", io.ltr8.tson.rest.schema.Operation.class));
        assertEquals(List.of(), withPaged.validateSchema(paged));
        io.ltr8.tson.rest.schema.HttpProjection http = assertInstanceOf(io.ltr8.tson.rest.schema.HttpProjection.class,
                assertInstanceOf(ValueEntry.class, withPaged.schemaRegistry().get(PAGED_ID).orElseThrow()
                        .entries().get("orders_http")).value());
        io.ltr8.tson.rest.schema.Operation op = assertInstanceOf(io.ltr8.tson.rest.schema.Operation.class,
                http.resources().get(path).endpoints().get("GET"));
        assertEquals(200, op.status());
        TsonRoute route = TsonRestSchema.describedBy(withPaged, PAGED_ID).route(HttpVerb.GET, path).orElseThrow();
        assertEquals(200, route.status());
        assertEquals("order_ref", route.request().orElseThrow().name());
        assertEquals("order_page", route.response().orElseThrow().name());

        String untagged = paged.replace("GET => !paged_get {", "GET => {");
        assertEquals(at + "'rest.endpoint' is abstract and has no direct instances, so a value here must name its "
                + "type -- one of (paged_get | rest.binding | rest.document | rest.operation)",
                only(real(untagged, Map.of("paged_get", io.ltr8.tson.rest.schema.Operation.class))
                        .validateSchema(untagged)).message());
    }
}
