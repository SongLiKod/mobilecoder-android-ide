package com.mobilecoder.ide.feature.signing

import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SigningKeyGeneratorTest {

    private fun request(
        alias: String = "myapp",
        password: String = "secret123",
        keyBits: Int = 2048,
        validityDays: Int = 10000,
    ) = SigningGenerateRequest(
        name = "测试签名",
        alias = alias,
        password = password,
        validityDays = validityDays,
        keyBits = keyBits,
        cn = "My App",
        ou = "Dev",
        o = "Example",
        l = "Shenzhen",
        st = "Guangdong",
        c = "CN",
    )

    @Test
    fun generateProducesValidPkcs12AndCertificate() {
        val prepared = SigningKeyGenerator.generate(request())
        val bytes = prepared.keystoreBytes
        assertTrue(bytes.isNotEmpty())
        assertEquals("myapp", prepared.certInfo.alias)
        assertEquals(2048, prepared.certInfo.keyBits)
        assertTrue(prepared.certInfo.subjectDn.contains("CN=My App"))
        assertTrue(prepared.certInfo.subjectDn.contains("C=CN"))

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(ByteArrayInputStream(bytes), "secret123".toCharArray())
        assertTrue(ks.containsAlias("myapp"))
        val key = ks.getKey("myapp", "secret123".toCharArray())
        assertNotNull(key)
        val cert = ks.getCertificate("myapp") as java.security.cert.X509Certificate
        cert.verify(cert.publicKey) // 自签签名有效
        assertEquals(prepared.certInfo.notAfter, cert.notAfter.time)
        // 10000 天有效期跨过 2050（Time 必须正确使用 GeneralizedTime）
        assertTrue(cert.notAfter.time > 2_524_608_000_000L)
        assertEquals(
            prepared.certInfo.certSha256,
            java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString(":") { "%02X".format(it) },
        )
    }

    @Test
    fun base64RoundTripRecoversKeystore() {
        val prepared = SigningKeyGenerator.generate(request())
        val b64 = SigningKeyGenerator.base64(prepared.keystoreBytes)
        assertTrue(!b64.contains("\n"))
        assertTrue(Base64.getDecoder().decode(b64).contentEquals(prepared.keystoreBytes))
    }

    @Test
    fun inspectExistingKeystoreAndAliasAutoPick() {
        val prepared = SigningKeyGenerator.generate(request(alias = "release", password = "pass#1234"))
        val inspected = SigningKeyGenerator.inspect(prepared.keystoreBytes, "pass#1234", "")
        assertEquals("release", inspected.certInfo.alias)
        assertEquals(prepared.certInfo.certSha256, inspected.certInfo.certSha256)
        assertEquals(prepared.certInfo.subjectDn, inspected.certInfo.subjectDn)

        try {
            SigningKeyGenerator.inspect(prepared.keystoreBytes, "wrong-password", "release")
            fail("错误密码应抛异常")
        } catch (_: SigningKeyException) {
            // expected
        }
    }

    @Test
    fun invalidInputsAreRejected() {
        val cases = listOf(
            request(alias = "含中文别名"),
            request(alias = "a b"),
            request(password = "123"),
            request(password = "包含中文的密码123"),
        )
        cases.forEach { req ->
            try {
                SigningKeyGenerator.generate(req)
                fail("非法输入应抛异常：$req")
            } catch (_: SigningKeyException) {
                // expected
            }
        }
        try {
            SigningKeyGenerator.generate(request().copy(c = "CHN"))
            fail("国家代码应限制 2 位字母")
        } catch (_: SigningKeyException) {
            // expected
        }
    }

    @Test
    fun keystoreFileNameIsIndependentAndNormalized() {
        assertEquals("flowget-release.jks", SigningKeyGenerator.normalizeFileName("flowget-release", "alias"))
        assertEquals("flowget-release.jks", SigningKeyGenerator.normalizeFileName("", "flowget-release"))
        assertEquals("custom.keystore", SigningKeyGenerator.normalizeFileName("custom.keystore", "alias"))
        assertEquals("my-app.jks", SigningKeyGenerator.normalizeFileName("my app", "alias"))
        assertEquals("alias.jks", SigningKeyGenerator.normalizeFileName("  ../  ", "alias"))

        val prepared = SigningKeyGenerator.generate(request(alias = "flowget-release"))
        val meta = SigningKeyGenerator.newStoredMeta(
            id = "id-1",
            name = "flowget 备注",
            info = prepared.certInfo,
            fileName = "flowget-release.jks",
        )
        assertEquals("flowget-release", meta.alias)
        assertEquals("flowget-release.jks", meta.fileName)
        assertEquals("flowget-release.jks", SigningKeyGenerator.fileNameOf(meta))
    }

    @Test
    fun randomPasswordFitsValidation() {
        val pwd = SigningKeyGenerator.randomPassword()
        assertEquals(pwd, SigningKeyGenerator.validatePassword(pwd))
        assertEquals(20, pwd.length)
    }
}
