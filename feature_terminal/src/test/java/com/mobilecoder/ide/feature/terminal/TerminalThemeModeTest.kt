package com.mobilecoder.ide.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEC mode 2031 颜色方案通知：已运行的 TUI（opencode / OpenTUI 等）订阅后
 * 应在主题深浅切换时收到 `CSI ? 997 ; 1|2 n`，而不是停留在启动时的主题。
 */
class TerminalThemeModeTest {

    private fun emulatorWithResponses(): Pair<TerminalEmulator, StringBuilder> {
        val emulator = TerminalEmulator()
        val responses = StringBuilder()
        emulator.onResponse = { responses.append(it) }
        return emulator to responses
    }

    @Test
    fun `启用 2031 时立即上报当前方案且深色切换会再次通知`() {
        val (emulator, responses) = emulatorWithResponses()
        emulator.updateThemeColors(0xE2E8F0.toInt(), 0x0F172A.toInt(), dark = true)

        emulator.feed("\u001b[?2031h")
        assertEquals("\u001b[?997;1n", responses.toString())

        responses.setLength(0)
        emulator.updateThemeColors(0x111827.toInt(), 0xF8FAFC.toInt(), dark = false)
        assertEquals("\u001b[?997;2n", responses.toString())

        responses.setLength(0)
        emulator.updateThemeColors(0xE2E8F0.toInt(), 0x0F172A.toInt(), dark = true)
        assertEquals("\u001b[?997;1n", responses.toString())
    }

    @Test
    fun `浅色当前状态下启用 2031 上报浅色方案`() {
        val (emulator, responses) = emulatorWithResponses()
        emulator.updateThemeColors(0x111827.toInt(), 0xF8FAFC.toInt(), dark = false)

        emulator.feed("\u001b[?2031h")

        assertEquals("\u001b[?997;2n", responses.toString())
    }

    @Test
    fun `关闭 2031 后主题变化不再推送`() {
        val (emulator, responses) = emulatorWithResponses()
        emulator.updateThemeColors(0xE2E8F0.toInt(), 0x0F172A.toInt(), dark = true)
        emulator.feed("\u001b[?2031h")
        responses.setLength(0)

        emulator.feed("\u001b[?2031l")
        emulator.updateThemeColors(0x111827.toInt(), 0xF8FAFC.toInt(), dark = false)

        assertEquals("", responses.toString())
    }

    @Test
    fun `同方案下的主题色变化不重复上报但 OSC 11 应答更新`() {
        val (emulator, responses) = emulatorWithResponses()
        emulator.updateThemeColors(0xE2E8F0.toInt(), 0x0F172A.toInt(), dark = true)
        emulator.feed("\u001b[?2031h")
        responses.setLength(0)

        emulator.updateThemeColors(0xE2E8F0.toInt(), 0x112233.toInt(), dark = true)
        emulator.feed("\u001b]11;?\u0007")

        val text = responses.toString()
        assertFalse("同方案色值变化不应重复推送 997 通知", text.contains("997"))
        assertTrue("OSC 11 应答应使用最新主题底色", text.contains("rgb:1111/2222/3333"))
    }

    @Test
    fun `DECRQM 查询 2031 返回当前设置状态`() {
        val (emulator, responses) = emulatorWithResponses()

        emulator.feed("\u001b[?2031\$p")
        assertEquals("\u001b[?2031;2\$y", responses.toString())

        responses.setLength(0)
        emulator.feed("\u001b[?2031h")
        responses.setLength(0)
        emulator.feed("\u001b[?2031\$p")
        assertEquals("\u001b[?2031;1\$y", responses.toString())
    }
}
