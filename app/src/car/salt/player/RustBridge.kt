package car.salt.player

import java.io.File
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Rust proposes playback targets. Publish them only after a verified replay. No playback or storage commands. */
internal class RustBridge(private val reporter: Reporter, private val marker: Marker?) {
    constructor(reporter: Reporter) : this(reporter, null)

    fun interface Reporter {
        fun log(message: String)
    }

    fun interface Marker {
        @Throws(Exception::class)
        fun file(): File?
    }

    companion object {
        // Service recreation may overlap a previous worker finishing its last call.
        private val NATIVE_LOCK = Any()
        private const val PROTOCOL = 5

        @JvmStatic external fun protocolVersion(): Int
        @JvmStatic external fun completionAction(flags: Int, position: Int, duration: Int, availability: Int): Int
        @JvmStatic external fun preview(
            size: Int, index: Int, mode: Int, hasPending: Boolean, revisionHash: Int, order: IntArray?
        ): IntArray?
        @JvmStatic external fun navigation(
            size: Int, index: Int, mode: Int, hasPending: Boolean, revisionHash: Int, order: IntArray?, historyTail: Int
        ): IntArray?
        @JvmStatic external fun transition(op: Int, argument: Int, revisionHash: Int, before: IntArray?): IntArray?
        @JvmStatic external fun reorder(
            op: Int, argument: Int, newSize: Int, revisionHash: Int, seed: Long, before: IntArray?
        ): IntArray?

        const val RESTORE = 0
        const val SELECT = 1
        const val NEXT = 2
        const val AUTO = 3
        const val PREVIOUS = 4
        const val INSERT = 5
        const val REMOVE = 6
        const val CLEAR = 7
        const val CYCLE = 8
        const val ENTER_SHUFFLE = 9
        const val NEXT_ROUND = 10
        const val AUTO_ROUND = 11
        const val REPLACE = 12
        const val SHUFFLE_ALL = 13
        const val MAX_EDIT_SIZE = 8192

        private val NAMES = arrayOf(
            "恢复", "选曲", "下一首", "自然续播", "上一首", "插播", "移出", "清空",
            "切换模式", "切入随机", "手动跨轮", "自然跨轮", "整批替换", "随机播放整批"
        )
        private val END_NAMES = arrayOf("忽略", "续播", "检查来源", "保留进度")

        @JvmStatic
        fun snapshot(
            index: Int, mode: Int, order: Collection<Int>, pending: Collection<Int>, history: Collection<Int>
        ): IntArray? {
            if (order.size > MAX_EDIT_SIZE || history.size > 256 || pending.size > order.size) return null
            val state = IntArray(5 + order.size + pending.size + history.size)
            state[0] = index
            state[1] = mode
            state[2] = order.size
            state[3] = pending.size
            state[4] = history.size
            var i = 5
            for (id in order) state[i++] = id
            // Legacy saves can list the current track or duplicate pending IDs.
            // Skip unsupported edits without rewriting the save or disabling previews.
            val seen = if (pending.size > 1) BooleanArray(order.size) else null
            for (id in pending) {
                if (id == index || id !in order.indices || (seen != null && seen[id])) return null
                if (seen != null) seen[id] = true
                state[i++] = id
            }
            for (id in history) state[i++] = id
            return state
        }
    }

    // Each step is self-contained. A dropped observation cannot desync later steps.
    class Step(
        @JvmField val op: Int,
        @JvmField val argument: Int,
        @JvmField val revisionHash: Int,
        @JvmField val before: IntArray?,
        @JvmField val newSize: Int,
        @JvmField val seed: Long
    ) {
        constructor(op: Int, argument: Int, revisionHash: Int, before: IntArray?) :
            this(op, argument, revisionHash, before, -1, 0L)

        fun replay(): IntArray? = if (op >= ENTER_SHUFFLE) {
            reorder(op, argument, newSize, revisionHash, seed, before)
        } else {
            transition(op, argument, revisionHash, before)
        }
    }

