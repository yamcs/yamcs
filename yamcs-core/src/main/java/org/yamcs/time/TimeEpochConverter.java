package org.yamcs.time;

import org.yamcs.YConfiguration;
import org.yamcs.utils.TimeEncoding;

/**
 * Converts between Yamcs instants and milliseconds from a configured epoch.
 * <p>
 * The epoch is configured with the following options:
 *
 * <pre>
 * epoch: CUSTOM
 * epochUTC: 1970-01-01T00:00:00Z
 * timeIncludesLeapSeconds: false
 * </pre>
 *
 * {@code epoch} can be one of TAI, J2000, UNIX, GPS (default), CUSTOM or NONE. NONE means that the time has no known
 * epoch and has to be converted by a time correlation service.
 * <p>
 * If CUSTOM is specified, the {@code epochUTC} has to be used to specify the UTC time which is used as an epoch (UTC is
 * used here loosely because strictly speaking UTC has been only introduced in 1972 so it does not make sense for the
 * times before). The time is interpreted as delta from {@code epochUTC}.
 * <p>
 * If {@code timeIncludesLeapSeconds} is {@code true} (default), the delta time is considered as having the leap seconds
 * included (practically it is the real time that passed). It is only used if the epoch is CUSTOM.
 * <p>
 * TAI, J2000 and GPS have the leap seconds included, UNIX does not. The example above is equivalent with
 * {@code epoch: UNIX}.
 *
 * @param epoch
 *            the epoch; {@link Epoch#NONE} is accepted but no conversion is possible with it
 * @param customEpoch
 *            only used if the epoch is CUSTOM: a Yamcs instant if {@code customEpochIncludeLeapSecond} is true,
 *            otherwise a unix time in milliseconds
 * @param customEpochIncludeLeapSecond
 *            only used if the epoch is CUSTOM: whether the time from the epoch includes the leap seconds
 */
public record TimeEpochConverter(Epoch epoch, long customEpoch, boolean customEpochIncludeLeapSecond) {

    public enum Epoch {
        TAI, J2000, UNIX, GPS, CUSTOM, NONE
    }

    public static TimeEpochConverter fromConfig(YConfiguration config) {
        Epoch epoch = config.getEnum("epoch", Epoch.class, Epoch.GPS);
        if (epoch != Epoch.CUSTOM) {
            return new TimeEpochConverter(epoch, 0, false);
        }
        boolean includeLeapSeconds = config.getBoolean("timeIncludesLeapSeconds", true);
        long customEpoch = TimeEncoding.parse(config.getString("epochUTC"));
        if (!includeLeapSeconds) {
            customEpoch = TimeEncoding.toUnixMillisec(customEpoch);
        }
        return new TimeEpochConverter(epoch, customEpoch, includeLeapSeconds);
    }

    /**
     * Converts milliseconds from the epoch to a Yamcs instant
     */
    public long toInstant(long t) {
        return switch (epoch) {
        case GPS -> TimeEncoding.fromGpsMillisec(t);
        case J2000 -> TimeEncoding.fromJ2000Millisec(t);
        case TAI -> TimeEncoding.fromTaiMillisec(t);
        case UNIX -> TimeEncoding.fromUnixMillisec(t);
        case CUSTOM -> customEpochIncludeLeapSecond ? customEpoch + t
                : TimeEncoding.fromUnixMillisec(customEpoch + t);
        case NONE -> throw new IllegalStateException("Cannot convert time without an epoch");
        };
    }

    /**
     * Converts a Yamcs instant to milliseconds from the epoch
     */
    public long fromInstant(long instant) {
        return switch (epoch) {
        case GPS -> TimeEncoding.toGpsTimeMillisec(instant);
        case J2000 -> TimeEncoding.toJ2000Millisec(instant);
        case TAI -> TimeEncoding.toTaiMillisec(instant);
        case UNIX -> TimeEncoding.toUnixMillisec(instant);
        case CUSTOM -> customEpochIncludeLeapSecond ? instant - customEpoch
                : TimeEncoding.toUnixMillisec(instant) - customEpoch;
        case NONE -> throw new IllegalStateException("Cannot convert time without an epoch");
        };
    }
}
