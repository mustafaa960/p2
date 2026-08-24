package eu.siacs.p2.apns;

import java.io.File;
import java.util.Map;
import java.util.Optional;
import org.immutables.gson.Gson;
import org.immutables.value.Value;

@Value.Immutable
@Gson.TypeAdapters
public interface ApnsConfiguration {

    String SANDBOX_SUFFIX = "-sandbox";

    /* Certificate based authentication (legacy). Both files are PEM encoded. */

    Optional<String> privateKey();

    Optional<String> certificate();

    /* Token based authentication. The .p8 file downloaded from the Apple Developer portal. */

    Optional<String> key();

    Optional<String> keyId();

    Optional<String> teamId();

    /** Topic (bundle id) for clients that registered via the register-push-apns command. */
    Optional<String> bundleId();

    @Value.Default
    default boolean sandbox() {
        return false;
    }

    /**
     * iOS throttles and frequently drops silent (content-available) pushes. When true - the default
     * - every push is sent as an alert with mutable-content so a Notification Service Extension can
     * fetch and rewrite the message. Set to false to fall back to a background push whenever the
     * XMPP server did not include a message body.
     */
    @Value.Default
    default boolean alertPush() {
        return true;
    }

    /**
     * Maps a push module name to the bundle id it belongs to. Monal (and its forks) never register
     * with the app server; they enable push directly on the user's server with the device token as
     * the node and name the app through a 'pushModule' publish option, e.g.
     *
     * <pre>"modules": {"quicksyProdiOS": "im.quicksy.app"}</pre>
     *
     * The client appends '-sandbox' to that name when the build uses the APNS sandbox, so a single
     * entry covers both environments. An explicit entry for the '-sandbox' name is honoured as well
     * for apps that use a different bundle id there.
     */
    Map<String, String> modules();

    default boolean tokenBased() {
        return key().isPresent() || keyId().isPresent() || teamId().isPresent();
    }

    /** Resolves the 'pushModule' publish option of a direct (Monal style) push. */
    default Optional<ApnsTopic> module(final String name) {
        if (name == null || name.trim().isEmpty()) {
            return Optional.empty();
        }
        final boolean sandbox = name.endsWith(SANDBOX_SUFFIX);
        final String base =
                sandbox ? name.substring(0, name.length() - SANDBOX_SUFFIX.length()) : name;
        final String bundleId =
                modules().containsKey(name) ? modules().get(name) : modules().get(base);
        if (bundleId == null || bundleId.trim().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ApnsTopic(bundleId, sandbox));
    }

    default void validate() {
        if (!bundleId().isPresent() && modules().isEmpty()) {
            throw new IllegalStateException(
                    "Configure apns.bundleId, apns.modules or both; otherwise p2 does not know"
                            + " which app to push to");
        }

        if (tokenBased()) {
            final var keyFile = new File(requireConfigured(key(), "apns.key"));
            if (!keyFile.exists()) {
                throw new IllegalStateException(
                        String.format("%s does not exist", keyFile.getAbsolutePath()));
            }
            requireConfigured(keyId(), "apns.keyId");
            requireConfigured(teamId(), "apns.teamId");
            if (certificate().isPresent() || privateKey().isPresent()) {
                throw new IllegalStateException(
                        "Configure either token based (key, keyId, teamId) or certificate based"
                                + " (certificate, privateKey) APNS authentication; not both");
            }
            return;
        }

        final var certificate = new File(requireConfigured(certificate(), "apns.certificate"));
        if (!certificate.exists()) {
            throw new IllegalStateException(
                    String.format("%s does not exist", certificate.getAbsolutePath()));
        }

        final var privateKey = new File(requireConfigured(privateKey(), "apns.privateKey"));
        if (!privateKey.exists()) {
            throw new IllegalStateException(
                    String.format("%s does not exist", privateKey.getAbsolutePath()));
        }
    }

    static String requireConfigured(final Optional<String> value, final String name) {
        return value.filter(v -> !v.trim().isEmpty())
                .orElseThrow(
                        () ->
                                new IllegalStateException(
                                        String.format("%s has not been configured", name)));
    }
}
