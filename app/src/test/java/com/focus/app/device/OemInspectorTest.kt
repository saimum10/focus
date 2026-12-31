package com.focus.app.device

import com.focus.app.domain.ShizukuFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OemInspectorTest {
    @Test
    fun `empty output is shown as nothing found`() {
        val report = OemInspector { _, _ -> "focus-end\n" }.report()
        assertTrue(report.all { it.body == "(nothing found)" })
    }

    @Test
    fun `output without the end marker is a failure`() {
        val report = OemInspector { _, _ -> "Permission denied" }.report()
        assertTrue(report.all { it.body.startsWith("(failed:") })
    }

    @Test
    fun `an unreachable shell is not turned into a report`() {
        val inspector = OemInspector { _, _ -> throw ShellException(ShizukuFailure.ServiceUnavailable, "gone") }
        assertThrows(ShellException::class.java) { inspector.report() }
    }

    @Test
    fun `parent ids are read only for profiles`() {
        val dump = """
            UserInfo{0:Owner:c13} serialNo=0 isPrimary=true
              UserInfo{999:Multiapp:20401030} serialNo=999 isPrimary=false parentId=0
                Type: android.os.usertype.profile.CLONE
        """.trimIndent()
        assertEquals(mapOf(999 to 0), ProfileShell.parseParents(dump))
    }
}
