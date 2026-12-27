package com.u1.slicer.data

import java.io.File
import kotlin.math.abs

/**
 * Machine-readable result report for Po-chan test mode.
 *
 * The report compares the expected NPJOB recipe against what the slicer
 * actually emitted. Any mismatch is a HOLD reason; a previous recipe
 * leaking into the slice (for example TPU values in a PETG job) therefore
 * shows up as an explicit HOLD instead of a silent bad print.
 *
 * Temperature extraction reads executable commands only. Comment lines and
 * the trailing Orca configuration dump (which contains the machine start
 * template, including its 250 C purge text) are never treated as heater
 * commands. An actual elevated startup command still goes through
 * [NightPrintGcodeAudit] and keeps its intentional HOLD/approval gate.
 */
object PochanReport {
    const val SCHEMA = "nightprint-pochan-report/v1"

    data class Actual(
        val material: String?,
        val nozzleMaxC: Int?,
        val bedTempsC: Set<Int>,
        val wallCount: Int?,
        val infillPercent: Double?,
        val supportEnabled: Boolean?,
        val brimMm: Double?,
        val estimatedTimeSeconds: Long?,
        val filamentGrams: Double?,
        val layers: Int,
        val xyBoundsMm: DoubleArray?
    )

    data class Result(
        val jobId: String,
        val verdict: String,
        val holdReasons: List<String>,
        val actual: Actual,
        val gcodeSha256: String,
        val json: String
    ) {
        val passed: Boolean get() = verdict == "PASS"
    }

    fun extractActual(gcode: File): Actual {
        val metadata = mutableMapOf<String, String>()
        val bedTemps = mutableSetOf<Int>()
        var nozzleMax: Int? = null
        var layers = 0
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var sawExtrusion = false

        val metaLine = Regex("""^\s*;\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$""")
        val tempCommand = Regex("""^\s*M(104|109|140|190)(?!\d)""", RegexOption.IGNORE_CASE)
        val tempParam = Regex("""(?:^|\s)S(-?\d+(?:\.\d+)?)(?=\s|$)""", RegexOption.IGNORE_CASE)
        val move = Regex("""^\s*G[01]\b""", RegexOption.IGNORE_CASE)
        val xParam = Regex("""(?:^|\s)X(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        val yParam = Regex("""(?:^|\s)Y(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

        gcode.useLines { lines ->
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.equals(";LAYER_CHANGE", ignoreCase = true)) layers++
                metaLine.matchEntire(line)?.let { match ->
                    val key = match.groupValues[1]
                    // First occurrence wins: the trailing config dump repeats
                    // keys and must not overwrite the header values.
                    if (key !in metadata) metadata[key] = match.groupValues[2]
                }
                // Executable part only: strip comments before command scans.
                val executable = line.substringBefore(';').trim()
                if (executable.isEmpty()) continue
                tempCommand.find(executable)?.let { command ->
                    val target = tempParam.find(executable)?.groupValues?.get(1)?.toDoubleOrNull()
                    if (target != null && target > 0) {
                        when (command.groupValues[1]) {
                            "140", "190" -> bedTemps.add(target.toInt())
                            else -> nozzleMax = maxOf(nozzleMax ?: 0, target.toInt())
                        }
                    }
                }
                if (move.containsMatchIn(executable) && executable.contains(" E", ignoreCase = true)) {
                    val x = xParam.find(executable)?.groupValues?.get(1)?.toDoubleOrNull()
                    val y = yParam.find(executable)?.groupValues?.get(1)?.toDoubleOrNull()
                    if (x != null && y != null) {
                        sawExtrusion = true
                        minX = minOf(minX, x); maxX = maxOf(maxX, x)
                        minY = minOf(minY, y); maxY = maxOf(maxY, y)
                    }
                }
            }
        }

        return Actual(
            material = metadata["filament_type"]?.trim()?.uppercase(),
            nozzleMaxC = nozzleMax,
            bedTempsC = bedTemps,
            wallCount = metadata["wall_loops"]?.toIntOrNull(),
            infillPercent = metadata["sparse_infill_density"]
                ?.removeSuffix("%")?.toDoubleOrNull(),
            supportEnabled = metadata["enable_support"]?.let { it == "1" || it.equals("true", true) },
            brimMm = metadata["brim_width"]?.toDoubleOrNull(),
            estimatedTimeSeconds = parseEstimatedSeconds(metadata),
            filamentGrams = metadata["filament used [g]"]?.toDoubleOrNull()
                ?: extractFilamentGrams(gcode),
            layers = layers,
            xyBoundsMm = if (sawExtrusion) doubleArrayOf(minX, maxX, minY, maxY) else null
        )
    }

    private fun extractFilamentGrams(gcode: File): Double? {
        val pattern = Regex("""filament used \[g\]\s*=\s*(\d+(?:\.\d+)?)""")
        gcode.useLines { lines ->
            for (line in lines) {
                pattern.find(line)?.let { return it.groupValues[1].toDoubleOrNull() }
            }
        }
        return null
    }

    private fun parseEstimatedSeconds(metadata: Map<String, String>): Long? {
        // Orca emits e.g. "; estimated printing time (normal mode) = 2h 26m 28s"
        // which the generic metadata regex cannot key. Scan is done by caller
        // through extractEstimatedSeconds when needed.
        return metadata["estimated_time_seconds"]?.toLongOrNull()
    }

