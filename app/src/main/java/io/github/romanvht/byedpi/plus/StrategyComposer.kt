package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.data.ServicePlan
import io.github.romanvht.byedpi.utility.shellSplit

/**
 * Builds one byedpi command out of several strategies.
 *
 * Every service gets its own block of groups restricted with -H:"domains",
 * blocks are separated with -An, the fallback strategy goes last without -H.
 * Process-wide options are hoisted to the beginning of the command.
 */
object StrategyComposer {
    /** byedpi accepts at most 64 groups, keep a margin */
    const val MAX_GROUPS = 60

    /** short options that take a value */
    private const val VALUE_OPTS = "wkipIbcxALuTByKHVRsdoqfntlOQeMrmagWPjC#/"

    /** process-wide options, emitted once at the beginning */
    private const val GLOBAL_OPTS = "NXUkIbcxFTgZW"

    /** options managed by the app or harmful inside a composed command */
    private const val DROPPED_OPTS = "ipDwEhvP"

    private val LONG_OPTS = mapOf(
        "daemon" to 'D', "pidfile" to 'w', "no-domain" to 'N', "no-ipv6" to 'X', "no-udp" to 'U',
        "quic-block" to 'k', "help" to 'h', "version" to 'v', "ip" to 'i', "port" to 'p',
        "transparent" to 'E', "conn-ip" to 'I', "buf-size" to 'b', "max-conn" to 'c', "debug" to 'x',
        "tfo" to 'F', "auto" to 'A', "auto-mode" to 'L', "cache-ttl" to 'u', "timeout" to 'T',
        "copy" to 'B', "cache-file" to 'y', "proto" to 'K', "hosts" to 'H', "pf" to 'V', "round" to 'R',
        "split" to 's', "disorder" to 'd', "oob" to 'o', "disoob" to 'q', "fake" to 'f', "md5sig" to 'S',
        "fake-sni" to 'n', "ttl" to 't', "fake-data" to 'l', "fake-offset" to 'O', "fake-tls-mod" to 'Q',
        "oob-data" to 'e', "mod-http" to 'M', "tlsrec" to 'r', "tlsminor" to 'm', "udp-fake" to 'a',
        "def-ttl" to 'g', "wait-send" to 'Z', "await-int" to 'W', "drop-sack" to 'Y', "protect-path" to 'P',
        "ipset" to 'j', "connect-to" to 'C', "comment" to '#', "cache-merge" to '/',
    )

    /** One option: its short key (null if unknown) and tokens exactly as they should be emitted */
    data class Opt(val key: Char?, val tokens: List<String>)

    /** A group of options, trigger holds the -A option that opened it (empty for the first group) */
    data class Group(val trigger: List<String>, val options: List<Opt>)

    data class Parsed(val globals: List<Opt>, val groups: List<Group>)

    /** Strategy restricted to the given domains, null domains = no restriction */
    data class Block(val command: String, val domains: List<String>?)

    private fun longKey(name: String): Char? {
        LONG_OPTS[name]?.let { return it }
        val matches = LONG_OPTS.filterKeys { it.startsWith(name) }
        return matches.values.singleOrNull()
    }

