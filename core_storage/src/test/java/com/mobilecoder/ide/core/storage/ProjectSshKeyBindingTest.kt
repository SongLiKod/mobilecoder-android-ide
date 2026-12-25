package com.mobilecoder.ide.core.storage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 项目级 SSH 密钥绑定持久化与项目重命名/按路径查找。 */
class ProjectSshKeyBindingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun repository(): ProjectRepository {
        val dataStore = object : DataStore<Preferences> {
            private val state = MutableStateFlow(emptyPreferences())
            override val data: Flow<Preferences> get() = state
            override suspend fun updateData(
                transform: suspend (t: Preferences) -> Preferences,
            ): Preferences {
                val next = transform(state.value)
                state.value = next
                return next
            }
        }
        val paths = StoragePaths.from(File(tmp.root, "files"), File(tmp.root, "cache"))
        paths.ensure()
        return ProjectRepository(paths = paths, dataStore = dataStore)
    }

    @Test
    fun `绑定密钥写入索引并在重命名后保留`() = runTest {
        val repo = repository()
        val created = repo.create("demo", ProjectTemplate.EMPTY)
        val bound = repo.setSshKey(created.relativePath, "key-a")
        assertEquals("key-a", bound?.sshKeyId)

        val renamed = repo.rename(created.relativePath, "renamed")
        assertEquals("key-a", renamed?.sshKeyId)
        assertEquals("key-a", repo.find("renamed")?.sshKeyId)

        val cleared = repo.setSshKey("renamed", "")
        assertEquals("", cleared?.sshKeyId)
        assertEquals("", repo.list().single().sshKeyId)
    }

    @Test
    fun `按仓库目录规范化路径查找项目`() = runTest {
        val repo = repository()
        val created = repo.create("demo", ProjectTemplate.EMPTY)
        val dir = repo.projectDir(created.relativePath)
        val lookup = repo.findByAbsolutePath(File(dir, ".").path)
        assertEquals(created.relativePath, lookup?.relativePath)
        assertNull(repo.findByAbsolutePath(File(tmp.root, "not-a-project").path))
    }
}
