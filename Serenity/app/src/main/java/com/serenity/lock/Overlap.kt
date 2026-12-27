package com.serenity.lock

/** No two blocks may share a minute of the week. */
object Overlap {
    /** True if [a] adds, compared with [old], a minute that another block already has. */
    fun clash(a: Weekly.Plan, old: Weekly.Plan?, others: List<Weekly.Plan>): Boolean =
        (0 until Weekly.DAYS).any { d ->
            (0 until Schedule.MINUTES_PER_DAY).any { m ->
                Weekly.blocked(a, d, m) && (old == null || !Weekly.blocked(old, d, m)) &&
                    others.any { Weekly.blocked(it, d, m) }
            }
        }
}
