package ingestdynamic.fetch;

import java.net.URI;

/**
 * Decides whether {@link SafeFetcher} may request a URL. It is checked for the first URL and again for every
 * redirect target, so a redirect cannot lead somewhere the policy forbids.
 *
 * <p>S2-T1 ships {@link HttpsOnlyPolicy}. The domain allowlist and the private-network (SSRF) checks of S2-T4
 * plug in here as further policies.
 */
@FunctionalInterface
public interface UrlPolicy {

    /**
     * @throws FetchException if the URL must not be requested; nothing has been sent yet
     */
    void check(URI uri);

    /** Applies this policy, then {@code next}. */
    default UrlPolicy and(UrlPolicy next) {
        return uri -> {
            check(uri);
            next.check(uri);
        };
    }
}
