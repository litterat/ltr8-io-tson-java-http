package io.ltr8.tson.service;

import io.ltr8.bind.DataBindException;
import io.ltr8.bind.annotation.Annotations;
import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.compiler.TsonContentHash;
import io.ltr8.tson.schema.TsonLibrary;
import io.ltr8.tson.schema.meta.RecordBody;
import io.ltr8.tson.schema.meta.RecordField;
import io.ltr8.tson.schema.meta.TypeRef;
import io.ltr8.tson.schema.meta.ValueEntry;
import io.ltr8.tson.service.schema.Exchange;
import io.ltr8.tson.service.schema.Protocol;
import io.ltr8.tson.service.schema.Signature;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code service.tn} on its own: it declares the identity it is served at, its digest is the packaged text's, it
 * loads as {@link TsonServiceSchema#LIBRARY}, binds the protocol records and nothing else, and leaves every HTTP name
 * out of a description importing it alone. The rest layer importing it is {@code TsonRestSchemaTest}'s.
 */
class TsonServiceSchemaTest {

    private static final String API_ID = "https://schemas.example.com/2027/41/app/orders-protocol-1.tn";

    /** A protocol-only description: the kernel, {@code service.tn}, a protocol, and {@code extra} beside it. */
    private static String api(String extra) {
        return """
                !!id:"%s"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !!import:"%s"
                !schema {
                  order_ref => { id: text }
                  order     => { id: text  sku: text }
                  orders => !service.protocol {
                    exchanges: { @service.safe @service.summary:"Fetch an order." get_order => { request: order_ref
                                                                                                  response: order } }
                  }
                %s}""".formatted(API_ID, TsonServiceSchema.ID, extra);
    }

    private static Tson tson(String api) {
        return TsonServiceSchema.tson(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(Map.of(API_ID, api)))));
    }

    /** The protocol layer is a document a server publishes, so its own identity has to be what it says. */
    @Test
    void theProtocolSchemaDeclaresTheIdentityItIsServedAt() {
        assertTrue(TsonServiceSchema.source().startsWith("!!id:\"" + TsonServiceSchema.ID + "\""),
                TsonServiceSchema.source().lines().findFirst().orElse(""));
        assertEquals(TsonServiceSchema.ID, TsonServiceSchema.LIBRARY.id());
        assertEquals(TsonServiceSchema.SHA256, TsonServiceSchema.LIBRARY.sha256());
        assertEquals(List.of(TsonServiceSchema.LIBRARY), TsonServiceSchema.LIBRARIES);
    }

    /**
     * {@link TsonServiceSchema#SHA256} is the packaged text's digest; an edit to {@code service.tn} says what to
     * write.
     */
    @Test
    void theDigestIsThePackagedText() {
        String actual = TsonContentHash.sha256(TsonServiceSchema.source().getBytes(StandardCharsets.UTF_8));
        assertEquals(actual, TsonServiceSchema.SHA256, () -> "service.tn's digest is " + actual
                + "; write it as TsonServiceSchema.SHA256");
    }

    /**
     * <b>{@code service.tn} loads on its own</b>, its namespace holding the protocol side under {@code service} and
     * no member of it beside those, nor any name under {@code rest}; and a protocol-only description importing it
     * reads a protocol whose exchange carries its facts.
     */
    @Test
    void theProtocolSchemaResolvesOnItsOwn() {
        String api = api("");
        Tson tson = tson(api);
        Set<String> names = tson.schemaRegistry().get(TsonServiceSchema.ID).orElseThrow().entries().keySet();
        assertEquals(Set.of("service.signature", "service.exchange", "service.exchanges", "service.protocol",
                "service.exchange_name", "service.summary", "service.safe", "service.idempotent", "service.destructive",
                "service.read_only", "service.write_only"),
                names.stream().filter(name -> name.startsWith("service.")).collect(Collectors.toSet()));
        assertTrue(names.contains("service"), "" + names);
        assertTrue(names.stream().noneMatch(name -> name.equals("rest") || name.startsWith("rest.")), "" + names);

        assertEquals(List.of(), tson.validateSchema(api));
        Protocol orders = assertInstanceOf(Protocol.class, assertInstanceOf(ValueEntry.class,
                tson.schemaRegistry().get(API_ID).orElseThrow().entries().get("orders")).value());
        assertTrue(orders.exchanges().getAnnotations("get_order").has("service.safe"));
    }

    /**
     * <b>A payload type's field carries {@code @service.read_only} or {@code @service.write_only} before its key, and
     * nowhere else.</b> Written bare before the field's key in a schema importing {@code service.tn}, the marker lands
     * on the field, {@code RecordField.annotations()}, the field's type reference carrying none, and each is read
     * through upstream's {@code Annotations} by its qualified name. Written before the field's type instead, {@code
     * id: @service.read_only text}, it is refused: the schema reports a {@code VALIDATION_ERROR} expecting a type
     * reference at the {@code @}, so a type's annotation position is no place a field's marker can stand. Nothing
     * enforces either marker.
     */
    @Test
    void aFieldCarriesWhichWayItCrossesAnExchange() {
        String api = api("  account => { @service.read_only id: text  name: text  @service.write_only password: text }\n");
        Tson tson = tson(api);
        assertEquals(List.of(), tson.validateSchema(api));
        RecordBody account = assertInstanceOf(RecordBody.class,
                tson.schemaRegistry().get(API_ID).orElseThrow().entries().get("account"));
        RecordField idField = account.fields().get("id");
        Annotations id = idField.annotations();
        Annotations name = account.fields().get("name").annotations();
        Annotations password = account.fields().get("password").annotations();
        assertTrue(id.has("service.read_only") && !id.has("service.write_only"), "" + id);
        assertTrue(password.has("service.write_only") && !password.has("service.read_only"), "" + password);
        assertTrue(name.isEmpty(), "" + name);
        Annotations idType = assertInstanceOf(TypeRef.class, idField.type()).annotations();
        assertTrue(idType.isEmpty(), "" + idType);

        String typed = api("  account => { id: @service.read_only text }\n");
        List<Diagnostic> refused = tson(typed).validateSchema(typed);
        assertEquals(List.of(Diagnostic.Code.VALIDATION_ERROR), refused.stream().map(Diagnostic::code).toList(),
                () -> "" + refused);
        assertEquals("expected a type reference, found '@'", refused.getFirst().message());
    }

    /**
     * <b>An HTTP tag does not resolve through {@code service.tn}</b>: a description importing it alone and applying
     * {@code rest.projection} is refused naming the tag, since nothing in its closure declares it.
     */
    @Test
    void anHttpTagDoesNotResolveThroughTheProtocolSchema() {
        String api = api("  orders_http => !rest.projection { resources: {} }\n");
        List<Diagnostic> problems = tson(api).validateSchema(api);
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR), problems.stream().map(Diagnostic::code).toList(),
                () -> "" + problems);
        assertTrue(problems.getFirst().message().contains("rest.projection"), problems.getFirst().message());
    }

    /**
     * The protocol records bind by their qualified names and nothing else does. An application's binding of one of
     * those names to another class, and a second library binding one, are each refused when the {@code Tson} is
     * built, since within one closure a name means one thing; an application's binding to the library's own class is
     * no conflict.
     */
    @Test
    void theProtocolRecordsBindAndNothingElse() throws DataBindException {
        assertEquals(Map.of("service.protocol", Protocol.class, "service.exchange", Exchange.class,
                "service.signature", Signature.class), TsonServiceSchema.LIBRARY.bound());

        IllegalArgumentException rebinding = assertThrows(IllegalArgumentException.class,
                () -> TsonServiceSchema.tson(ProcessorConfig.defaults()
                        .withDataBindContext(TsonBindings.of(Map.of("service.exchange", Rival.class)))));
        assertTrue(rebinding.getMessage().contains("'service.exchange'")
                && rebinding.getMessage().contains(Rival.class.getName()), rebinding.getMessage());
        Tson agreeing = TsonServiceSchema.tson(ProcessorConfig.defaults()
                .withDataBindContext(TsonBindings.of(Map.of("service.exchange", Exchange.class))));
        assertEquals(Exchange.class, agreeing.dataBindContext().nameBinder().resolve("service.exchange"));

        String rivalText = """
                !!id:"https://schemas.example.com/2027/41/rival.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema {
                  rival => { name: text }
                }""";
        TsonLibrary rival = TsonLibrary.of("https://schemas.example.com/2027/41/rival.tn",
                TsonContentHash.sha256(rivalText.getBytes(StandardCharsets.UTF_8)), () -> rivalText)
                .binds(Rival.class).build();
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> Tson.builder()
                .standard()
                .libraries(TsonServiceSchema.LIBRARIES).library(rival).build());
        assertTrue(refused.getMessage().contains("'service.exchange'"), refused.getMessage());
    }

    /** A class declaring {@code service.tn}'s {@code service.exchange}, bound by an application or a second library. */
    @Typename(name = "service.exchange")
    public record Rival(String name) {
    }
}
