package dev.muhibkarim.samsungotg.catalog

import java.net.URI

object MirrorFailover {
    private val HREF_REGEX = Regex("""href\s*=\s*"(https://[^"]+)"""", RegexOption.IGNORE_CASE)

    fun isMirrorBitsUrl(url: String): Boolean = runCatching { URI(url).host.equals("mirrorbits.lineageos.org", true) }.getOrDefault(false)
    fun extractHost(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()

    fun parseMirrorBitsHtml(html: String, filename: String): List<String> {
        val seenHosts = HashSet<String>()
        return HREF_REGEX.findAll(html).map { it.groupValues[1].trim() }.filter { c ->
            (c.endsWith("/$filename") || c.endsWith(filename)) &&
                extractHost(c).let { h -> h != null && h != "mirrorbits.lineageos.org" && seenHosts.add(h) }
        }.toList()
    }

    fun buildCandidateUrls(primaryUrl: String, mirrorListUrls: List<String>, failedHosts: Set<String> = emptySet()): List<String> =
        (listOf(primaryUrl) + mirrorListUrls).filter { u -> extractHost(u).let { it == null || it !in failedHosts } }.distinct()
}