    /** Splits byedpi options into process-wide options and groups, like getopt does */
    fun parse(command: String): Parsed {
        val tokens = shellSplit(command).dropWhile { !it.startsWith("-") }
        val opts = mutableListOf<Opt>()
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i++]
            when {
                token == "--" -> break
                token.startsWith("--") -> {
                    val name = token.substring(2).substringBefore('=')
                    val key = longKey(name)
                    if (key != null && key in VALUE_OPTS && '=' !in token && i < tokens.size) {
                        opts += Opt(key, listOf(token, tokens[i++]))
                    } else {
                        opts += Opt(key, listOf(token))
                    }
                }
                token.startsWith("-") && token.length > 1 -> {
                    var pos = 1
                    while (pos < token.length) {
                        val key = token[pos]
                        if (key in VALUE_OPTS) {
                            val attached = token.substring(pos + 1)
                            opts += when {
                                attached.isNotEmpty() -> Opt(key, listOf("-$key$attached"))
                                i < tokens.size -> Opt(key, listOf("-$key", tokens[i++]))
                                else -> Opt(key, listOf("-$key"))
                            }
                            break
                        }
                        opts += Opt(key, listOf("-$key"))
                        pos++
                    }
                }
                else -> opts += Opt(null, listOf(token))
            }
        }

        val globals = mutableListOf<Opt>()
        val groups = mutableListOf<Group>()
        var trigger: List<String> = emptyList()
        var current = mutableListOf<Opt>()
        for (opt in opts) {
            val key = opt.key
            when {
                key == 'A' -> {
                    groups += Group(trigger, current)
                    trigger = opt.tokens
                    current = mutableListOf()
                }
                key != null && key in DROPPED_OPTS -> Unit
                key != null && key in GLOBAL_OPTS -> globals += opt
                else -> current += opt
            }
        }
        groups += Group(trigger, current)
        return Parsed(globals, groups)
    }

    /** Number of groups a strategy occupies */
    fun groupCount(command: String): Int = parse(command).groups.size

    /** Composes the command for the plan in its current state */
    fun compose(plan: ServicePlan): String {
        val fallback = plan.fallbackCommand
        val blocks = LinkedHashMap<String, MutableList<String>>()
        val claimed = HashSet<String>()
        for (service in plan.services) {
            val command = service.currentCommand ?: continue
            val fresh = service.filterDomains.filter { claimed.add(it) }
            if (fresh.isEmpty() || command == fallback) continue
            blocks.getOrPut(command) { mutableListOf() } += fresh
        }
        return compose(blocks.map { Block(it.key, it.value) }, fallback)
    }

    /** Composes blocks in order, the fallback strategy (if any) is applied to everything else */
    fun compose(blocks: List<Block>, fallback: String?): String {
        val globals = LinkedHashMap<Char, Opt>()
        val out = mutableListOf<String>()
        var groups = 0

        fun emit(parsed: Parsed, domains: List<String>?) {
            for (opt in parsed.globals) {
                val key = opt.key ?: continue
                if (key !in globals) globals[key] = opt
            }
            val hosts = domains?.joinToString(" ")
            for ((index, group) in parsed.groups.withIndex()) {
                val trigger = when {
                    index > 0 -> group.trigger
                    out.isEmpty() -> emptyList()
                    else -> listOf("-An")
                }
                out += trigger
                if (hosts != null) out += "-H:$hosts"
                for (opt in group.options) {
                    // the block is restricted to service domains, drop the strategy's own host filter
                    if (hosts != null && opt.key == 'H') continue
                    out += opt.tokens
                }
                groups++
            }
        }

        val fallbackParsed = fallback?.let { parse(it) }?.takeIf { it.groups.size <= MAX_GROUPS }
        val budget = MAX_GROUPS - (fallbackParsed?.groups?.size ?: 0)
        for (block in blocks) {
            val domains = block.domains?.filter { it.isNotBlank() }
            if (domains != null && domains.isEmpty()) continue
            val parsed = parse(block.command)
            if (groups + parsed.groups.size > budget) continue
            emit(parsed, domains)
        }
        if (fallbackParsed != null) emit(fallbackParsed, null)
        return render(globals.values.flatMap { it.tokens } + out)
    }

    /** Joins tokens so that shellSplit returns exactly the same tokens */
    fun render(tokens: List<String>): String = tokens.joinToString(" ") { quote(it) }

    private fun quote(token: String): String {
        if (token.isNotEmpty() && token.none { it.isWhitespace() || it == '"' || it == '\'' || it == '{' }) {
            return token
        }
        // a backslash right before the closing quote would escape it, keep trailing backslashes outside
        val body = token.trimEnd('\\')
        val tail = token.substring(body.length)
        return "\"" + body.replace("\"", "\\\"") + "\"" + tail
    }

    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    private val SECOND_LEVEL = setOf("co", "com", "net", "org", "gov", "edu", "ac")

    /** Approximate registrable domain (eTLD+1): youtube.com for www.youtube.com, bbc.co.uk for news.bbc.co.uk */
    fun registrableDomain(site: String): String? {
        val host = site.trim().lowercase()
            .substringAfter("://")
            .substringBefore('/')
            .substringBefore('?')
            .let { if (it.startsWith("[")) return null else it.substringBefore(':') }
            .trim('.')
        if (host.isEmpty() || host.any { it.isWhitespace() || it == '"' || it == '\'' }) return null
        if (IPV4.matches(host)) return host
        val labels = host.split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return labels.joinToString(".")
        val tld = labels[labels.size - 1]
        val sld = labels[labels.size - 2]
        val count = if (tld.length == 2 && sld in SECOND_LEVEL) 3 else 2
        return labels.takeLast(count).joinToString(".")
    }
}
