package com.mobilecoder.ide.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TerminalTaskStore] 纯逻辑：归一化、追加上限、上下移 / 删除 / 已发送边界、JSON 编解码与旧格式兼容。
 */
class TerminalTaskStoreTest {

    private fun task(text: String, sent: Boolean = false) = TerminalTask(text, sent)

    // ---------------- normalizeTask ----------------

    @Test
    fun `normalizeTask 保留多行与首尾空白只剥回车`() {
        assertEquals("  git status  ", TerminalTaskStore.normalizeTask("  git status  "))
        assertEquals("echo a\necho b", TerminalTaskStore.normalizeTask("echo a\r\necho b"))
        assertEquals("ab", TerminalTaskStore.normalizeTask("a\rb\r")) // 孤立 CR 直接剥掉（与输入框一致）
    }

    @Test
    fun `normalizeTask 空白返回 null`() {
        assertNull(TerminalTaskStore.normalizeTask(""))
        assertNull(TerminalTaskStore.normalizeTask("   \t "))
        assertNull(TerminalTaskStore.normalizeTask("\n\n"))
    }

    @Test
    fun `normalizeTask 超长截到单条上限`() {
        val long = "x".repeat(TerminalTaskStore.MAX_TASK_LENGTH + 50)
        val normalized = TerminalTaskStore.normalizeTask(long)
        assertNotNull(normalized)
        assertEquals(TerminalTaskStore.MAX_TASK_LENGTH, normalized?.length)
    }

    // ---------------- addTask / removeAt ----------------

    @Test
    fun `addTask 按追加顺序保留内容并拒绝空白`() {
        var tasks = emptyList<TerminalTask>()
        tasks = TerminalTaskStore.addTask(tasks, "git status") ?: tasks
        tasks = TerminalTaskStore.addTask(tasks, "echo a\necho b") ?: tasks

        assertEquals(listOf(task("git status"), task("echo a\necho b")), tasks)

        assertNull(TerminalTaskStore.addTask(tasks, "   "))
        assertNull(TerminalTaskStore.addTask(tasks, ""))
    }

    @Test
    fun `addTask 达到最大条数后拒绝新增`() {
        val full = List(TerminalTaskStore.MAX_TASKS) { task("cmd $it") }

        assertNotNull(TerminalTaskStore.addTask(full.dropLast(1), "last"))
        assertNull(TerminalTaskStore.addTask(full, "one more"))
    }

    @Test
    fun `removeAt 删除指定下标且越界原样返回`() {
        val tasks = listOf(task("a"), task("b"), task("c"))

        assertEquals(listOf(task("a"), task("c")), TerminalTaskStore.removeAt(tasks, 1))
        assertSame(tasks, TerminalTaskStore.removeAt(tasks, -1))
        assertSame(tasks, TerminalTaskStore.removeAt(tasks, 3))
    }

    // ---------------- moveUp / moveDown ----------------

    @Test
    fun `moveUp 相邻交换且首位越界不动`() {
        val tasks = listOf(task("a"), task("b"), task("c"))

        assertEquals(listOf(task("a"), task("c"), task("b")), TerminalTaskStore.moveUp(tasks, 2))
        assertSame(tasks, TerminalTaskStore.moveUp(tasks, 0))
        assertSame(tasks, TerminalTaskStore.moveUp(tasks, 3))
        assertSame(tasks, TerminalTaskStore.moveUp(tasks, -1))
    }

    @Test
    fun `moveDown 相邻交换且末位越界不动`() {
        val tasks = listOf(task("a"), task("b"), task("c"))

        assertEquals(listOf(task("b"), task("a"), task("c")), TerminalTaskStore.moveDown(tasks, 0))
        assertSame(tasks, TerminalTaskStore.moveDown(tasks, 2))
        assertSame(tasks, TerminalTaskStore.moveDown(tasks, 3))
        assertSame(tasks, TerminalTaskStore.moveDown(tasks, -1))
    }

    // ---------------- markSent ----------------

    @Test
    fun `markSent 只标记目标下标且越界或重复标记原样返回`() {
        val tasks = listOf(task("a"), task("b", sent = true), task("c"))

        assertEquals(listOf(task("a", sent = true), task("b", sent = true), task("c")), TerminalTaskStore.markSent(tasks, 0))
        assertSame(tasks, TerminalTaskStore.markSent(tasks, 1))
        assertSame(tasks, TerminalTaskStore.markSent(tasks, -1))
        assertSame(tasks, TerminalTaskStore.markSent(tasks, 3))
    }

    // ---------------- 持久化 JSON ----------------

    @Test
    fun `projectKey 去首尾空白与末尾斜杠`() {
        assertEquals("/tmp/project", TerminalTaskStore.projectKey("  /tmp/project/  "))
        assertEquals("/tmp/project", TerminalTaskStore.projectKey("/tmp/project"))
    }

    @Test
    fun `encode 与 parse 往返保持项目内顺序与已发送标记`() {
        val original = mapOf(
            " /p/a/ " to listOf(task("git status"), task("echo a\necho b", sent = true)),
            "/p/b" to listOf(task("cmd")),
        )

        val encoded = TerminalTaskStore.encode(original)
        val parsed = TerminalTaskStore.parse(encoded)

        assertEquals(
            mapOf(
                "/p/a" to listOf(task("git status"), task("echo a\necho b", sent = true)),
                "/p/b" to listOf(task("cmd")),
            ),
            parsed,
        )
    }

    @Test
    fun `parse 兼容旧版纯字符串数组`() {
        val raw = """{ "/old": ["git status", "echo hi"] }"""
        assertEquals(
            listOf(task("git status"), task("echo hi")),
            TerminalTaskStore.parse(raw)["/old"],
        )
    }

    @Test
    fun `parse 空串或坏数据返回空表`() {
        assertTrue(TerminalTaskStore.parse("").isEmpty())
        assertTrue(TerminalTaskStore.parse("not json").isEmpty())
        assertTrue(TerminalTaskStore.parse("[]").isEmpty())
    }

    @Test
    fun `parse 与 encode 剔除非法项并截断上限`() {
        val raw = """
            {
              "/p": ["ok", "", "   ", 123, "two", {"text": "obj", "sent": true}, {"sent": true}],
              " /q/ ": ["a"],
              "/empty": [],
              "/over": [${(0 until 120).joinToString(",") { "\"c$it\"" }}]
            }
        """.trimIndent()

        val parsed = TerminalTaskStore.parse(raw)

        assertEquals(listOf(task("ok"), task("two"), task("obj", sent = true)), parsed["/p"])
        assertEquals(listOf(task("a")), parsed["/q"])
        assertNull(parsed["/empty"])
        assertEquals(TerminalTaskStore.MAX_TASKS, parsed["/over"]?.size)

        val encoded = TerminalTaskStore.encode(mapOf("/skip" to emptyList<TerminalTask>(), "" to listOf(task("x"))))
        assertTrue(TerminalTaskStore.parse(encoded).isEmpty())
    }
}
