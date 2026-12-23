package io.ltr8.tson.rest.modulepath;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.SchemaReference;
import io.ltr8.tson.rest.TsonDeploymentSchema;
import io.ltr8.tson.rest.TsonProblemSchema;
import io.ltr8.tson.rest.TsonRestSchema;
import io.ltr8.tson.schema.TsonLibrary;
import io.ltr8.tson.service.TsonServiceSchema;

import java.util.ArrayList;
import java.util.List;

/**
 * Loads every schema the two core modules package into one {@code Tson}, with {@code io.ltr8.tson.rest},
 * {@code io.ltr8.tson.service} and their dependencies on the module path, and exits non-zero if a document cannot be
 * read. The test source sets run on the class path, where a package's resources are open to every reader; on the
 * module path {@code TsonLibrary} reads {@code rest.tn}, {@code problem.tn}, {@code deployment.tn} and {@code
 * service.tn} only through each module's {@code opens ... to io.ltr8.tson.schema}, and this is what holds those lines.
 *
 * <p>The {@code modulePathCheck} task runs it, under {@code check}: this class on the class path, everything else on
 * the module path, so no document has a class-path route to fall back on. It refuses to run if a holder is not in a
 * named module, so the check cannot pass by running somewhere it proves nothing.
 */
public final class ModulePathCheck {

    private ModulePathCheck() {
    }

    /** Loads the libraries; any failure propagates and exits non-zero. */
    public static void main(String[] args) {
        for (Class<?> holder : List.of(TsonServiceSchema.class, TsonProblemSchema.class, TsonRestSchema.class,
                TsonDeploymentSchema.class)) {
            if (!holder.getModule().isNamed()) {
                throw new IllegalStateException(holder.getName() + " is in no named module: the check is not running"
                        + " on the module path");
            }
        }
        List<TsonLibrary> libraries = new ArrayList<>(TsonRestSchema.LIBRARIES);
        libraries.addAll(TsonDeploymentSchema.LIBRARIES);
        Tson tson = Tson.builder().standard().libraries(libraries).build();
        for (String id : List.of(TsonServiceSchema.ID, TsonProblemSchema.ID, TsonRestSchema.ID,
                TsonDeploymentSchema.ID)) {
            if (tson.schemaRegistry().getByCanonicalIdentity(SchemaReference.parse(id).identity()).isEmpty()) {
                throw new IllegalStateException(id + " did not load");
            }
        }
        System.out.println("module path: every packaged schema loads");
    }
}
