package com.appgrowstack.sessions

import java.io.File

public data class SessionMarkRules(val rules: Map<String, Rule>) {
    public data class Rule(val kind: SessionMarkKind, val refProp: String? = null, val fixedRef: String? = null, val sideProp: String? = null)

    public fun mark(name: String, props: Map<String, SessionValue?>, t: Long): SessionEvent.Mark? {
        val rule = rules[name] ?: return null
        val fromProp = rule.refProp?.let { props[it] }?.let(::text)
        val ref = (fromProp ?: rule.fixedRef ?: name).take(80).ifEmpty { name }
        val side = rule.sideProp?.let { props[it] }?.let { (it as? SessionValue.Text)?.value }?.takeIf { it == "treatment" || it == "holdout" }
        return SessionEvent.Mark(t, rule.kind, ref, side)
    }

    public companion object {
        public val STANDARD: SessionMarkRules = SessionMarkRules(
            mapOf(
                "campaign_shown" to Rule(SessionMarkKind.CAMPAIGN_SHOWN, refProp = "campaign", sideProp = "side"),
                "campaign_eligible" to Rule(SessionMarkKind.CAMPAIGN_ELIGIBLE, refProp = "campaign", sideProp = "side"),
                "paywall_shown" to Rule(SessionMarkKind.PAYWALL_SHOWN, refProp = "source"),
                "purchase_completed" to Rule(SessionMarkKind.PURCHASE_COMPLETED, refProp = "product"),
                "onboarding_step" to Rule(SessionMarkKind.ONBOARDING_STEP, refProp = "step"),
                "onboarding_completed" to Rule(SessionMarkKind.ONBOARDING_STEP, fixedRef = "completed"),
                "notify_opened" to Rule(SessionMarkKind.NOTIFY_OPENED, refProp = "notification"),
            ),
        )

        private fun text(value: SessionValue): String = when (value) {
            is SessionValue.Text -> value.value
            is SessionValue.Integer -> value.value.toString()
            is SessionValue.Decimal -> value.value.toString()
            is SessionValue.Flag -> value.value.toString()
        }
    }
}

public class FileSessionSink(directory: File, public val maxBytes: Long = 20L * 1024 * 1024) : SessionSink {
    public val directory: File = File(directory, "sessions/batches")

    @Synchronized
    override fun send(batch: SessionBatch): SessionSinkReply {
        directory.mkdirs()
        val file = File(directory, "${batch.session.startedAt}-${batch.session.sessionId}.jsonl")
        file.appendText(batch.jsonText() + "\n")
        trim(file)
        return SessionSinkReply.Accepted()
    }

    @Synchronized
    public fun files(): List<File> = directory.listFiles { f -> f.name.endsWith(".jsonl") }?.sortedBy { it.name } ?: emptyList()

    @Synchronized
    public fun batches(): List<SessionBatch> = files().flatMap { file ->
        file.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
            runCatching { SessionBatch.fromJson(SessionJson.parse(line).asMap()) }.getOrNull()
        }
    }

    @Synchronized
    public fun removeAll() { files().forEach { it.delete() } }

    private fun trim(current: File) {
        val all = files().toMutableList()
        var total = all.sumOf { it.length() }
        while (total > maxBytes && all.isNotEmpty() && all.first() != current) {
            val oldest = all.removeAt(0)
            total -= oldest.length()
            oldest.delete()
        }
    }
}

public class DebugSessionSink(private val limit: Int = 50, private val log: ((String) -> Unit)? = { println("[sessions] $it") }) : SessionSink {
    private val kept = ArrayDeque<SessionBatch>()

    public val batches: List<SessionBatch> get() = synchronized(kept) { kept.toList() }

    override fun send(batch: SessionBatch): SessionSinkReply {
        synchronized(kept) {
            kept.addLast(batch)
            while (kept.size > limit) kept.removeFirst()
        }
        log?.invoke(batch.jsonText())
        return SessionSinkReply.Accepted()
    }

    public fun removeAll() { synchronized(kept) { kept.clear() } }
}
