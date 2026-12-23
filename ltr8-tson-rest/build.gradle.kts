plugins {
    id("java-library")
}

dependencies {
    // api, not implementation -- this module's public surface hands back tson types directly
    // (TsonValue, Diagnostic, TsonSchemaSource, the readers/writers), so a consumer depending on
    // just this module still needs them on its own compile classpath.
    //
    // The version is only consulted when consuming published artifacts (-Ptson.published=true); the
    // included build substitutes this coordinate with the sibling's own project and ignores it.
    api("io.ltr8:tson:${property("tson.version")}")
    // [TSON-JSON]'s reader, for a JSON body TsonHttpCodec.acceptingJson() admits. `api` because a JsonValue is
    // what a JSON tree read hands back. tson-java's own module, so the no-external-dependency rule holds.
    api("io.ltr8:tson-json:${property("tson.version")}")
    // service.tn, the join and TsonBindings. `api` because rest.tn's records and the description name service.tn's
    // records and TsonExchangeName, and TsonRestSchema.LIBRARIES holds TsonServiceSchema.LIBRARY.
    api(project(":ltr8-tson-service"))
    // The binding annotations, named directly: rest.tn's records carry @Typename and @Field, and HttpProjection and
    // Resource hold an AnnotatedMap in their components. They are ltr8-bind's, tson-java's own module.
    api("io.ltr8:ltr8-bind:${property("tson.version")}")
    // policy.tn's library, which is no standard library: deployment.tn imports policy.tn, TsonDeploymentSchema.LIBRARIES
    // holds TsonPolicy.LIBRARY, and a descriptor's policy is the library's Processor, in TsonDeployment's signature,
    // so api. tson-java's own module.
    api("io.ltr8:ltr8-tson-policy:${property("tson.version")}")
    // http.tn's library, which declares the media_type rest.tn imports. A standard library, so io.ltr8:tson brings it
    // too; named here because rest.tn imports the document, so this module states the dependency rather than leaning
    // on the standard set. No type of it is named, so implementation and no requires. tson-java's own module.
    implementation("io.ltr8:ltr8-tson-http:${property("tson.version")}")
}

// Experiments -- design explorations that stay compiled and passing rather than rotting in a scratchpad. The
// files a reader wants (a schema, its examples, a README) live at the repo root under experiments/<name>/,
// and each experiment's probe tests join this module's test source set from there, on the demo/schemas
// pattern. An experiment is not a commitment: see experiments/README.md.
// temporal.tn's library, which is no standard library: the rpc experiment's call carries a `duration` deadline.
dependencies {
    "testImplementation"("io.ltr8:ltr8-tson-temporal:${property("tson.version")}")
}
sourceSets["test"].java.srcDir(rootProject.file("experiments/rpc/java"))
sourceSets["test"].java.srcDir(rootProject.file("experiments/agent/java"))
sourceSets["test"].java.srcDir(rootProject.file("experiments/events/java"))
sourceSets["test"].java.srcDir(rootProject.file("experiments/instance/java"))
tasks.test {
    systemProperty("experiments.dir", rootProject.file("experiments").path)
}
