package com.phonelauncher.auth

import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.Cape
import com.phonelauncher.core.model.SkinProfile
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object Endpoints {
    private const val LIVE = "https://login.live.com"
    const val LIVE_AUTHORIZE = "$LIVE/oauth20_authorize.srf"
    const val LIVE_TOKEN = "$LIVE/oauth20_token.srf"
    private const val MSA = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    const val AUTHORIZE = "$MSA/authorize"
    const val TOKEN = "$MSA/token"
    const val DEVICE_CODE = "$MSA/devicecode"
    const val XBL_AUTH = "https://user.auth.xboxlive.com/user/authenticate"
    const val XSTS_AUTH = "https://xsts.auth.xboxlive.com/xsts/authorize"
    const val MC_LOGIN = "https://api.minecraftservices.com/authentication/login_with_xbox"
    const val MC_ENTITLEMENTS = "https://api.minecraftservices.com/entitlements/mcstore"
    const val MC_PROFILE = "https://api.minecraftservices.com/minecraft/profile"
    const val MC_SKINS = "$MC_PROFILE/skins"
    const val MC_ACTIVE_CAPE = "$MC_PROFILE/capes/active"
    const val MC_ACTIVE_SKIN = "$MC_SKINS/active"

    const val SCOPE = "XboxLive.signin offline_access"
    const val LIVE_SCOPE = "service::user.auth.xboxlive.com::MBI_SSL"
    const val RP_MINECRAFT = "rp://api.minecraftservices.com/"
    const val RP_XBOX = "http://xboxlive.com"
}

@Serializable
internal data class MsaToken(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long = 3600,
) {
    override fun toString() = "MsaToken(<redacted>, hasRefreshToken=${refreshToken != null}, expiresIn=$expiresIn)"
}

@Serializable
internal data class OAuthErrorBody(
    val error: String = "unknown_error",
    @SerialName("error_description") val description: String? = null,
)

/** Minecraft refused the access token (HTTP 401); a fresh one may still work. */
internal class TokenRejected : RuntimeException("HTTP 401")

internal class OAuthException(val code: String, val description: String?) :
    IOException("$code: ${description.orEmpty()}")

@Serializable
internal data class DeviceCodeResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String,
    @SerialName("expires_in") val expiresIn: Long,
    val interval: Long = 5,
)

@Serializable
internal data class XboxClaim(
    val uhs: String? = null,
    val xid: String? = null,
    val gtg: String? = null,
)

@Serializable
internal data class XboxDisplayClaims(val xui: List<XboxClaim> = emptyList())

@Serializable
internal data class XboxTokenResponse(
    @SerialName("Token") val token: String,
    @SerialName("DisplayClaims") val displayClaims: XboxDisplayClaims = XboxDisplayClaims(),
) {
    val userHash: String? get() = displayClaims.xui.firstOrNull()?.uhs
}

@Serializable
internal data class XboxErrorBody(@SerialName("XErr") val xErr: Long? = null)

@Serializable
internal data class MinecraftLoginResponse(
    val username: String,
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long = 86_400,
) {
    override fun toString() = "MinecraftLoginResponse(username=$username, <redacted>, expiresIn=$expiresIn)"
}

@Serializable
internal data class EntitlementItem(val name: String)

@Serializable
internal data class EntitlementsResponse(val items: List<EntitlementItem> = emptyList())

@Serializable
internal data class ProfileSkin(val url: String, val state: String? = null, val variant: String? = null)

@Serializable
internal data class ProfileCape(val id: String, val url: String, val state: String? = null, val alias: String? = null)

@Serializable
internal data class MinecraftProfile(
    val id: String,
    val name: String,
    val skins: List<ProfileSkin> = emptyList(),
    val capes: List<ProfileCape> = emptyList(),
) {
    private val activeSkin: ProfileSkin? get() = skins.firstOrNull { it.state == "ACTIVE" } ?: skins.firstOrNull()
    val activeSkinUrl: String? get() = activeSkin?.url

    fun toSkinProfile() = SkinProfile(
        skinUrl = activeSkinUrl,
        variant = if (activeSkin?.variant.equals("SLIM", ignoreCase = true)) SkinVariant.SLIM else SkinVariant.CLASSIC,
        capes = capes.map { Cape(it.id, it.alias ?: "Cape", it.url) },
        activeCapeId = capes.firstOrNull { it.state == "ACTIVE" }?.id,
    )
}

/**
 * Plain HTTP calls for each sign-in step. Failures are thrown as [AuthError], except OAuth error codes
 * from [pollDeviceCode], which are thrown as [OAuthException].
 */
