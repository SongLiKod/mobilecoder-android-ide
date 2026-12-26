package com.mobilecoder.ide.feature.signing

import com.mobilecoder.ide.core.storage.SigningKeyMeta
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateKey
import java.util.Base64
import java.util.Date
import java.util.Locale
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.Extensions
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator

internal class SigningKeyException(message: String) : Exception(message)

/** 生成请求（界面表单 / 控制器共用）。 */
data class SigningGenerateRequest(
    val name: String,
    val alias: String,
    val password: String,
    /** keystore 文件名（可留空，默认取别名 + .jks）。 */
    val fileName: String = "",
    val validityDays: Int = 10000,
    val keyBits: Int = 2048,
    val cn: String,
    val ou: String = "",
    val o: String = "",
    val l: String = "",
    val st: String = "",
    val c: String = "",
)

/** 证书可展示 / 可索引的信息。 */
data class SigningCertInfo(
    val alias: String,
    val algorithm: String,
    val keyBits: Int,
    val validityDays: Int,
    val subjectDn: String,
    val notBefore: Long,
    val notAfter: Long,
    val certSha256: String,
    val certSha1: String,
)

/** 生成 / 导入的产物：keystore 字节仅内存持有，由存储层加密落盘。 */
data class PreparedSigningKey(
    val keystoreBytes: ByteArray,
    val certInfo: SigningCertInfo,
)

/**
 * 纯 JVM 的 Android 签名生成器：不依赖 JDK/proot。
 *
 * - RSA 2048/4096 密钥对；
 * - 自签 X.509 v3 证书（SHA256withRSA，BasicConstraints CA=false + KeyUsage digitalSignature）；
 * - 打包为 PKCS12 keystore（`.jks` 扩展名，JDK 17 / Gradle / apksigner 按内容识别）；
 * - Base64 为单行标准编码（与 CI 的 `base64 --decode` 对应）。
 */
internal object SigningKeyGenerator {

    private const val SIG_OID = "1.2.840.113549.1.1.11" // sha256WithRSAEncryption
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private val ALIAS_REGEX = Regex("[A-Za-z0-9._-]{1,64}")
    private val COUNTRY_REGEX = Regex("[A-Za-z]{2}")
    private val FILE_NAME_INVALID = Regex("[\\\\/:*?\"<>|\\s]+")
    private val KEYSTORE_EXTENSIONS = listOf(".jks", ".keystore", ".p12", ".pfx")

    /** 归一化 keystore 文件名：去非法字符/空白、保底名、补扩展名，与别名独立。 */
    fun normalizeFileName(raw: String, fallbackBase: String): String {
        fun clean(value: String): String = value.trim()
            .replace(FILE_NAME_INVALID, "-")
            .trim('-', '.')
        var name = clean(raw).ifBlank { clean(fallbackBase) }.ifBlank { "keystore" }
        if (KEYSTORE_EXTENSIONS.none { name.endsWith(it, ignoreCase = true) }) {
            name = "$name.jks"
        }
        if (name.length > 80) {
            val dot = name.lastIndexOf('.')
            val ext = if (dot > 0) name.substring(dot) else ""
            name = name.take(maxOf(1, 80 - ext.length)) + ext
        }
        return name
    }

    /** 读取元信息对应的 keystore 文件名；旧数据缺 fileName 时按备注/别名推导。 */
    fun fileNameOf(meta: SigningKeyMeta): String =
        normalizeFileName(meta.fileName, meta.name.ifBlank { meta.alias })

    fun validateAlias(alias: String): String {
        val v = alias.trim()
        if (!ALIAS_REGEX.matches(v)) {
            throw SigningKeyException("别名只能包含字母、数字、点、下划线和短横线（1-64 位）")
        }
        return v
    }

    fun validatePassword(password: String): String {
        if (password.length < 6) throw SigningKeyException("密码至少 6 位")
        if (password.length > 128) throw SigningKeyException("密码过长（最多 128 位）")
        if (password.any { it.code < 0x21 || it.code > 0x7E }) {
            throw SigningKeyException("密码仅支持 ASCII 可见字符（不含空格），避免 CI / keytool 兼容问题")
        }
        return password
    }

