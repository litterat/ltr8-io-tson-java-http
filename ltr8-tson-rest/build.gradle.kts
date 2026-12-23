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
    // The library of every document this module's own .tn files import is declared here, whether or not io.ltr8:tson
    // brings it today as a standard library, so a library leaving the standard set takes nothing with it: http.tn's,
    // which declares the media_type rest.tn imports; numeric.tn's, which declares the integer rest.status_code and
    // problem.status refine and deployment.tn's uint16; and net.tn's, which declares problem.tn's uri_reference and
    // deployment.tn's host. No type of any is named, so implementation and no requires. tson-java's own modules.
    implementation("io.ltr8:ltr8-tson-http:${property("tson.version")}")
    implementation("io.ltr8:ltr8-tson-numeric:${property("tson.version")}")
    implementation("io.ltr8:ltr8-tson-internet:${property("tson.version")}")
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

// The module-path check. The test source sets run on the class path, where a package's resources are open to every
// reader, so nothing there holds `opens io.ltr8.tson.rest to io.ltr8.tson.schema` or the service module's equivalent.
// ModulePathCheck loads every schema both modules package into one Tson with this module's jar and its runtime
// dependencies on the module path and only its own class on the class path, so a document has no class-path route to
// fall back on; a missing `opens` fails it, and `check` runs it.
val modulePath = sourceSets.create("modulePath") {
    compileClasspath += sourceSets["main"].output + configurations["compileClasspath"]
}
val modulePathCheck = tasks.register<JavaExec>("modulePathCheck") {
    group = "verification"
    description = "Loads the packaged schemas with io.ltr8.tson.rest and io.ltr8.tson.service on the module path."
    val modules = files(tasks.named("jar")) + configurations["runtimeClasspath"]
    inputs.files(modules).withPropertyName("modules").withNormalizer(ClasspathNormalizer::class)
    classpath = modulePath.output
    mainClass.set("io.ltr8.tson.rest.modulepath.ModulePathCheck")
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("--module-path", modules.asPath, "--add-modules", "io.ltr8.tson.rest")
    })
}
tasks.named("check") { dependsOn(modulePathCheck) }
