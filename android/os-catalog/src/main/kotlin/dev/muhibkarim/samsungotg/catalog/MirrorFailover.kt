package dev.muhibkarim.samsungotg.catalog

import java.net.URI

/**
 * Parses LineageOS MirrorBits `?mirrorlist` HTML and builds deduplicated HTTPS failover URLs
 * so an unreachable/ISP-blocked mirror (e.g. mirrors.ocf.berkeley.edu) automatically fails over
 * to healthy mirrors instead of aborting the download.
 */
object MirrorFailover {
    private val HREF_REGEX = Regex("""href\s*=\s*"(https://[^"]+)"""", RegexOption.IGNORE_CASE)

    fun isMirrorBitsUrl(url: String): Boolean =
        runCatching { URI(url).host.equals("mirrorbits.lineageos.org", ignoreCase = true) }.getOrDefault(false)

    fun extractHost(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()

    fun parseMirrorBitsHtml(html: String, filename: String): List<String> {
        val seenUrls = LinkedHashSet<String>()
        val seenHosts = HashSet<String>()
        for (match in HREF_REGEX.findAll(html)) {
            val candidate = match.groupValues[1].trim()
            if (!candidate.endsWith("/$filename") && !candidate.endsWith(filename)) continue
            val host = extractHost(candidate) ?: continue
            if (host == "mirrorbits.lineageos.org") continue
            if (seenHosts.add(host)) {
                seenUrls.add(candidate)
            }
        }
        return seenUrls.toList()
    }

    fun buildCandidateUrls(
        primaryUrl: String,
        mirrorListUrls: List<String>,
        failedHosts: Set<String> = emptySet(),
    ): List<String> {
        val out = LinkedHashSet<String>()
        val primaryHost = extractHost(primaryUrl)
        if (primaryHost == null || primaryHost !in failedHosts) {
            out.add(primaryUrl)
        }
        for (u in mirrorListUrls) {
            val h = extractHost(u)
            if (h != null && h in failedHosts) continue
            out.add(u)
        }
        return out.toList()
    }
}
