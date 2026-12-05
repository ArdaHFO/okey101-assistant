package com.okey101.assistant.engine

/**
 * Ayarlanabilir Okey 101 kuralları.
 *
 * Varsayılanlar kullanıcı onaylı:
 *  - 12-13-1 serisi GEÇERSİZ (101 standardı)
 *  - Bir grupta en fazla 1 okey (panelden 1/2/4 yapılabilir)
 *  - Açılışta okey, temsil ettiği taşın puanını alır
 */
data class RuleConfig(
    /** true ise seri 13'ten sonra 1'e sarar (12,13,1 geçerli olur). Varsayılan: false. */
    val allowWrap131: Boolean = false,
    /** Bir grupta kullanılabilecek en fazla okey sayısı. Varsayılan: 1. */
    val maxJokersInGroup: Int = 1,
    /** Sadece okey taşlarından per açılabilir mi? Varsayılan: false. */
    val allowJokersOnlySet: Boolean = false,
    /** Açılış için gereken minimum puan. */
    val minOpeningPoints: Int = 101,
) {
    init {
        require(maxJokersInGroup in 0..3) { "maxJokersInGroup 0..3 olmalı" }
    }

    companion object {
        val DEFAULT = RuleConfig()
    }
}
