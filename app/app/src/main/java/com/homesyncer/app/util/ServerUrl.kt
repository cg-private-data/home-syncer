package com.homesyncer.app.util

import java.net.URI

object ServerUrl {
    /**
     * Accepts host:port or a full http(s) URL and returns a normalized base URL
     * with no trailing slash. Rejects other schemes, credentials, paths, queries
     * and fragments because the app appends API paths directly to this value.
     */
    fun normalize(raw: String): String? {
        var value = raw.trim()
        if (value.isEmpty()) return null
        val hasScheme = value.contains("://")
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) {
            if (hasScheme) return null
            value = "http://$value"
        }
        val uri = try {
            URI(value)
        } catch (e: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        if (uri.userInfo != null || uri.query != null || uri.fragment != null) return null
        if (!uri.path.isNullOrEmpty() && uri.path != "/") return null
        return value.trimEnd('/')
    }

    fun host(url: String): String {
        val normalized = normalize(url) ?: url.trim()
        return normalized.substringAfter("://").substringBefore("/").trimEnd('/')
    }

    fun isOnionHost(host: String?): Boolean =
        host != null && host.endsWith(".onion", ignoreCase = true)

    fun isOnion(url: String): Boolean {
        val normalized = normalize(url) ?: return false
        return try {
            isOnionHost(URI(normalized).host)
        } catch (e: Exception) {
            false
        }
    }

    fun displayName(url: String, defaultUrl: String): String =
        if (normalize(url) == normalize(defaultUrl)) "Home PC" else host(url)
}
