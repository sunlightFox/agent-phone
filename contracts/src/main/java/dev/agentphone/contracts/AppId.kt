package dev.agentphone.contracts

/** app、desktop、catalog 与 bootstrap 共同使用的契约版本。 */
const val CONTRACT_VERSION = 1

/**
 * catalog 为容器内一个应用实例分配的稳定标识。desktop、bootstrap 和 app
 * 以此关联目录、装入状态和启动请求，显示名及前台包变化不改变标识。
 */
@JvmInline
value class AppId(val value: String) {
    init {
        require(ID_PATTERN.matches(value)) { "Invalid AppId" }
    }

    override fun toString(): String = value

    private companion object {
        val ID_PATTERN = Regex("""[a-z0-9._-]+|app\.[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")
    }
}
