package io.ltr8.tson.http.experiment.instance;

import java.util.Map;

/** {@code instance.listing}: what one running deployment serves, its objects by concrete path, bound as a {@code Map}. */
public record Listing(Map<String, ListedObject> objects) {
}
