package io.ltr8.tson.rest.schema.deployment;

import io.ltr8.bind.annotation.Field;
import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.policy.ProcessorPolicy;
import io.ltr8.tson.policy.schema.Processor;

import java.util.List;
import java.util.Optional;

/**
 * How one instance is configured: {@code deployment.tn}'s {@code deployment.descriptor}, which {@code
 * TsonDeploymentSchema.read} reads from source text the caller hands it.
 *
 * <p>The third artifact kind, beside a schema (what a document must be) and an API description (what an
 * endpoint offers). {@code deployment.tn} carries the argument for why the [TSON-DATA] §8.2 policies can
 * live in neither of the other two, and {@code policy.tn} is the policy's vocabulary. A descriptor states a {@code
 * policy.processor}, complete, read into {@code ltr8-tson-policy}'s {@link Processor}, which its library binds, and
 * {@link #profile} publishes the policy in force in the same shape. Every type {@code deployment.tn} declares is a
 * member of its one root map, {@code deployment}: a descriptor's root is {@code !deployment.descriptor { … }} and the
 * profile is a {@code deployment.acceptance_profile}.
 *
 * <p><b>No document may name a descriptor, and a server never publishes one.</b> {@link #profile} is what a
 * counterparty gets, and it is derived.
 *
 * <p><b>A stated policy is applied exactly as written; an absent one is not a permissive one.</b> There are no
 * partial overrides falling back to the library's defaults: a default is the library's to move, and a security
 * setting whose effect shifts under an upgrade with no diff to the descriptor is the silent relaxation §8.2
 * exists to prevent. A descriptor stating no policy leaves the library's defaults alone — Highly Restrictive
 * over declared names, unrestricted over values — rather than overwriting them with a guess.
 *
 * <p><b>The policy is converted by {@link Processor#toPolicy()}</b>, so what it caps and refuses is that method's: a
 * limit past what this processor holds is capped at the most it holds, a script name is read against UAX #24 in any
 * of its aliases and cases, and a stated {@code unicode_data_version} is forced, the policy judged by that version's
 * tables, where one left out is the runtime's. The record holds the policy as written; the profile states it as
 * converted, each script by its long alias.
 */
@Typename(name = "deployment.descriptor")
public record TsonDeployment(String name, Optional<Listener> listener, Optional<Processor> policy,
                             @Field("schema_hosts") List<String> schemaHosts) {

    /**
     * An optional list a document omits arrives as {@code null}, and the binder does not normalise it — the
     * convention upstream follows is that the record does. The policy is converted here too, so a descriptor whose
     * policy {@link Processor#toPolicy()} refuses stops the read: a typo in a security setting halts the process
     * rather than being carried as a policy quietly missing a script.
     *
     * @throws IllegalArgumentException if the policy names a Unicode data version this processor carries no tables
     *                                  for, or a script that is none
     */
    public TsonDeployment {
        schemaHosts = schemaHosts == null ? List.of() : List.copyOf(schemaHosts);
        policy.ifPresent(Processor::toPolicy);
    }

    /** Where this instance listens. Absent members leave the caller's own defaults alone. */
    @Typename(name = "deployment.listener")
    public record Listener(Optional<String> host, Optional<Integer> port) {
    }

    /**
     * What a counterparty may see — the policy in force, and nothing about what this deployment trusts.
     *
     * <p><b>A hint, not the authority.</b> It can be cached and a policy can change under it; only the
     * refusal a request actually receives says what applied to that request, which is where §8.2 puts it.
     */
    @Typename(name = "deployment.acceptance_profile")
    public record AcceptanceProfile(String name, Processor policy) {
    }

    /** The processor policy this descriptor states, or empty to leave the library's defaults alone. */
    public Optional<ProcessorPolicy> processorPolicy() {
        return policy.map(Processor::toPolicy);
    }

    /**
     * {@code config} with this descriptor's policy applied, whole — or handed back unchanged where it states
     * none, since an absent policy and a permissive one are different postures and only one was asked for.
     */
    public ProcessorConfig applyTo(ProcessorConfig config) {
        return processorPolicy().map(config::withProcessorPolicy).orElse(config);
    }

    /**
     * What to publish: this deployment's name and {@code inForce}, the policy the processor it configures
     * actually enforces — {@code tson.processorPolicy()}, or {@code applyTo(config).processorPolicy()} before
     * one is built.
     *
     * <p><b>Derived from what is enforced, not copied from the descriptor</b>: a descriptor stating no policy
     * still publishes the library's defaults, a client needs no library's defaults to know what applies, and
     * what is published cannot disagree with what refuses a request.
     *
     * <p>{@code schema_hosts} and {@code listener} are dropped: which origins this deployment trusts is
     * nobody else's business, and where it listens is something a counterparty already knows. The limits are
     * kept, inside {@code policy}: a 413 says a document went past a bound, and a sender that read the bound
     * first never writes past it.
     */
    public AcceptanceProfile profile(ProcessorPolicy inForce) {
        return new AcceptanceProfile(name, Processor.from(inForce));
    }
}
