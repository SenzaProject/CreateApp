package com.senzaproject.createapp.domain.device

import org.junit.Assert.assertEquals
import org.junit.Test

class CompatibilityTest {
    private val abis = listOf("arm64-v8a")

    @Test fun compatible() = assertEquals(0, Compatibility.problems(26, 36, emptySet(), abis).size)

    @Test fun incompatible() = assertEquals(2, Compatibility.problems(37, 36, setOf("x86"), abis).size)
}
