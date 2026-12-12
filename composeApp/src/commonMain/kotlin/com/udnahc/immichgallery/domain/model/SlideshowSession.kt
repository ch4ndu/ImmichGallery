package com.udnahc.immichgallery.domain.model

import kotlin.random.Random

/** A Timeline slot keeps this token when its bucket is materialized. */
sealed interface SlideshowSlot {
    data class Asset(val assetId: String) : SlideshowSlot
    data class BucketOffset(val timeBucket: String, val localOffset: Int) : SlideshowSlot
}

data class SlideshowCandidate(
    val slot: SlideshowSlot,
    val assetId: String? = (slot as? SlideshowSlot.Asset)?.assetId
)

@ConsistentCopyVisibility
data class SlideshowTarget internal constructor(
    val slot: SlideshowSlot,
    internal val sourceGeneration: Long,
    internal val navigationGeneration: Long
)

/**
 * Pure viewer-lifetime order/history state. Confine mutations to one controller owner.
 * Build large candidate lists and shuffle cycles on Default, without resolving lazy assets.
 */
class SlideshowSession(
    candidates: List<SlideshowCandidate>,
    initialSlot: SlideshowSlot? = candidates.firstOrNull()?.slot,
    val order: SlideshowOrder = SlideshowOrder.SEQUENTIAL,
    private val random: Random = Random.Default,
    sourceRevision: Long = 0,
    recordInitial: Boolean = true
) {
    private var source = candidates.toList()
    private var pages = source.indices.associateBy { source[it].slot }
    private var revision = sourceRevision
    private var sourceGeneration = 0L
    private var navigationGeneration = 0L
    private val history = mutableListOf<SlideshowCandidate>()
    private var historyIndex = -1
    private val remaining = ArrayDeque<SlideshowSlot>()
    private var pending: SlideshowTarget? = null
    private var pendingHistoryIndex: Int? = null
    private var scanAnchor: SlideshowSlot? = initialSlot
    private var hasRecordedVisit = recordInitial
    private var pendingBackward = false
    private val excluded = mutableSetOf<SlideshowSlot>()

    val current: SlideshowCandidate? get() = history.getOrNull(historyIndex)
    val currentPage: Int? get() = current?.let { pages[it.slot] }
    val canGoPrevious: Boolean get() = when (order) {
        SlideshowOrder.SEQUENTIAL -> current != null && eligibleCount > 1
        SlideshowOrder.RANDOM -> (backwardCursor - 1 downTo 0).any { history[it].slot !in excluded }
    }
    private val backwardCursor: Int get() = if (pendingBackward) pendingHistoryIndex ?: historyIndex else historyIndex
    val size: Int get() = source.size
    internal val eligibleCount: Int get() = size - excluded.size
    internal fun pageOf(slot: SlideshowSlot): Int? = pages[slot]

    init {
        val initial = initialSlot?.let(pages::get)?.let(source::get) ?: source.firstOrNull()
        if (recordInitial && initial != null) {
            history += initial
            historyIndex = 0
        }
        resetRemaining()
    }

    /** Calling repeatedly keeps one target until navigation or a real source change. */
    fun upcoming(): SlideshowTarget? = pending?.takeUnless { pendingBackward } ?: reserveNext()

    /** Move past a requested lazy page without committing it or excluding it from future cycles. */
    internal fun nextAfter(slot: SlideshowSlot): SlideshowTarget? {
        val replay = pendingHistoryIndex
        if (replay == null) remaining.remove(slot)
        invalidateTarget()
        return reserveNext(after = slot, fromHistory = replay ?: history.lastIndex)
    }

    private fun reserveNext(after: SlideshowSlot? = null, fromHistory: Int = historyIndex): SlideshowTarget? {
        val forward = (fromHistory + 1..history.lastIndex).firstOrNull { history[it].slot !in excluded }
        val nextSlot = forward?.let { history[it].slot } ?: when (order) {
            SlideshowOrder.SEQUENTIAL -> {
                if (source.isEmpty()) return null
                val page = (after ?: scanAnchor ?: current?.slot)?.let(pages::get) ?: -1
                (1..source.size).firstNotNullOfOrNull { offset ->
                    source[(page + offset).mod(source.size)].slot.takeUnless { it in excluded }
                }
            }

            SlideshowOrder.RANDOM -> {
                if (remaining.isEmpty()) {
                    remaining.addAll(source.map { it.slot }.filterNot { it in excluded }.shuffled(random))
                }
                // At a cycle boundary the last draw can still be loading on top of a prior visit.
                remaining.firstOrNull { it != after && it != current?.slot }
                    ?: remaining.firstOrNull { it != after }
                    ?: remaining.firstOrNull()
            }
        } ?: return null
        pendingBackward = false
        pendingHistoryIndex = forward
        return SlideshowTarget(nextSlot, sourceGeneration, navigationGeneration).also { pending = it }
    }

    /** Resolve at use time: a prefetched unresolved slot can now have an asset ID. */
    fun candidate(target: SlideshowTarget): SlideshowCandidate? =
        page(target)?.let(source::get)

    fun page(target: SlideshowTarget): Int? =
        if (isCurrent(target)) pages[target.slot] else null

    fun isCurrent(target: SlideshowTarget): Boolean =
        target.sourceGeneration == sourceGeneration &&
                target.navigationGeneration == navigationGeneration && target == pending

    fun next(target: SlideshowTarget? = upcoming()): SlideshowCandidate? {
        val selected = target?.let(::candidate) ?: return null
        hasRecordedVisit = true
        val forwardIndex = pendingHistoryIndex
        if (forwardIndex != null) {
            historyIndex = forwardIndex
        } else {
            if (selected.slot != current?.slot) {
                history += selected
                historyIndex = history.lastIndex
            }
            remaining.remove(selected.slot)
        }
        scanAnchor = null
        invalidateTarget()
        return current
    }

    /** Reserve a backward visit; lazy or excluded candidates never enter history. */
    fun previousTarget(before: SlideshowSlot? = null): SlideshowTarget? {
        if (before == null) pending?.takeIf { pendingBackward }?.let { return it }
        val from = if (before != null && pending?.slot == before) backwardCursor else historyIndex
        val previous = (from - 1 downTo 0).firstOrNull { history[it].slot !in excluded }
        val slot = previous?.let { history[it].slot } ?: if (order == SlideshowOrder.SEQUENTIAL && source.size > 1) {
            val page = (before ?: current?.slot)?.let(pages::get) ?: return null
            (1 until source.size).firstNotNullOfOrNull { offset ->
                source[(page - offset).mod(source.size)].slot.takeUnless { it in excluded }
            }
        } else null
        if (slot == null) return null
        if (before != null) invalidateTarget()
        pendingBackward = true
        pendingHistoryIndex = previous
        return SlideshowTarget(slot, sourceGeneration, navigationGeneration).also { pending = it }
    }

    fun previous(target: SlideshowTarget? = previousTarget()): SlideshowCandidate? {
        val selected = target?.let(::candidate) ?: return current
        val previousIndex = pendingHistoryIndex
        if (previousIndex != null) historyIndex = previousIndex
        else if (selected.slot != current?.slot) {
            history.add(0, selected)
            historyIndex = 0
        }
        hasRecordedVisit = true
        scanAnchor = null
        invalidateTarget()
        return current
    }

    /** A user-selected page starts a new forward path without losing Previous history. */
    fun select(slot: SlideshowSlot): SlideshowCandidate? {
        val selected = pages[slot]?.let(source::get) ?: return null
        if (selected.slot == current?.slot) {
            scanAnchor = null
            invalidateTarget()
            return current
        }
        hasRecordedVisit = true
        while (history.lastIndex > historyIndex) history.removeAt(history.lastIndex)
        history += selected
        historyIndex = history.lastIndex
        remaining.remove(slot)
        scanAnchor = null
        invalidateTarget()
        return current
    }

    /** Reject a video candidate without adding an undisplayed visit to history. */
    fun exclude(slot: SlideshowSlot) {
        if (slot !in pages || !excluded.add(slot)) return
        remaining.remove(slot)
        scanAnchor = slot
        invalidateTarget()
    }

    /**
     * Materialization only enriches identity. sourceRevision must change when the owner
     * knows unresolved membership/order changed without a visible token/asset-ID change.
     * Never use a readiness/loading or loaded-asset-index revision here.
     */
    fun reconcileSource(candidates: List<SlideshowCandidate>, sourceRevision: Long = revision): Boolean {
        val changed = sourceRevision != revision || source.size != candidates.size ||
                candidates.indices.any { index ->
                    val previous = source[index]
                    val next = candidates[index]
                    previous.slot != next.slot ||
                        (previous.assetId != null && next.assetId != null && previous.assetId != next.assetId)
                }
        val oldCurrent = current
        val oldPage = currentPage ?: 0
        source = candidates.mapIndexed { index, next ->
            if (!changed && next.assetId == null) next.copy(assetId = source[index].assetId)
            else next
        }
        revision = sourceRevision
        if (!changed) {
            // Stable slots can only gain an identity. Keep reservations and history indices intact.
            for (index in history.indices) {
                val item = history[index]
                if (item.assetId == null) pages[item.slot]?.let { history[index] = source[it] }
            }
            return false
        }
        pages = source.indices.associateBy { source[it].slot }
        val byAsset = source.mapNotNull { item -> item.assetId?.let { it to item } }.toMap()
        fun resolve(item: SlideshowCandidate): SlideshowCandidate? =
            item.assetId?.let { byAsset[it] } ?: pages[item.slot]?.let(source::get)?.takeIf { next ->
                item.assetId == null || next.assetId == null || item.assetId == next.assetId
            }?.let { next -> if (next.assetId == null) next.copy(assetId = item.assetId) else next }

        val retained = history.mapIndexedNotNull { index, item -> resolve(item)?.let { index to it } }
        val retainedIndex = retained.indexOfFirst { it.first == historyIndex }
        history.clear()
        history += retained.map { it.second }
        if (!hasRecordedVisit) {
            historyIndex = -1
        } else if (retainedIndex >= 0) {
            historyIndex = retainedIndex
        } else {
            val replacement = oldCurrent?.let(::resolve) ?: source.getOrNull(oldPage.coerceAtMost(source.lastIndex))
            if (replacement == null) {
                historyIndex = -1
            } else {
                val replacementIndex = retained.indexOfLast {
                    it.first < historyIndex && it.second.slot == replacement.slot
                }.takeIf { it >= 0 } ?: history.indexOfFirst {
                    it.slot == replacement.slot
                }.takeIf { it >= 0 }
                historyIndex = replacementIndex ?: retained.count { it.first < historyIndex }
                if (replacementIndex == null) history.add(historyIndex, replacement)
            }
        }
        excluded.clear()
        scanAnchor = scanAnchor?.takeIf { it in pages }
        sourceGeneration += 1
        resetRemaining()
        invalidateTarget()
        return true
    }

    private fun resetRemaining() {
        remaining.clear()
        if (order == SlideshowOrder.RANDOM) {
            val retainedForwardSlots = history.drop(historyIndex.coerceAtLeast(0)).map { it.slot }.toSet()
            remaining.addAll(source.map { it.slot }.filterNot { it in retainedForwardSlots || it in excluded }.shuffled(random))
        }
    }

    private fun invalidateTarget() {
        navigationGeneration += 1
        pending = null
        pendingHistoryIndex = null
    }
}
