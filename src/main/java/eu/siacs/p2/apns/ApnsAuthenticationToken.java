package eu.siacs.p2.apns;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Provider for the JSON Web Token (ES256) APNS uses for token based authentication. Apple rejects
 * tokens older than one hour and refuses to issue more than one token per key every 20 minutes;
 * therefore the token is cached and recreated every 45 minutes.
 */
class ApnsAuthenticationToken {

    private static final long REFRESH_INTERVAL = 45 * 60 * 1000L;

    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

    private final PrivateKey privateKey;
    private final String keyId;
    private final String teamId;

    private String token;
    private long issuedAt;

    ApnsAuthenticationToken(final ApnsConfiguration configuration) {
        this.keyId = ApnsConfiguration.requireConfigured(configuration.keyId(), "apns.keyId");
        this.teamId = ApnsConfiguration.requireConfigured(configuration.teamId(), "apns.teamId");
        this.privateKey =
                readPrivateKey(ApnsConfiguration.requireConfigured(configuration.key(), "apns.key"));
    }

    synchronized String get() {
        final long now = System.currentTimeMillis();
        if (token == null || now - issuedAt >= REFRESH_INTERVAL) {
            token = create(now / 1000L);
            issuedAt = now;
        }
        return token;
    }

    private String create(final long issuedAtSeconds) {
        final String header =
                encode(String.format("{\"alg\":\"ES256\",\"kid\":\"%s\"}", this.keyId));
        final String claims =
                encode(String.format("{\"iss\":\"%s\",\"iat\":%d}", this.teamId, issuedAtSeconds));
        final String payload = header + "." + claims;
        try {
            final Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(this.privateKey);
            signature.update(payload.getBytes(StandardCharsets.US_ASCII));
            final byte[] jose = derToJose(signature.sign());
            return payload + "." + BASE64_URL.encodeToString(jose);
        } catch (final GeneralSecurityException e) {
            throw new IllegalStateException("Unable to sign APNS authentication token", e);
        }
    }

    private static String encode(final String value) {
        return BASE64_URL.encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static PrivateKey readPrivateKey(final String filename) {
        final File file = new File(filename);
        final String base64;
        try (final Stream<String> lines = Files.lines(file.toPath())) {
            base64 =
                    lines.map(String::trim)
                            .filter(line -> !line.startsWith("-----") && !line.isEmpty())
                            .collect(Collectors.joining());
        } catch (final IOException e) {
            throw new IllegalStateException(
                    String.format("Unable to read %s", file.getAbsolutePath()), e);
        }
        try {
            final byte[] encoded = Base64.getDecoder().decode(base64);
            return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(encoded));
        } catch (final GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException(
                    String.format(
                            "%s is not a valid, PKCS#8 encoded APNS key (.p8)",
                            file.getAbsolutePath()),
                    e);
        }
    }

    /**
     * Converts the ASN.1/DER signature produced by SHA256withECDSA into the fixed length R||S
     * representation JWS (and therefore APNS) expects.
     */
    private static byte[] derToJose(final byte[] der) {
        if (der.length < 8 || der[0] != 0x30) {
            throw new IllegalArgumentException("Invalid ECDSA signature format");
        }
        final int offset;
        if (der[1] > 0) {
            offset = 2;
        } else if (der[1] == (byte) 0x81) {
            offset = 3;
        } else {
            throw new IllegalArgumentException("Invalid ECDSA signature format");
        }
        final byte rLength = der[offset + 1];
        int r = rLength;
        while (r > 0 && der[(offset + 2 + rLength) - r] == 0) {
            r--;
        }
        final byte sLength = der[offset + 2 + rLength + 1];
        int s = sLength;
        while (s > 0 && der[(offset + 2 + rLength + 2 + sLength) - s] == 0) {
            s--;
        }
        final int partLength = Math.max(Math.max(r, s), 32);
        final byte[] jose = new byte[2 * partLength];
        System.arraycopy(der, (offset + 2 + rLength) - r, jose, partLength - r, r);
        System.arraycopy(
                der, (offset + 2 + rLength + 2 + sLength) - s, jose, 2 * partLength - s, s);
        return jose;
    }
}
