package com.senzaproject.createapp.domain.analyzer

import com.senzaproject.createapp.domain.builder.BuildIssue
import com.senzaproject.createapp.domain.builder.IssueSeverity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrorAnalyzerTest {
    private fun issue(message: String, line: Int) = BuildIssue(IssueSeverity.ERROR, message, "A.kt", line)

    @Test fun addsImportAfterPackage() {
        val fix = ErrorAnalyzer.propose("A.kt", "package a\nval m = Modifier", issue("Unresolved reference 'Modifier'.", 2))
        assertEquals("package a\nimport androidx.compose.ui.Modifier\nval m = Modifier", fix?.newContent)
    }

    @Test fun rejectsStaleLine() {
        assertNull(ErrorAnalyzer.propose("A.kt", "package a\nval m = 1", issue("Unresolved reference: Modifier", 2)))
    }

    @Test fun addsSemicolon() {
        val fix = ErrorAnalyzer.propose("A.java", "int a = 1", issue("';' expected", 1))
        assertEquals("int a = 1;", fix?.newContent)
    }
}
