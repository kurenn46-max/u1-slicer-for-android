package com.u1.slicer.data

/**
 * A1 mini material profiles for Po-chan jobs.
 *
 * Each profile carries its evidence level. Values marked VERIFIED come from
 * a sliced/audited job on the CEO's A1 mini workflow; MAKER values are the
 * filament maker's published range midpoint; ESTIMATE values still need a
 * supervised calibration print. Nothing here silently becomes a print
 * command: profiles only produce an NPJOB recipe plus composer overrides,
 * and the existing audit/contract gates still decide PASS/HOLD.
 */
object PochanProfiles {

    enum class Evidence { VERIFIED, MAKER, ESTIMATE }

    data class Profile(
        val id: String,
        val displayName: String,
        val preset: NightPrintCode.Preset,
        /** Composer overrides beyond NIGHTPRINT-SETTINGS/V1 keys. */
        val extraOverrides: Map<String, Any>,
        val rationale: String,
        val evidence: Evidence,
        val unverified: List<String>
    )

    /**
     * SUNLU PETG, strength parts (line winder V3 class).
     * Verified by QA4 slice + audit 2026-12-27: 2h26m28s, 37.18 g,
     * centred placement, actual nozzle peak 235 C.
     */
    val SUNLU_PETG_STRENGTH = Profile(
        id = "sunlu-petg-strength",
        displayName = "SUNLU PETG 強度部品 (A1 mini)",
        preset = NightPrintCode.Preset(
            printer = "BAMBU_A1_MINI", material = "PETG",
            nozzleC = 235, bedC = 70,
            printMmS = 45f, travelMmS = 200f, firstLayerMmS = 20f,
            retractMm = 0.8f, retractMmS = 30f,
            layerMm = 0.20f, wallCount = 5,
            infillPercent = 30f, infillMmS = 80,
            support = false, brimMm = 3f
        ),
        extraOverrides = linkedMapOf(
            "filament_max_volumetric_speed" to listOf("9"),
            "filament_flow_ratio" to listOf("0.98"),
            "default_acceleration" to "4000",
            "outer_wall_acceleration" to "2500",
            "inner_wall_acceleration" to "5000",
            "top_surface_acceleration" to "3000",
            "initial_layer_acceleration" to "800",
            "inner_wall_speed" to "70",
            "internal_solid_infill_speed" to "60",
            "top_surface_speed" to "45",
            "bridge_speed" to "40",
            "gap_infill_speed" to "60",
            "sparse_infill_pattern" to "gyroid",
            "top_shell_layers" to "4",
            "bottom_shell_layers" to "4",
            "seam_position" to "aligned"
        ),
        rationale = "5 walls + 30% gyroid + local solid modifiers for torque parts; " +
            "support-free to protect thread surfaces; 235/70 proven in QA4 audit.",
        evidence = Evidence.VERIFIED,
        unverified = listOf(
            "実印刷での層間強度・破断トルク",
            "SUNLU PETG正確な製品名と乾燥状態による差",
            "圧力アドバンス最適値（未校正のため未設定）",
            "ファン曲線最適値（既定値のまま）"
        )
    )

    /**
     * eSUN TPU 95A, general flexible parts.
     * Based on TEST03 / rod-cap workflow values (225/50, flow cap 2).
     */
    val ESUN_TPU95A = Profile(
        id = "esun-tpu95a",
        displayName = "eSUN TPU 95A (A1 mini)",
        preset = NightPrintCode.Preset(
            printer = "BAMBU_A1_MINI", material = "TPU",
            nozzleC = 225, bedC = 50,
            printMmS = 30f, travelMmS = 150f, firstLayerMmS = 20f,
            retractMm = 0.5f, retractMmS = 25f,
            layerMm = 0.20f, wallCount = 2,
            infillPercent = 15f, infillMmS = 25,
            support = false, brimMm = 0f
        ),
        extraOverrides = linkedMapOf(
            "filament_max_volumetric_speed" to listOf("2"),
            "default_acceleration" to "2000",
            "outer_wall_acceleration" to "1000",
            "inner_wall_acceleration" to "2000",
            "fan_min_speed" to listOf("80"),
            "fan_max_speed" to listOf("100"),
            "sparse_infill_pattern" to "gyroid",
            "seam_position" to "aligned"
        ),
        rationale = "Low flow cap and slow speeds for flexible filament feeding; " +
            "values follow the TEST03 recipe that QA4 was qualified with.",
        evidence = Evidence.VERIFIED,
        unverified = listOf(
            "実機印刷での定着・糸引き・寸法",
            "開始250Cパージの材料適合（監査の承認ゲート対象）",
            "圧力アドバンス最適値（未校正のため未設定）"
        )
    )

    /**
     * SUNLU TPU 95A. No audited job yet in this workflow; starts from the
     * eSUN values and must be calibrated under CEO supervision.
     */
    val SUNLU_TPU95A = Profile(
        id = "sunlu-tpu95a",
        displayName = "SUNLU TPU 95A (A1 mini)",
        // TEST01/GAFF evidence: 225/50, flow cap 2, actual retraction 0.8/30.
        preset = ESUN_TPU95A.preset.copy(retractMm = 0.8f, retractMmS = 30f),
        extraOverrides = ESUN_TPU95A.extraOverrides,
        rationale = "225 C at 30 mm/s is the locally audited combination; " +
            "maker high-speed band is not adopted without flow recalibration.",
        evidence = Evidence.VERIFIED,
        unverified = listOf(
            "メーカー推奨温度範囲との照合",
            "実機印刷での定着・糸引き・寸法",
            "流量上限2mm3/sの妥当性"
        )
    )

    val ALL: List<Profile> = listOf(SUNLU_PETG_STRENGTH, ESUN_TPU95A, SUNLU_TPU95A)

    fun byId(id: String): Profile? = ALL.firstOrNull { it.id == id }
}
