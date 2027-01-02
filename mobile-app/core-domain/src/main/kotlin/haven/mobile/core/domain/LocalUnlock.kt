package haven.mobile.core.domain

/** Local evidence for an encrypted item. A missing observation is not a failed unlock. */
enum class LocalUnlock { STAGED, KEY_HELD, NOT_HELD }
