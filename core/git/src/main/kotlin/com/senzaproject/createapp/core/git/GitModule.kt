package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.domain.module.ModuleInfo
import com.senzaproject.createapp.domain.module.ModuleStatus

/**
 * Modul Git/GitHub (Tahap 9): operasi Git lewat JGit, REST API GitHub, dan penyimpanan token.
 * Status IN_PROGRESS sampai CI hijau dan uji perangkat di docs/TAHAP-9.md lulus.
 */
object GitModule {
    val info = ModuleInfo(
        id = ":core:git",
        name = "Git",
        plannedStage = 9,
        status = ModuleStatus.IN_PROGRESS,
    )
}
