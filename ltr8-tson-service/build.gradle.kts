plugins {
    id("java-library")
}

dependencies {
    // api, not implementation -- this module's public surface hands back tson types directly (Tson on
    // TsonServiceProtocol.join, TypeRef and Namespace throughout the bound records), so a consumer depending on just this
    // module still needs them on its own compile classpath.
    //
    // The version is only consulted when consuming published artifacts (-Ptson.published=true); the included
    // build substitutes each coordinate with the sibling's own project and ignores it.
    api("io.ltr8:tson:${property("tson.version")}")
    // The bind layer, named directly rather than reached through io.ltr8:tson: TsonBindings hands back a
    // DataBindContext, the join a DataExchange, and the bound records carry its @Typename. tson-java's own module, so
    // the no-external-dependency rule holds.
    api("io.ltr8:ltr8-bind:${property("tson.version")}")
    // The standard list, named directly: TsonBindings registers StandardLibraries' scalars. The atom families the join
    // asks for, AtomParsers and AtomType.boundTo, are tson-schema's, reached through io.ltr8:tson. In no signature here,
    // so implementation; tson-java's own module.
    implementation("io.ltr8:tson-atom:${property("tson.version")}")
    // The library of every document this module's own .tn files import is declared by this module: the shop
    // fixtures' shop-types.tn imports numeric.tn for its int32. tson-java's own module.
    testImplementation("io.ltr8:ltr8-tson-numeric:${property("tson.version")}")
}

// io.ltr8.tson.service.internal is exported only to io.ltr8.tson.rest, so it is not documented: what the join shares
// with the HTTP projection's reader is no API. Its sources stay on the source path, so the documented packages that
// import it still resolve.
tasks.javadoc {
    exclude("io/ltr8/tson/service/internal/**")
    (options as StandardJavadocDocletOptions).addStringOption("-source-path", file("src/main/java").path)
}
