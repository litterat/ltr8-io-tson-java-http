plugins {
    id("java-library")
}

// The zero-external-dependency adapter: com.sun.net.httpserver ships in the JDK (module
// jdk.httpserver), so this module keeps tson-java's "no external runtime dependencies" rule and
// doubles as the reference the two third-party adapters are read against.
dependencies {
    api(project(":ltr8-tson-rest"))
}

// The demo server lives in its own source set, so it is compiled by `build` -- and so cannot rot against an
// API change -- without shipping in the published jar. The test source set can see it, which is how the
// smoke test drives the real demo rather than a copy of it.
val demo = sourceSets.create("demo") {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}

// The three demos are one server. Their schemas are shared rather than copied per adapter, so a change to the order
// schema cannot land in one and not the others -- and they are real .tn files rather than Java text blocks, which is
// how every other schema in this repo lives. Packaged under a package path rather than at the classpath root, where
// the first jar holding a name wins.
tasks.named<ProcessResources>("processDemoResources") {
    from(rootProject.file("demo/schemas")) { into("io/ltr8/tson/rest/demo") }
}

configurations["demoImplementation"].extendsFrom(configurations["api"], configurations["implementation"])
// temporal.tn's library, which is no standard library: the validator's per-request processor composes it, so a pasted
// schema importing temporal.tn, and a schemaless !date, are judged as the page's examples expect. The library of every
// other document a demo file imports is declared here too: numeric.tn's, which the shared order-1.tn and validate-1.tn
// import, and net.tn's and uuid.tn's, which the page's example schema imports beside numeric.tn and temporal.tn.
// tson-java's own modules. They cover the test source set too, through sourceSets["test"].runtimeClasspath +=
// demo.runtimeClasspath below.
dependencies {
    "demoImplementation"("io.ltr8:ltr8-tson-temporal:${property("tson.version")}")
    "demoImplementation"("io.ltr8:ltr8-tson-numeric:${property("tson.version")}")
    "demoImplementation"("io.ltr8:ltr8-tson-internet:${property("tson.version")}")
    "demoImplementation"("io.ltr8:ltr8-tson-uuid:${property("tson.version")}")
}
configurations["demoRuntimeOnly"].extendsFrom(configurations["runtimeOnly"])

sourceSets["test"].compileClasspath += demo.output
sourceSets["test"].runtimeClasspath += demo.output + demo.runtimeClasspath

tasks.named("build") { dependsOn("demoClasses") }

tasks.register<JavaExec>("runDemo") {
    group = "application"
    description = "Runs this adapter's demo order server on port 8080 (override with -Pport=...)."
    classpath = demo.runtimeClasspath
    mainClass.set("io.ltr8.tson.rest.jdk.demo.OrderServer")
    args = listOf(project.findProperty("port")?.toString() ?: "8080")
}

tasks.register<JavaExec>("runValidator") {
    group = "application"
    description = "Runs the validator demo -- a page and a service that check a document against a schema."
    classpath = demo.runtimeClasspath
    mainClass.set("io.ltr8.tson.rest.jdk.demo.ValidatorServer")
    // No default: with no -Pport, the demo's own deployment descriptor supplies the port, which is half the
    // point of having one. Passing 8080 here would mean the descriptor's listener never applied.
    args = listOfNotNull(project.findProperty("port")?.toString())
}

// ReadmeTest executes the README's own examples, so the README is an input to this task. Without this,
// Gradle sees no change when it is edited, keeps the task UP-TO-DATE, and a stale claim ships with a green
// build -- which is the exact failure the test exists to prevent.
tasks.named<Test>("test") {
    inputs.file(rootProject.file("README.md"))
        .withPropertyName("readme")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// For the allocation harness: prints the demo runtime classpath so it can be run under JFR by hand.
tasks.register("printDemoClasspath") {
    val cp = demo.runtimeClasspath
    doLast { println(cp.asPath) }
}
