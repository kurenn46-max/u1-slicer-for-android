package com.u1.slicer.data

import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

/**
 * Po-chan test-mode deep link.
 *
 * Format:
 *   pochan-purin://slice?url=<https URL>&sha256=<64 hex>&name=<label>&mode=slice_only
 *
 * Safety contract:
 * - slice_only is the only accepted mode. There is no print/upload parameter.
 * - The job URL must be https, without user-info. Redirects must be re-checked
 *   by the downloader with [requireHttpsUrl] before following them.
 * - A SHA-256 of the downloaded package is mandatory and verified before the
 *   package is handed to the NPJOB parser.
 * - Parsing never downloads, slices, or touches a printer. The caller must
 *   show a CEO confirmation screen before any network access.
 */
object PochanTestLink {
    const val SCHEME = "pochan-purin"
    const val LEGACY_SCHEME = "nightprint-pochan"
    const val HOST = "slice"
    const val MODE_SLICE_ONLY = "slice_only"
    const val MAX_PACKAGE_BYTES: Long = 50L * 1024 * 1024

    data class Request(
        val url: String,
        val sha256: String,
        val name: String,
        val mode: String = MODE_SLICE_ONLY
    ) {
        /** Short fingerprint for the confirmation screen. */
        val sha256Short: String get() = sha256.take(12)
        val sourceHost: String get() = URI(url).host ?: ""
    }

    private val allowedKeys = setOf("url", "sha256", "name", "mode")
    private val sha256Pattern = Regex("^[0-9a-f]{64}$")

    fun parse(raw: String): Request {
        require(raw.length in 1..4096) { "Link length must be 1..4096" }
        val uri = try {
            URI(raw.trim())
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed Po-chan test link", e)
        }
        require(uri.scheme == SCHEME || uri.scheme == LEGACY_SCHEME) { "Unsupported scheme: ${uri.scheme}" }
        require(uri.host == HOST) { "Unsupported host: ${uri.host}" }
        require(uri.userInfo == null) { "User-info is not allowed in test link" }
        require(uri.fragment == null) { "Fragment is not allowed in test link" }

        val params = linkedMapOf<String, String>()
        val query = uri.rawQuery ?: throw IllegalArgumentException("Missing query parameters")
        for (pair in query.split('&')) {
            require(pair.isNotEmpty()) { "Empty query parameter" }
            val eq = pair.indexOf('=')
            require(eq > 0) { "Invalid query parameter: $pair" }
            val key = decode(pair.substring(0, eq))
            val value = decode(pair.substring(eq + 1))
            require(key in allowedKeys) { "Unsupported parameter: $key" }
            require(value.isNotEmpty()) { "Blank parameter: $key" }
            require(params.putIfAbsent(key, value) == null) { "Duplicate parameter: $key" }
        }

        val mode = params["mode"] ?: MODE_SLICE_ONLY
        require(mode == MODE_SLICE_ONLY) { "Only mode=slice_only is allowed" }

        val url = params["url"] ?: throw IllegalArgumentException("Missing url parameter")
        requireHttpsUrl(url)

        val sha = (params["sha256"] ?: throw IllegalArgumentException("Missing sha256 parameter"))
            .lowercase()
        require(sha256Pattern.matches(sha)) { "sha256 must be 64 lowercase hex characters" }

        val name = sanitizeName(params["name"] ?: "NIGHT PRINT job")
        return Request(url = url, sha256 = sha, name = name, mode = mode)
    }

    /**
     * Parse a link pasted by the CEO (chat apps may not deliver custom
     * schemes). Accepts the bare link or surrounding text containing one
     * pochan-purin:// / nightprint-pochan:// link; the extracted link goes
     * through the exact same validation as a deep link.
     */
    fun parsePasted(text: String): Request {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "リンクを貼り付けてください" }
        val start = listOf("$SCHEME://", "$LEGACY_SCHEME://")
            .map { trimmed.indexOf(it) }.filter { it >= 0 }.minOrNull()
            ?: throw IllegalArgumentException("pochan-purin:// のリンクが見つかりません")
        val candidate = trimmed.substring(start)
            .takeWhile { !it.isWhitespace() }
            .trimEnd(')', ']', '}', '>', '"', '\'', '。', '、')
        return parse(candidate)
    }

    /** Reject anything that is not a plain https URL. Used for redirects too. */
    fun requireHttpsUrl(url: String) {
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed job URL", e)
        }
        require(uri.scheme == "https") { "Job URL must be https" }
        require(!uri.host.isNullOrBlank()) { "Job URL must have a host" }
        require(uri.userInfo == null) { "Job URL must not contain credentials" }
    }

    fun sanitizeName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\p{Cntrl}/\\\\]"), " ")
            .replace(Regex("\\s+"), " ")
            .take(80)
            .trim()
        return cleaned.ifEmpty { "NIGHT PRINT job" }
    }

    fun sha256Hex(file: File): String = file.inputStream().use { sha256Hex(it) }

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= MAX_PACKAGE_BYTES) { "Package exceeds 50 MB limit" }
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Verify a downloaded package before it reaches the NPJOB parser. */
    fun verifyPackage(file: File, request: Request) {
        require(file.isFile && file.length() in 1..MAX_PACKAGE_BYTES) {
            "Package size must be 1..$MAX_PACKAGE_BYTES bytes"
        }
        val actual = sha256Hex(file)
        require(actual == request.sha256) {
            "SHA-256 mismatch: expected ${request.sha256Short}…, got ${actual.take(12)}…"
        }
    }

    private fun decode(value: String): String =
        URLDecoder.decode(value, Charsets.UTF_8.name())
}
