package com.syna.app.data

/**
 * Marks a device probe that only runs when the operator supplies arguments.
 *
 * The PQ-08 and PQ-05 probes need a running relay (and, for the PQ-05 downgrade
 * case, the rewriting tap) plus a pinned certificate, so the ordinary
 * instrumented suite excludes them through
 * `testInstrumentationRunnerArguments["notAnnotation"]`. The probe scripts
 * invoke one directly with `am instrument -e class ...`, which bypasses that
 * exclusion. The runner accepts a single annotation name, so both probes share
 * this marker.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class DeviceProbe
