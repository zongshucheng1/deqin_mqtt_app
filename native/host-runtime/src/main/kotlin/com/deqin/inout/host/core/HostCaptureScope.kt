package com.deqin.inout.host.core

/** Android owns the verified drying transport; peeling enters through the unified backend. */
object HostCaptureScope {
    fun owns(rule: CaptureRule) = rule.verified && rule.warehouse == "DRYING"

    fun localRules(rules: List<CaptureRule>) = rules.filter(::owns)

    fun broker(rules: List<CaptureRule>, configured: BrokerConfig?): BrokerConfig? {
        require(rules.all { it.warehouse in setOf("DRYING", "PEELING") }) { "UNSUPPORTED_CAPTURE_WAREHOUSE" }
        val topics = localRules(rules).map { it.topic }.distinct()
        if (topics.isEmpty()) return null
        require(configured != null) { "DRYING_BROKER_REQUIRED" }
        require(topics.all { it in configured.topics }) { "BROKER_TOPIC_RULE_MISMATCH" }
        return configured.copy(topics = topics)
    }
}
