package com.syna.app.data

/**
 * Marks a device probe that only runs when the operator supplies arguments.
 *
 * The PQ-08 probe needs a running relay and a pinned certificate, so the
 * ordinary instrumented suite excludes it through
 * `testInstrumentationRunnerArguments["notAnnotation"]`. The probe script invokes
 * the test directly with `am instrument -e class ...`, which bypasses that
 * exclusion, so the same class still runs when it is asked for.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class Pq08DeviceProbe