internal class MicrosoftAuthApi(private val client: OkHttpClient, private val config: MsaConfig) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val jsonType = "application/json".toMediaType()

    private val tokenEndpoint get() = if (config.usesPublicClient) Endpoints.LIVE_TOKEN else Endpoints.TOKEN
    private val scope get() = if (config.usesPublicClient) Endpoints.LIVE_SCOPE else Endpoints.SCOPE

    fun publicAuthorizeUrl(): String =
        Endpoints.LIVE_AUTHORIZE.toHttpUrl().newBuilder()
            .addQueryParameter("client_id", config.effectiveClientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", config.effectiveRedirectUri)
            .addQueryParameter("scope", Endpoints.LIVE_SCOPE)
            .addQueryParameter("prompt", "select_account")
            .build().toString()

    fun authorizeUrl(state: String, challenge: String): String =
        Endpoints.AUTHORIZE.toHttpUrl().newBuilder()
            .addQueryParameter("client_id", config.clientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", config.redirectUri)
            .addQueryParameter("response_mode", "query")
            .addQueryParameter("scope", Endpoints.SCOPE)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("prompt", "select_account")
            .build().toString()

    suspend fun exchangeCode(code: String, verifier: String): MsaToken = msaToken(
        "grant_type" to "authorization_code",
        "code" to code,
        "redirect_uri" to config.effectiveRedirectUri,
        *(if (config.usesPublicClient) emptyArray() else arrayOf("code_verifier" to verifier)),
    )

    suspend fun refresh(refreshToken: String): MsaToken = msaToken(
        "grant_type" to "refresh_token",
        "refresh_token" to refreshToken,
    )

    /** Throws [OAuthException] for OAuth error codes so device-code polling can react to them. */
    suspend fun pollDeviceCode(deviceCode: String): MsaToken = post(
        Endpoints.TOKEN,
        form(
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            "device_code" to deviceCode,
        ),
    ) { response, body ->
        if (!response.isSuccessful) throw oauthError(body)
        json.decodeFromString<MsaToken>(body)
    }

    suspend fun requestDeviceCode(): DeviceCodeResponse =
        post(Endpoints.DEVICE_CODE, form("scope" to Endpoints.SCOPE)) { response, body ->
            if (!response.isSuccessful) throw msaFailure(oauthError(body))
            json.decodeFromString<DeviceCodeResponse>(body)
        }

    suspend fun xboxUserToken(msaAccessToken: String): XboxTokenResponse {
        val payload = buildJsonObject {
            put("Properties", buildJsonObject {
                put("AuthMethod", "RPS")
                put("SiteName", "user.auth.xboxlive.com")
                // Tokens of the public Live client are the ticket as they are; Azure v2 tokens need the "d=" prefix.
                put("RpsTicket", if (config.usesPublicClient) msaAccessToken else "d=$msaAccessToken")
            })
            put("RelyingParty", "http://auth.xboxlive.com")
            put("TokenType", "JWT")
        }
        return postJson(Endpoints.XBL_AUTH, payload) { response, body ->
            if (!response.isSuccessful) throw httpFailure(response.code, "Xbox Live sign-in failed (HTTP ${response.code}). Try again.")
            json.decodeFromString<XboxTokenResponse>(body)
        }
    }

    suspend fun xstsToken(xboxUserToken: String, relyingParty: String): XboxTokenResponse {
        val payload = buildJsonObject {
            put("Properties", buildJsonObject {
                put("SandboxId", "RETAIL")
                put("UserTokens", JsonArray(listOf(JsonPrimitive(xboxUserToken))))
            })
            put("RelyingParty", relyingParty)
            put("TokenType", "JWT")
        }
        return postJson(Endpoints.XSTS_AUTH, payload) { response, body ->
            if (!response.isSuccessful) {
                val xErr = runCatching { json.decodeFromString<XboxErrorBody>(body).xErr }.getOrNull()
                throw XboxErrors.toAuthError(xErr, response.code)
            }
            json.decodeFromString<XboxTokenResponse>(body)
        }
    }

    suspend fun minecraftLogin(userHash: String, xstsToken: String): MinecraftLoginResponse {
        val payload = buildJsonObject { put("identityToken", "XBL3.0 x=$userHash;$xstsToken") }
        return postJson(Endpoints.MC_LOGIN, payload) { response, body ->
            when {
                response.code == 403 -> throw AuthError.AppNotApproved()
                response.code == 429 -> throw AuthError.Other("Too many sign-in tries. Wait a few minutes and try again.", transient = true)
                !response.isSuccessful -> throw httpFailure(response.code, "Minecraft sign-in failed (HTTP ${response.code}). Try again.")
            }
            json.decodeFromString<MinecraftLoginResponse>(body)
        }
    }

    suspend fun entitlements(minecraftToken: String): EntitlementsResponse =
        get(Endpoints.MC_ENTITLEMENTS, minecraftToken) { response, body ->
            if (!response.isSuccessful) throw httpFailure(response.code, "Could not check game ownership (HTTP ${response.code}). Try again.")
            json.decodeFromString<EntitlementsResponse>(body)
        }

    /** Null when the account has no Minecraft profile yet. */
    suspend fun profile(minecraftToken: String): MinecraftProfile? =
        get(Endpoints.MC_PROFILE, minecraftToken) { response, body ->
            when {
                response.code == 404 -> null
                response.code == 401 -> throw TokenRejected()
                response.code == 429 -> throw AuthError.TooManyRequests()
                !response.isSuccessful -> throw httpFailure(response.code, "Could not load your Minecraft profile (HTTP ${response.code}). Try again.")
                else -> json.decodeFromString<MinecraftProfile>(body)
            }
        }

    suspend fun uploadSkin(minecraftToken: String, png: ByteArray, variant: SkinVariant): MinecraftProfile {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("variant", variant.name.lowercase())
            .addFormDataPart("file", "skin.png", png.toRequestBody("image/png".toMediaType()))
            .build()
        return execute(
            authorized(Endpoints.MC_SKINS, minecraftToken).post(body).build(),
            profileChange("Minecraft didn't accept this skin. Use a 64×64 or 64×32 PNG."),
        )
    }

    suspend fun resetSkin(minecraftToken: String): MinecraftProfile =
        execute(authorized(Endpoints.MC_ACTIVE_SKIN, minecraftToken).delete().build(), profileChange("Minecraft didn't reset the skin."))

    suspend fun showCape(minecraftToken: String, capeId: String): MinecraftProfile {
        val payload = buildJsonObject { put("capeId", capeId) }
        return execute(
            authorized(Endpoints.MC_ACTIVE_CAPE, minecraftToken).put(payload.toString().toRequestBody(jsonType)).build(),
            profileChange("Minecraft didn't accept this cape."),
        )
    }

    suspend fun hideCape(minecraftToken: String): MinecraftProfile =
        execute(authorized(Endpoints.MC_ACTIVE_CAPE, minecraftToken).delete().build(), profileChange("Minecraft didn't hide the cape."))

    private fun profileChange(rejected: String): (Response, String) -> MinecraftProfile = { response, body -> when {
        response.code == 400 -> throw AuthError.Other(rejected)
        response.code == 401 -> throw TokenRejected()
        response.code == 429 -> throw AuthError.TooManyRequests()
        !response.isSuccessful -> throw AuthError.Other("Minecraft couldn't save the change (HTTP ${response.code}). Try again.")
        else -> json.decodeFromString<MinecraftProfile>(body)
    } }

    private fun authorized(url: String, bearer: String) =
        Request.Builder().url(url).header("Authorization", "Bearer $bearer").header("Accept", "application/json")

    private suspend fun msaToken(vararg fields: Pair<String, String>): MsaToken =
        post(tokenEndpoint, form(*fields, "scope" to scope)) { response, body ->
            if (isServerTrouble(response.code)) throw httpFailure(response.code, "Microsoft sign-in failed (HTTP ${response.code}). Try again.")
            if (!response.isSuccessful) throw msaFailure(oauthError(body))
            json.decodeFromString<MsaToken>(body)
        }

    private fun isServerTrouble(code: Int) = code == 429 || code >= 500

    private fun httpFailure(code: Int, message: String) = AuthError.Other(message, transient = isServerTrouble(code))

    private fun form(vararg fields: Pair<String, String>): FormBody =
        FormBody.Builder().add("client_id", config.effectiveClientId).apply { fields.forEach { (k, v) -> add(k, v) } }.build()

    private fun oauthError(body: String): OAuthException {
        val parsed = runCatching { json.decodeFromString<OAuthErrorBody>(body) }.getOrDefault(OAuthErrorBody())
        return OAuthException(parsed.error, parsed.description)
    }

    private fun msaFailure(e: OAuthException): AuthError = when (e.code) {
        "access_denied", "authorization_declined" -> AuthError.Cancelled()
        "invalid_grant" -> AuthError.SignInNeeded()
        "invalid_client", "unauthorized_client" ->
            AuthError.Other("The Microsoft client ID is wrong or not set up for this app (${e.code}).")
        else -> AuthError.Other("Microsoft sign-in failed (${e.code}). Try again.")
    }

    private suspend fun <T> post(url: String, body: FormBody, parse: (Response, String) -> T): T =
        execute(Request.Builder().url(url).post(body).header("Accept", "application/json").build(), parse)

    private suspend fun <T> postJson(url: String, payload: JsonObject, parse: (Response, String) -> T): T =
        execute(
            Request.Builder().url(url)
                .post(payload.toString().toRequestBody(jsonType))
                .header("Accept", "application/json")
                .build(),
            parse,
        )

    private suspend fun <T> get(url: String, bearer: String, parse: (Response, String) -> T): T =
        execute(
            Request.Builder().url(url).get()
                .header("Authorization", "Bearer $bearer")
                .header("Accept", "application/json")
                .build(),
            parse,
        )

    private suspend fun <T> execute(request: Request, parse: (Response, String) -> T): T {
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw AuthError.Network(e)
        }
        return response.use {
            val body = try {
                it.body.string()
            } catch (e: IOException) {
                throw AuthError.Network(e)
            }
            try {
                parse(it, body)
            } catch (e: AuthError) {
                throw e
            } catch (e: OAuthException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw AuthError.Other("Got an unexpected answer from ${request.url.host}. Try again later.", transient = true)
            }
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }
    })
}
