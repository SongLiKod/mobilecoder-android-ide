package com.mobilecoder.ide.core.storage

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SshKeyMeta] 激活状态语义：必须参与数据类相等判断，否则仅切换激活密钥时
 * StateFlow 会把新旧列表判等并吞掉发射，UI 停留在旧激活项。
 */
class SshKeyMetaTest {

    private fun meta(isActive: Boolean = false, name: String = "工作密钥") = SshKeyMeta(
        id = "key-1",
        name = name,
        type = SshKeyType.RSA,
        bits = 4096,
        comment = "test",
        username = "git",
        publicKey = "ssh-rsa AAAA",
        fingerprint = "SHA256:test",
        createdAt = 1L,
        hasPassphrase = false,
        isActive = isActive,
    )

    @Test
    fun `isActive 参与数据类相等判断`() {
        assertNotEquals(meta(isActive = false), meta(isActive = true))
    }

    @Test
    fun `copy 保留激活状态`() {
        val renamed = meta(isActive = true).copy(name = "新名称")
        assertTrue(renamed.isActive)
        assertEquals("新名称", renamed.name)
    }

    @Test
    fun `仅激活状态变化时 StateFlow 正常发射`() {
        val flow = MutableStateFlow(listOf(meta(isActive = false)))
        val before = flow.value

        flow.value = listOf(meta(isActive = true))

        assertTrue("StateFlow 不应因 equals 相同而吞掉激活切换", flow.value !== before)
        assertTrue(flow.value.single().isActive)
        assertFalse(before.single().isActive)
    }
}