    fun randomPassword(length: Int = 20): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#%^*-_=+"
        val random = SecureRandom()
        return (1..length).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    fun generate(request: SigningGenerateRequest): PreparedSigningKey {
        val name = request.name.trim()
        if (name.isEmpty()) throw SigningKeyException("请填写证书名称")
        val alias = validateAlias(request.alias)
        val password = validatePassword(request.password)
        val cn = request.cn.trim()
        if (cn.isEmpty()) throw SigningKeyException("请填写证书名称 CN")
        if (request.validityDays !in 1..36500) throw SigningKeyException("有效期需在 1-36500 天之间")
        if (request.keyBits !in listOf(2048, 4096)) throw SigningKeyException("密钥长度仅支持 2048 / 4096")
        val c = request.c.trim()
        if (c.isNotEmpty() && !COUNTRY_REGEX.matches(c)) {
            throw SigningKeyException("国家代码需为 2 位字母（如 CN）")
        }

        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(request.keyBits, SecureRandom())
        }.generateKeyPair()

        val startAt = System.currentTimeMillis() - DAY_MS
        val notBefore = Date(startAt)
        val notAfter = Date(startAt + request.validityDays * DAY_MS)
        val cert = buildSelfSignedCertificate(
            keyPair.private as RSAPrivateKey,
            keyPair.public.encoded,
            alias = alias,
            cn = cn,
            ou = request.ou.trim(),
            o = request.o.trim(),
            l = request.l.trim(),
            st = request.st.trim(),
            c = c,
            notBefore = notBefore,
            notAfter = notAfter,
        )
        val info = infoOf(cert, alias, request.keyBits, request.validityDays)
        val bytes = writePkcs12(alias, keyPair.private, password, cert)
        return PreparedSigningKey(bytes, info)
    }

    /** 解析并校验已有 keystore（PKCS12 / 兼容系统支持的 JKS）。 */
    fun inspect(bytes: ByteArray, storePassword: String, aliasHint: String): PreparedSigningKey {
        val password = validatePassword(storePassword)
        val keyStore = loadAnyType(bytes, password)
            ?: throw SigningKeyException("无法读取 keystore：密码错误、文件损坏或格式不受支持（需 PKCS12）")
        val alias = aliasHint.trim().takeIf { it.isNotEmpty() }
            ?: keyStore.aliases().asSequence().firstOrNull { keyStore.isKeyEntry(it) }
            ?: throw SigningKeyException("keystore 中没有私钥条目")
        if (!keyStore.containsAlias(alias)) throw SigningKeyException("未找到别名：$alias")
        val key = runCatching { keyStore.getKey(alias, password.toCharArray()) }.getOrNull() as? PrivateKey
            ?: throw SigningKeyException("别名 $alias 的私钥无法读取：请确认密码（keyPassword 需与 storePassword 一致）")
        val cert = keyStore.getCertificate(alias) as? X509Certificate
            ?: throw SigningKeyException("别名 $alias 没有 X.509 证书")
        val bits = (key as? RSAPrivateKey)?.modulus?.bitLength() ?: 2048
        val alg = if (key.algorithm.equals("RSA", true)) "RSA" else key.algorithm
        val validityDays = ((cert.notAfter.time - cert.notBefore.time) / DAY_MS).toInt().coerceAtLeast(1)
        return PreparedSigningKey(
            keystoreBytes = bytes,
            certInfo = infoOf(cert, alias, bits, validityDays, algorithm = alg),
        )
    }

    fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun toMeta(id: String, name: String, prepared: PreparedSigningKey, fileName: String = ""): SigningKeyMeta {
        val i = prepared.certInfo
        return SigningKeyMeta(
            id = id,
            name = name.trim().ifBlank { i.alias },
            fileName = normalizeFileName(fileName, i.alias),
            alias = i.alias,
            algorithm = i.algorithm,
            keyBits = i.keyBits,
            validityDays = i.validityDays,
            subjectDn = i.subjectDn,
            createdAt = System.currentTimeMillis(),
            notBefore = i.notBefore,
            notAfter = i.notAfter,
            certSha256 = i.certSha256,
            certSha1 = i.certSha1,
        )
    }

    fun newStoredMeta(
        id: String,
        name: String,
        info: SigningCertInfo,
        fileName: String = "",
    ): SigningKeyMeta = SigningKeyMeta(
        id = id,
        name = name.trim().ifBlank { info.alias },
        fileName = normalizeFileName(fileName, info.alias),
        alias = info.alias,
        algorithm = info.algorithm,
        keyBits = info.keyBits,
        validityDays = info.validityDays,
        subjectDn = info.subjectDn,
        createdAt = System.currentTimeMillis(),
        notBefore = info.notBefore,
        notAfter = info.notAfter,
        certSha256 = info.certSha256,
        certSha1 = info.certSha1,
    )

    // ------------------------------------------------------------------

    private fun buildSelfSignedCertificate(
        privateKey: PrivateKey,
        publicKeySpki: ByteArray,
        alias: String,
        cn: String,
        ou: String,
        o: String,
        l: String,
        st: String,
        c: String,
        notBefore: Date,
        notAfter: Date,
    ): X509Certificate {
        val subjectBuilder = X500NameBuilder(BCStyle.INSTANCE)
        subjectBuilder.addRDN(BCStyle.CN, cn)
        if (ou.isNotEmpty()) subjectBuilder.addRDN(BCStyle.OU, ou)
        if (o.isNotEmpty()) subjectBuilder.addRDN(BCStyle.O, o)
        if (l.isNotEmpty()) subjectBuilder.addRDN(BCStyle.L, l)
        if (st.isNotEmpty()) subjectBuilder.addRDN(BCStyle.ST, st)
        if (c.isNotEmpty()) subjectBuilder.addRDN(BCStyle.C, c.uppercase(Locale.ROOT))
        val subject = subjectBuilder.build()

        val algId = AlgorithmIdentifier(ASN1ObjectIdentifier(SIG_OID), DERNull.INSTANCE)
        val extensions = Extensions(
            arrayOf(
                Extension(Extension.basicConstraints, true, BasicConstraints(false).encoded),
                Extension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature).encoded),
            ),
        )
        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)))
            setIssuer(subject)
            setSubject(subject)
            setStartDate(Time(notBefore, Locale.ROOT))
            setEndDate(Time(notAfter, Locale.ROOT))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(publicKeySpki))
            setSignature(algId)
            setExtensions(extensions)
        }.generateTBSCertificate()

        val tbsBytes = tbs.getEncoded("DER")
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(privateKey)
        signer.update(tbsBytes)
        val signature = signer.sign()
        val certDer = DERSequence(
            arrayOf(tbs, algId, DERBitString(signature)),
        ).getEncoded("DER")
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun infoOf(
        cert: X509Certificate,
        alias: String,
        keyBits: Int,
        validityDays: Int,
        algorithm: String = "RSA",
    ): SigningCertInfo = SigningCertInfo(
        alias = alias,
        algorithm = algorithm,
        keyBits = keyBits,
        validityDays = validityDays,
        subjectDn = cert.subjectX500Principal.name,
        notBefore = cert.notBefore.time,
        notAfter = cert.notAfter.time,
        certSha256 = fingerprint(cert.encoded, "SHA-256"),
        certSha1 = fingerprint(cert.encoded, "SHA-1"),
    )

    private fun writePkcs12(
        alias: String,
        privateKey: PrivateKey,
        password: String,
        cert: X509Certificate,
    ): ByteArray {
        val chars = password.toCharArray()
        val keyStore = KeyStore.getInstance("PKCS12")
        keyStore.load(null, null)
        keyStore.setKeyEntry(alias, privateKey, chars, arrayOf(cert))
        val out = ByteArrayOutputStream()
        keyStore.store(out, chars)
        return out.toByteArray()
    }

    private fun loadAnyType(bytes: ByteArray, password: String): KeyStore? {
        val chars = password.toCharArray()
        for (type in listOf("PKCS12", "JKS")) {
            val loaded = runCatching {
                KeyStore.getInstance(type).also { it.load(ByteArrayInputStream(bytes), chars) }
            }.getOrNull()
            if (loaded != null) return loaded
        }
        return null
    }

    private fun fingerprint(der: ByteArray, algorithm: String): String =
        MessageDigest.getInstance(algorithm).digest(der)
            .joinToString(":") { "%02X".format(it) }
}
