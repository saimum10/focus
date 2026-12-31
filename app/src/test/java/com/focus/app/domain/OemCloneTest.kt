package com.focus.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OemCloneTest {
    private val byPackage = mapOf("a" to listOf("a/1"), "b" to listOf("b/1", "b/2"))

    private fun find(bulk: () -> List<String>, packages: List<String> = listOf("a", "b", "c")) =
        cloneActivities(packages, bulk, { byPackage[it] ?: emptyList() }, { it })

    @Test
    fun `bulk and per package results are joined without duplicates`() {
        assertEquals(listOf("a/1", "d/1", "b/1", "b/2"), find({ listOf("a/1", "d/1") }))
    }

    @Test
    fun `an empty bulk list is filled package by package`() {
        assertEquals(listOf("a/1", "b/1", "b/2"), find({ emptyList() }))
    }

    @Test
    fun `a refused package is skipped`() {
        val found = cloneActivities(
            listOf("x", "a"),
            { emptyList<String>() },
            { if (it == "x") throw SecurityException() else byPackage.getValue(it) },
            { it },
        )
        assertEquals(listOf("a/1"), found)
    }

    @Test
    fun `a refusal with nothing found is not reported as an empty profile`() {
        assertThrows(SecurityException::class.java) { find({ throw SecurityException() }, emptyList()) }
    }
}
