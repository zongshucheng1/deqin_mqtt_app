package com.deqin.inout.host.android

import com.deqin.inout.host.core.DocumentFetcher
import com.deqin.inout.host.core.sha256
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI

/** Resolve only warehouse ticket paths beneath the configured API prefix. Absolute legacy links use the existing origin checks. */
internal fun warehouseLabelUri(apiBase:String, url:String):URI {
    val supplied=URI(url)
    if(supplied.isAbsolute) return supplied
    require(url.matches(Regex("inout/labels/download/[A-Za-z0-9_-]{43}"))) { "INVALID_LABEL_PATH" }
    val base=URI(apiBase.trimEnd('/') + "/")
    require(isAllowedBackendBase(base)) { "INVALID_LABEL_API_BASE" }
    return base.resolve(supplied)
}

/** File URLs are short-lived capabilities. Never log them or attach API Authorization. */
class VerifiedDocumentFetcher(allowedOrigins: Set<String>,private val allowConfiguredHttp:Boolean=false,
                              private val apiBase:String?=null) : DocumentFetcher {
    private val normalizedOrigins=allowedOrigins.map { candidate -> val uri=URI(candidate)
        require((uri.scheme=="https" || (allowConfiguredHttp && uri.scheme=="http")) && uri.host!=null && uri.rawUserInfo==null)
        "${uri.scheme}://${uri.host.lowercase()}:${if(uri.port<0) (if(uri.scheme=="https") 443 else 80) else uri.port}" }.toSet()
    override fun fetch(url: String, expectedSha256: String): ByteArray {
        require(expectedSha256.matches(Regex("[a-fA-F0-9]{64}")))
        val apiTicket = apiBase!=null && !URI(url).isAbsolute
        val uri = if(apiBase!=null) warehouseLabelUri(apiBase,url) else URI(url)
        require((uri.scheme == "https" || ((apiTicket || allowConfiguredHttp) && uri.scheme=="http")) && uri.host!=null && uri.rawUserInfo == null && uri.fragment == null) { "HTTPS_LABEL_URL_REQUIRED" }
        val origin = "${uri.scheme}://${uri.host.lowercase()}:${if (uri.port < 0) (if(uri.scheme=="https") 443 else 80) else uri.port}"
        require(apiTicket || origin in normalizedOrigins) { "UNAPPROVED_FILE_ORIGIN" }
        val connection = uri.toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false; connection.connectTimeout = 10_000; connection.readTimeout = 20_000
        try {
            check(connection.responseCode == 200) { "LABEL_DOWNLOAD_HTTP_${connection.responseCode}" }
            require(connection.contentLengthLong <= 16 * 1024 * 1024) { "LABEL_TOO_LARGE" }
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { input -> val buffer = ByteArray(8192); while(true) { val n = input.read(buffer); if(n < 0) break
                require(bytes.size() + n <= 16 * 1024 * 1024); bytes.write(buffer,0,n) } }
            return bytes.toByteArray().also { require(sha256(it).equals(expectedSha256,true)) { "LABEL_SHA256_MISMATCH" } }
        } finally { connection.disconnect() }
    }
}
