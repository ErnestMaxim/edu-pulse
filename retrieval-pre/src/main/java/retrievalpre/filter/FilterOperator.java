package retrievalpre.filter;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** The comparison operators a URL filter may name. */
public enum FilterOperator {
    EQ, NE, IN, GT, GTE, LT, LTE;

    /** The spelling used in URLs and configuration, for example {@code gte}. */
    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<FilterOperator> fromToken(String token) {
        return Arrays.stream(values()).filter(o -> o.token().equals(token)).findFirst();
    }
}
