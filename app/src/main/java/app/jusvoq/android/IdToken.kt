package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** Who signed in, taken only from a token that passed every check. */
internal class Identity(val subject: String, val email: String)

/** Full OpenID Connect check of OpenAI's ID token. Any doubt is a refusal, and no part of the token is ever reported. */
internal object IdToken {
    private const val SKEW_SECONDS = 30L

    fun verify(token: String, jwks: String, clientId: String, nonce: String, nowSeconds: Long): Identity? =
        runCatching { check(token, jwks, clientId, nonce, nowSeconds) }.getOrNull()

    private fun check(token: String, jwks: String, clientId: String, nonce: String, now: Long): Identity? {
        val pieces = token.split('.')
        if (pieces.size != 3) return null
        val header = json(pieces[0])
        val kid = header.opt("kid") as? String
        // One algorithm. Accepting the header's choice is how "none" and key confusion attacks work.
        if (header.opt("alg") != "RS256" || kid.isNullOrBlank() || header.has("crit")) return null
        val signed = Signature.getInstance("SHA256withRSA").run {
            initVerify(key(jwks, kid) ?: return null)
            update("${pieces[0]}.${pieces[1]}".toByteArray(Charsets.US_ASCII))
            verify(decode(pieces[2]))
        }
        if (!signed) return null

        val claims = json(pieces[1])
        val audience = when (val aud = claims.opt("aud")) {
            is String -> listOf(aud)
            is JSONArray -> (0 until aud.length()).map { aud.opt(it) as? String ?: return null }
            else -> return null
        }
        val party = claims.opt("azp")
        val expires = (claims.opt("exp") as? Number)?.toLong() ?: return null
        val sentNonce = claims.opt("nonce") as? String ?: return null
        val subject = claims.opt("sub") as? String
        return when {
            claims.opt("iss") != OpenAiAuth.ISSUER -> null
            clientId !in audience || (audience.size > 1 && party != clientId) -> null
            party != null && party != clientId -> null
            expires <= now - SKEW_SECONDS -> null
            !sameSecret(sentNonce, nonce) -> null
            subject.isNullOrBlank() -> null
            else -> Identity(subject, (claims.opt("email") as? String).orEmpty())
        }
    }

    private fun key(jwks: String, kid: String): RSAPublicKey? {
        val keys = JSONObject(jwks).getJSONArray("keys")
        val match = (0 until keys.length()).mapNotNull(keys::optJSONObject).filter { it.opt("kid") == kid }.singleOrNull() ?: return null
        if (match.opt("kty") != "RSA" || (match.has("alg") && match.opt("alg") != "RS256") ||
            (match.has("use") && match.opt("use") != "sig")) return null
        val modulus = BigInteger(1, decode(match.getString("n")))
        if (modulus.bitLength() < 2048) return null
        val spec = RSAPublicKeySpec(modulus, BigInteger(1, decode(match.getString("e"))))
        return KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
    }

    private fun decode(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
    private fun json(s: String) = modelObject(String(decode(s), Charsets.UTF_8))
}

/** Compares without telling, by timing, how much of a guess was right. */
internal fun sameSecret(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