    // Owned by one submission. A late result cannot overwrite a newer request.
    class NextChoice internal constructor(
        private val revision: String, private val index: Int, private val mode: Int,
        private val pending: Boolean, private val order: IntArray?, private val cursor: Int, internal val historyTail: Int
    ) {
        @Volatile private var approved: IntArray? = null

        @JvmSynthetic
        internal fun approve(preview: IntArray) {
            approved = preview
        }

        @JvmSynthetic
        internal fun target(
            revision: String?, index: Int, mode: Int, pending: Boolean,
            order: IntArray?, cursor: Int, slot: Int
        ): Int {
            if (order == null || this.order !== order || this.index != index || this.mode != mode ||
                this.pending != pending || this.cursor != cursor || this.revision != revision) return -1
            val result = approved ?: return -1
            if (result[0] != cursor || cursor !in order.indices || order[cursor] != index) return -1
            val next = result[slot]
            return if (next in order.indices) next else -1
        }
    }

    // A new snapshot supersedes queued observations during rapid track changes.
    private val worker = ThreadPoolExecutor(
        1, 1, 10, TimeUnit.SECONDS, ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    private var pending: File? = null
    @Volatile private var disabled = false
    @Volatile private var latest: NextChoice? = null
    private var loaded = false
    private var confirmed = false
    private var confirmedOps = 0
    private var confirmedEnds = 0

    fun enabled(): Boolean = !disabled

    private inline fun submit(crossinline observation: () -> Unit) {
        if (disabled) return
        worker.execute {
            if (disabled) return@execute
            try {
                observation()
            } catch (error: LinkageError) {
                disable("Rust 队列对照不可用 · ${error.javaClass.simpleName}")
            } catch (error: Exception) {
                disable("Rust 队列对照不可用 · ${error.javaClass.simpleName}")
            }
        }
    }

    // All JNI entry points share the same version-specific interruption marker.
    private inline fun <T> guarded(action: () -> T): T? {
        var protocol = PROTOCOL
        var value: T? = null
        synchronized(NATIVE_LOCK) {
            if (disabled) return null
            if (marker != null && pending == null) {
                pending = marker.file() ?: throw IOException("Missing JNI marker")
            }
            val file = pending
            if (file != null && !file.createNewFile()) {
                disable("上次 JNI 调用未完成，本版本停用 Rust 队列对照，继续使用 Kotlin")
                return null
            }
            try {
                if (!loaded) {
                    System.loadLibrary("chili_core")
                    protocol = protocolVersion()
                    loaded = protocol == PROTOCOL
                }
                if (loaded && !disabled) value = action()
            } finally {
                if (file != null && !file.delete()) disable("JNI 标记清理失败，停用 Rust 队列对照")
            }
        }
        if (!loaded) disable("Rust 队列对照协议不匹配，版本=$protocol")
        return if (disabled) null else value
    }

    fun compareEnd(flags: Int, position: Int, duration: Int, availability: Int, expected: Int) {
        submit {
            val actual = guarded { completionAction(flags, position, duration, availability) } ?: return@submit
            if (actual != expected || expected !in END_NAMES.indices) {
                disable("Rust 曲尾决策不一致，已停用对照，Kotlin=$expected，Rust=$actual")
            } else if ((confirmedEnds and (1 shl expected)) == 0) {
                confirmedEnds = confirmedEnds or (1 shl expected)
                reporter.log("Rust 曲尾决策一致，操作=${END_NAMES[expected]}")
            }
        }
    }

    // order is an immutable snapshot, never the live queue.
    fun compare(
        index: Int, mode: Int, pending: Boolean, revisionHash: Int, order: IntArray?,
        cursor: Int, manual: Int, natural: Int
    ) {
        compare(index, mode, pending, revisionHash, order, cursor, manual, natural, null, null)
    }

    fun compare(
        index: Int, mode: Int, pending: Boolean, revisionHash: Int, order: IntArray?,
        cursor: Int, manual: Int, natural: Int, step: Step?, after: IntArray?
    ) {
        latest = null
        compare(index, mode, pending, revisionHash, order, cursor, manual, natural, step, after, null)
    }

    fun compareForUse(
        revision: String, index: Int, mode: Int, pending: Boolean, order: IntArray?,
        cursor: Int, manual: Int, natural: Int, step: Step?, after: IntArray?
    ): NextChoice {
        // The packed state ends with the history. The replay below validates the entire state.
        val tail = if (after != null && after.size >= 5 && after[4] > 0) after.last() else -1
        val choice = NextChoice(revision, index, mode, pending, order, cursor, tail)
        latest = choice
        compare(index, mode, pending, revision.hashCode(), order, cursor, manual, natural, step, after, choice)
        return choice
    }

    // The playback thread never waits for a worker, loads a library or reads a marker.
    fun verifiedNext(
        choice: NextChoice?, revision: String?, index: Int, mode: Int, pending: Boolean,
        order: IntArray?, cursor: Int, finished: Boolean
    ): Int {
        if (choice == null || disabled || choice !== latest) return -1
        val next = choice.target(revision, index, mode, pending, order, cursor, if (finished) 2 else 1)
        return if (!disabled && choice === latest) next else -1
    }

    fun verifiedPrevious(
        choice: NextChoice?, revision: String?, index: Int, mode: Int, pending: Boolean,
        order: IntArray?, cursor: Int, historyTail: Int
    ): Int {
        if (choice == null || disabled || choice !== latest || historyTail != choice.historyTail) return -1
        val target = choice.target(revision, index, mode, pending, order, cursor, 3)
        return if (!disabled && choice === latest) target else -1
    }

    private fun compare(
        index: Int, mode: Int, pending: Boolean, revisionHash: Int, order: IntArray?,
        cursor: Int, manual: Int, natural: Int, step: Step?, after: IntArray?, choice: NextChoice?
    ) {
        submit {
            val expected = if (choice == null) intArrayOf(cursor, manual, natural) else {
                val previous = when {
                    choice.historyTail >= 0 -> choice.historyTail
                    order == null || cursor !in order.indices -> -1
                    cursor == 0 -> order.last()
                    else -> order[cursor - 1]
                }
                intArrayOf(cursor, manual, natural, previous)
            }
            val (actual, replay) = guarded {
                // A broken snapshot from a JVM caller must fail on the worker.
                val preview = if (choice == null) {
                    preview(order!!.size, index, mode, pending, revisionHash, order)
                } else {
                    navigation(order!!.size, index, mode, pending, revisionHash, order, choice.historyTail)
                }
                val replay = if (step != null && after != null && !disabled && expected.contentEquals(preview)) {
                    step.replay()
                } else null
                preview to replay
            } ?: return@submit
            if (actual == null || !expected.contentEquals(actual)) {
                disable("Rust 队列预览不一致，已停用对照，条数=${order?.size}，模式=$mode" +
                    "，Kotlin=${expected.contentToString()}，Rust=${actual.contentToString()}")
                return@submit
            }
            if (!confirmed && order != null && order.isNotEmpty()) {
                confirmed = true
                reporter.log("Rust 队列预览一致，条数=${order.size}")
            }
            if (step == null || after == null || disabled) return@submit
            val name = NAMES[step.op]
            if (!after.contentEquals(replay)) {
                val detail = if (replay == null) "输入被拒绝" else {
                    var at = 0
                    while (at < replay.size && at < after.size && replay[at] == after[at]) at++
                    "差异位置=$at"
                }
                disable("Rust 队列变更不一致，已停用对照，操作=$name，条数=${order?.size}，$detail")
                return@submit
            }
            if (choice != null && choice === latest && !disabled) choice.approve(actual)
            if ((confirmedOps and (1 shl step.op)) == 0) {
                confirmedOps = confirmedOps or (1 shl step.op)
                reporter.log("Rust 队列变更一致，操作=$name，条数=${order?.size}")
            }
        }
    }

    private fun disable(reason: String) {
        if (disabled) return
        disabled = true
        latest = null
        reporter.log(reason)
    }

    fun close() {
        disabled = true
        latest = null
        worker.shutdownNow()
    }
}