    fun extractEstimatedSeconds(gcode: File): Long? {
        val pattern = Regex(
            """estimated printing time[^=]*=\s*(?:(\d+)h)?\s*(?:(\d+)m)?\s*(?:(\d+)s)?"""
        )
        gcode.useLines { lines ->
            for (line in lines) {
                val m = pattern.find(line) ?: continue
                val h = m.groupValues[1].toLongOrNull() ?: 0
                val min = m.groupValues[2].toLongOrNull() ?: 0
                val s = m.groupValues[3].toLongOrNull() ?: 0
                if (h + min + s > 0) return h * 3600 + min * 60 + s
            }
        }
        return null
    }

    /**
     * Build the report. [audit] and [contract] are the existing safety gates;
     * this layer adds expected-vs-actual recipe comparison on top and never
     * overrides a HOLD from either gate.
     */
    fun build(
        jobId: String,
        appPackage: String,
        appVersion: String,
        inputName: String,
        inputSha256: String,
        expected: NightPrintCode.Preset,
        gcode: File,
        audit: NightPrintGcodeAudit.Report,
        contract: NightPrintRecipeContract.Result
    ): Result {
        val extracted = extractActual(gcode)
        val actual = extracted.copy(
            estimatedTimeSeconds = extracted.estimatedTimeSeconds
                ?: extractEstimatedSeconds(gcode)
        )
        val holds = mutableListOf<String>()
        holds += audit.errors.map { "audit: $it" }
        holds += contract.mismatches.map {
            "recipe: ${it.key} expected ${it.expected}, found ${it.found ?: "MISSING"}"
        }
        if (actual.material != expected.material) {
            holds += "material: expected ${expected.material}, found ${actual.material ?: "MISSING"}"
        }
        if (actual.wallCount != expected.wallCount) {
            holds += "wall_count: expected ${expected.wallCount}, found ${actual.wallCount ?: "MISSING"}"
        }
        val infill = actual.infillPercent
        if (infill == null || abs(infill - expected.infillPercent) > 0.01) {
            holds += "infill_percent: expected ${expected.infillPercent}, found ${infill ?: "MISSING"}"
        }
        if (actual.supportEnabled != expected.support) {
            holds += "support: expected ${expected.support}, found ${actual.supportEnabled ?: "MISSING"}"
        }
        val brim = actual.brimMm
        if (brim == null || abs(brim - expected.brimMm) > 0.01) {
            holds += "brim_mm: expected ${expected.brimMm}, found ${brim ?: "MISSING"}"
        }
        if (actual.layers <= 0) holds += "layers: no LAYER_CHANGE markers found"

        val verdict = if (holds.isEmpty()) "PASS" else "HOLD"
        val gcodeSha = PochanTestLink.sha256Hex(gcode)
        val json = toJson(
            jobId, appPackage, appVersion, inputName, inputSha256,
            expected, actual, gcodeSha, verdict, holds
        )
        return Result(jobId, verdict, holds, actual, gcodeSha, json)
    }

    private fun toJson(
        jobId: String,
        appPackage: String,
        appVersion: String,
        inputName: String,
        inputSha256: String,
        expected: NightPrintCode.Preset,
        actual: Actual,
        gcodeSha256: String,
        verdict: String,
        holds: List<String>
    ): String {
        fun esc(s: String): String = buildString {
            for (c in s) when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        fun num(v: Number?): String = v?.toString() ?: "null"
        val bounds = actual.xyBoundsMm?.joinToString(", ", "[", "]") { "%.2f".format(it) } ?: "null"
        val holdJson = holds.joinToString(", ", "[", "]") { "\"${esc(it)}\"" }
        return """
        {
          "schema": "$SCHEMA",
          "job_id": "${esc(jobId)}",
          "app": {"package": "${esc(appPackage)}", "version": "${esc(appVersion)}"},
          "input": {"name": "${esc(inputName)}", "sha256": "${esc(inputSha256)}", "source": "https"},
          "expected": {"printer": "${esc(expected.printer)}", "material": "${esc(expected.material)}",
            "nozzle_c": ${expected.nozzleC}, "bed_c": ${expected.bedC},
            "wall_count": ${expected.wallCount}, "infill_percent": ${expected.infillPercent},
            "support": ${expected.support}, "brim_mm": ${expected.brimMm}},
          "actual": {"material": ${actual.material?.let { "\"${esc(it)}\"" } ?: "null"},
            "nozzle_max_c": ${num(actual.nozzleMaxC)},
            "bed_temps_c": ${actual.bedTempsC.sorted().joinToString(", ", "[", "]")},
            "wall_count": ${num(actual.wallCount)},
            "infill_percent": ${num(actual.infillPercent)},
            "support_enabled": ${actual.supportEnabled?.toString() ?: "null"},
            "brim_mm": ${num(actual.brimMm)},
            "time_s": ${num(actual.estimatedTimeSeconds)},
            "filament_g": ${num(actual.filamentGrams)},
            "xy_bounds_mm": $bounds,
            "layers": ${actual.layers}},
          "gcode_sha256": "$gcodeSha256",
          "verdict": "$verdict",
          "hold_reasons": $holdJson
        }
        """.trimIndent()
    }
}
