package io.ltr8.tson.rest.experiment.instance;

/** The abstract {@code instance.object}: an object a deployment serves at a concrete path, named by its kind. */
public sealed interface ListedObject permits ListedResource, ListedDocument, UntaggedResource {
}
