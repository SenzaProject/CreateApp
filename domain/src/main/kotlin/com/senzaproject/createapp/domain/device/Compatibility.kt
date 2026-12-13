package com.senzaproject.createapp.domain.device

object Compatibility {
    /** Daftar alasan APK tidak cocok; kosong berarti tidak ada masalah yang terdeteksi. */
    fun problems(minSdk: Int, deviceSdk: Int, apkAbis: Set<String>, deviceAbis: List<String>): List<String> = buildList {
        if (minSdk > deviceSdk) add("Butuh API $minSdk, perangkat API $deviceSdk.")
        if (apkAbis.isNotEmpty() && apkAbis.none { it in deviceAbis }) {
            add("ABI APK (${apkAbis.joinToString()}) tidak didukung perangkat.")
        }
    }
}
