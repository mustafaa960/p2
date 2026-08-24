package eu.siacs.p2.apns;

import com.google.common.base.Strings;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.GsonBuilder;
import eu.siacs.p2.PushService;
import eu.siacs.p2.TargetDeviceNotFoundException;
import eu.siacs.p2.pojo.Target;
import eu.siacs.p2.util.TrustManager;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Locale;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;
import okhttp3.OkHttpClient;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import retrofit2.Call;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

public class ApnsPushService implements PushService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApnsPushService.class);

    private static final String BASE_URL = "https://api.push.apple.com";

    private static final String SANDBOX_BASE_URL = "https://api.sandbox.push.apple.com";

    private final ApnsHttpInterface production;

    private final ApnsHttpInterface sandbox;

    private final ApnsConfiguration configuration;

    private final ApnsAuthenticationToken authenticationToken;

    public ApnsPushService(final ApnsConfiguration configuration) {
        this.configuration = configuration;
        final GsonBuilder gsonBuilder = new GsonBuilder();
        gsonBuilder.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_DASHES);

        // pushes are executed on the thread that processes the stanza, so a stalled connection to
        // Apple must never be able to hold that thread indefinitely
        final OkHttpClient.Builder okHttpBuilder =
                new OkHttpClient.Builder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .writeTimeout(Duration.ofSeconds(10))
                        .readTimeout(Duration.ofSeconds(15))
                        .callTimeout(Duration.ofSeconds(30));

        if (configuration.tokenBased()) {
            this.authenticationToken = new ApnsAuthenticationToken(configuration);
            LOGGER.info(
                    "APNS configured with token based authentication (team={}, key={})",
                    configuration.teamId().orElse(null),
                    configuration.keyId().orElse(null));
        } else {
            this.authenticationToken = null;
            final SSLContext sslContext;
            try {
                sslContext = SSLContext.getInstance("TLSv1.2");
                sslContext.init(
                        new KeyManager[] {new ClientCertificateKeyManager(configuration)},
                        null,
                        null);
            } catch (NoSuchAlgorithmException | KeyManagementException e) {
                throw new AssertionError(e);
            }
            final X509TrustManager trustManager = TrustManager.getDefault();
            if (trustManager == null) {
                throw new AssertionError("Unable to find default trust manager");
            }
            okHttpBuilder.sslSocketFactory(sslContext.getSocketFactory(), trustManager);
            LOGGER.info("APNS configured with certificate based authentication");
            if (configuration.modules().size() > 1) {
                LOGGER.warn(
                        "More than one push module is configured, but a client certificate is only"
                            + " valid for the app it was issued for. Use token based authentication"
                            + " (apns.key) to serve multiple apps");
            }
        }

        final OkHttpClient okHttpClient = okHttpBuilder.build();
        this.production = create(okHttpClient, gsonBuilder, BASE_URL);
        this.sandbox = create(okHttpClient, gsonBuilder, SANDBOX_BASE_URL);

        if (!configuration.modules().isEmpty()) {
            LOGGER.info("APNS push modules: {}", configuration.modules());
        }
    }

    private static ApnsHttpInterface create(
            final OkHttpClient okHttpClient, final GsonBuilder gsonBuilder, final String baseUrl) {
        return new Retrofit.Builder()
                .baseUrl(baseUrl)
                .addConverterFactory(GsonConverterFactory.create(gsonBuilder.create()))
                .client(okHttpClient)
                .build()
                .create(ApnsHttpInterface.class);
    }

    /** Push to a device that registered with the register-push-apns command. */
    @Override
    public boolean push(final Target target, final boolean highPriority)
            throws TargetDeviceNotFoundException {
        final String bundleId = configuration.bundleId().orElse(null);
        if (Strings.isNullOrEmpty(bundleId)) {
            LOGGER.error(
                    "apns.bundleId is not configured; can not push to a device registered with"
                            + " register-push-apns");
            return false;
        }
        final String channel =
                Strings.isNullOrEmpty(target.getChannel()) ? null : target.getChannel();
        return push(
                target.getToken(),
                new ApnsTopic(bundleId, configuration.sandbox()),
                highPriority,
                target.getDevice(),
                channel);
    }

    /**
     * Push to a device that enabled push directly on its own server, without registering here. The
     * node of such a push is the APNS device token; topic and environment come from the push
     * module the client named.
     */
    public boolean push(final String token, final ApnsTopic topic, final boolean highPriority)
            throws TargetDeviceNotFoundException {
        return push(token, topic, highPriority, null, null);
    }

    private boolean push(
            final String token,
            final ApnsTopic topic,
            final boolean highPriority,
            final String account,
            final String channel)
            throws TargetDeviceNotFoundException {
        // an alert push is the only kind of push iOS delivers reliably; a background push is only
        // used when the operator explicitly opted out of alert pushes and the server did not
        // include a message body
        final boolean alert = configuration.alertPush() || highPriority;

        final String authorization =
                this.authenticationToken == null
                        ? null
                        : "bearer " + this.authenticationToken.get();

        final ApnsHttpInterface httpInterface = topic.sandbox() ? this.sandbox : this.production;

        LOGGER.info("attempt {} push to APNS {}", alert ? "alert" : "background", topic);
        try {
            final Call<Void> call;
            if (alert) {
                call =
                        httpInterface.sendAlert(
                                token,
                                topic.bundleId(),
                                authorization,
                                Notification.createAlert(account, channel));
            } else {
                call =
                        httpInterface.sendBackground(
                                token,
                                topic.bundleId(),
                                authorization,
                                Notification.createContentAvailable(account, channel));
            }
            final Response<Void> response = call.execute();
            if (response.isSuccessful()) {
                LOGGER.info("push to APNS was successful");
                return true;
            }
            final ResponseBody errorBody = response.errorBody();
            final String errorBodyString = errorBody == null ? null : errorBody.string();
            if (isDeviceTokenRejected(response.code(), errorBodyString)) {
                LOGGER.info(
                        "APNS rejected the device token (code={}, body={})",
                        response.code(),
                        errorBodyString);
                throw new TargetDeviceNotFoundException(
                        new IllegalStateException(
                                String.format(
                                        "APNS rejected the device token: %s", errorBodyString)));
            }
            LOGGER.warn(
                    "push to APNS failed with response code={}, body={}",
                    response.code(),
                    errorBodyString);
        } catch (final TargetDeviceNotFoundException e) {
            throw e;
        } catch (final Exception e) {
            LOGGER.warn("push to APNS failed", e);
            return false;
        }

        return false;
    }

    private static boolean isDeviceTokenRejected(final int code, final String body) {
        if (code == 410) {
            // Unregistered - the device token is no longer active for the topic
            return true;
        }
        if (code != 400 || body == null) {
            return false;
        }
        final String reason = body.toLowerCase(Locale.ROOT);
        return reason.contains("baddevicetoken") || reason.contains("devicetokennotfortopic");
    }
}
