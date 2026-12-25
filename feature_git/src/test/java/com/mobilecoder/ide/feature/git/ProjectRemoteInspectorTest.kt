package com.mobilecoder.ide.feature.git

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [ProjectRemoteInspector]：远程协议分类与 `.git/config` 解析。 */
class ProjectRemoteInspectorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `protocolOf 区分 SSH HTTPS 本地与未知协议`() {
        assertEquals(ProjectRemoteProtocol.SSH, ProjectRemoteInspector.protocolOf("git@github.com:user/repo.git"))
        assertEquals(ProjectRemoteProtocol.SSH, ProjectRemoteInspector.protocolOf("ssh://git@server/repo.git"))
        assertEquals(ProjectRemoteProtocol.HTTPS, ProjectRemoteInspector.protocolOf("https://github.com/user/repo.git"))
        assertEquals(ProjectRemoteProtocol.HTTPS, ProjectRemoteInspector.protocolOf("http://example.com/repo.git"))
        assertEquals(ProjectRemoteProtocol.LOCAL, ProjectRemoteInspector.protocolOf("/tmp/repo.git"))
        assertEquals(ProjectRemoteProtocol.LOCAL, ProjectRemoteInspector.protocolOf("file:///tmp/repo.git"))
        assertEquals(ProjectRemoteProtocol.OTHER, ProjectRemoteInspector.protocolOf("weird://host/repo"))
        assertEquals(ProjectRemoteProtocol.NONE, ProjectRemoteInspector.protocolOf(null))
        assertEquals(ProjectRemoteProtocol.NONE, ProjectRemoteInspector.protocolOf("   "))
    }

    @Test
    fun `parseRemoteUrl 优先 origin 否则取首个远程`() {
        val config = """
            [core]
                bare = false
            [remote "upstream"]
                url = https://github.com/up/repo.git
            [remote "origin"]
                url = git@github.com:me/repo.git
                fetch = +refs/heads/*:refs/remotes/origin/*
        """.trimIndent()
        assertEquals("git@github.com:me/repo.git", ProjectRemoteInspector.parseRemoteUrl(config))

        val noOrigin = """
            [remote "fork"]
                url = https://example.com/fork.git
            [branch "main"]
                remote = fork
        """.trimIndent()
        assertEquals("https://example.com/fork.git", ProjectRemoteInspector.parseRemoteUrl(noOrigin))
        assertNull(ProjectRemoteInspector.parseRemoteUrl("[core]\n\tbare = false"))
    }

    @Test
    fun `inspect 读取项目 git config 并识别协议`() {
        val httpsDir = tmp.newFolder("https-project")
        File(httpsDir, ".git").mkdirs()
        File(httpsDir, ".git/config").writeText(
            """
                [remote "origin"]
                    url = https://github.com/user/repo.git
            """.trimIndent(),
        )
        val https = ProjectRemoteInspector.inspect(httpsDir)
        assertEquals(ProjectRemoteProtocol.HTTPS, https.protocol)
        assertEquals("https://github.com/user/repo.git", https.url)

        val sshDir = tmp.newFolder("ssh-project")
        File(sshDir, ".git").mkdirs()
        File(sshDir, ".git/config").writeText(
            """
                [remote "origin"]
                    url = git@github.com:user/repo.git
            """.trimIndent(),
        )
        assertEquals(ProjectRemoteProtocol.SSH, ProjectRemoteInspector.inspect(sshDir).protocol)

        val plainDir = tmp.newFolder("plain-project")
        assertEquals(ProjectRemoteProtocol.NONE, ProjectRemoteInspector.inspect(plainDir).protocol)
    }
}
