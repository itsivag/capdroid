package com.android.modules.expresslog;

/** Stands in for the table of metric names that Android's build generates: telemetry is not recorded. */
final class MetricIds {
    static final int METRIC_TYPE_COUNTER = 1;
    static final int METRIC_TYPE_HISTOGRAM = 2;
    static final int METRIC_TYPE_COUNTER_WITH_UID = 3;
    static final int METRIC_TYPE_HISTOGRAM_WITH_UID = 4;
    static final long INVALID_METRIC_ID = 0;

    static long getMetricIdHash(String name, int type) {
        return INVALID_METRIC_ID;
    }
}
