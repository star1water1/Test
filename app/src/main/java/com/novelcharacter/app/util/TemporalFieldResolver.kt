package com.novelcharacter.app.util

import java.util.ArrayDeque

/** Resolves one field in an explicitly selected calendar. Storage and legacy fallback sit outside this resolver. */
object TemporalFieldResolver {
    data class Date(val year: Int, val month: Int? = null, val day: Int? = null) {
        init {
            require(month == null || month > 0)
            require(day == null || (month != null && day > 0))
        }

        internal fun periodKey(): String = listOf(year, month, day).joinToString("/") { it?.toString().orEmpty() }
    }

    /** Null date is an accepted occurrence with unknown placement. Null calendar is an unresolved context. */
    data class Anchor(val calendar: String?, val date: Date?)
    enum class Phase { BEFORE, AT, AFTER }

    sealed interface Boundary {
        data class Around(val anchorCode: String, val phase: Phase = Phase.AT) : Boundary
        data class PeriodEnd(val calendar: String, val date: Date) : Boundary
    }

    data class Before(val code: String, val earlier: Boundary, val later: Boundary)

    sealed interface Value {
        data class Text(val raw: String) : Value
        data object Unknown : Value
        data object Clear : Value
        data object NoRecord : Value
    }

    enum class Kind { CHANGE, OBSERVATION }
    data class Fact(val code: String, val kind: Kind, val at: Boundary, val value: Value) {
        init { require(value != Value.NoRecord) }
    }

    data class Alternative(val value: Value, val records: Set<String>)

    sealed interface Result {
        val constraints: Set<String>

        data class Determined(val value: Value, val records: Set<String>, override val constraints: Set<String>) : Result
        data class OrderUnknown(val alternatives: List<Alternative>, override val constraints: Set<String>) : Result
        data class Conflict(
            val claims: Map<Boundary, List<Alternative>>,
            val possibleValues: List<Alternative>,
            override val constraints: Set<String>
        ) : Result
        data class Unsupported(
            val reason: Reason, val boundaries: Set<Boundary>, override val constraints: Set<String>
        ) : Result
    }

    enum class Reason { UNRESOLVED_CONTEXT, DIFFERENT_CALENDAR, CONTRADICTORY_ORDER }

    fun resolve(
        query: Boundary,
        facts: List<Fact>,
        anchors: Map<String, Anchor>,
        order: List<Before> = emptyList(),
        valueKey: (Value) -> Any = { it }
    ): Result {
        val factsByBoundary = facts.groupBy { it.at }
        val scope = selectScope(factsByBoundary.keys + query, order)
        val boundaries = scope.boundaries
        val constraintCodes = scope.constraints.mapTo(linkedSetOf()) { it.code }
        contextProblem(query, boundaries, anchors, constraintCodes)?.let { return it }

        val (index, graph) = compileOrder(scope, anchors)
        val cycles = graph.cyclicRemainder()
        if (cycles.isNotEmpty()) {
            val affected = index.filterValues { it in cycles }.keys
            return Result.Unsupported(Reason.CONTRADICTORY_ORDER, affected, constraintCodes)
        }
        val queryId = index.getValue(query)
        val beforeQuery = graph.ancestorsOf(listOf(queryId))
        val afterQuery = graph.descendantsOf(queryId)
        val definiteIds = factsByBoundary.keys.map(index::getValue).filter { it == queryId || it in beforeQuery }
        val shadowed = graph.ancestorsOf(definiteIds)
        // A possible last fact can be placed before the query unless the query precedes it.
        // A definite fact forced after it prevents it from being last. Other successors can be placed after the query.
        val possible = if (query in factsByBoundary) setOf(query) else factsByBoundary.keys.filter {
            val id = index.getValue(it)
            id !in afterQuery && id !in shadowed
        }

        val conflicts = linkedMapOf<Boundary, List<Alternative>>()
        val values = linkedMapOf<Any, Pair<Value, MutableSet<String>>>()
        if (definiteIds.isEmpty()) values[valueKey(Value.NoRecord)] = Value.NoRecord to linkedSetOf()
        for (boundary in possible) {
            val claims = factsByBoundary.getValue(boundary).groupBy { valueKey(it.value) }
            if (claims.size > 1) {
                conflicts[boundary] = claims.values.map { records ->
                    Alternative(records.first().value, records.mapTo(linkedSetOf()) { it.code })
                }
            } else {
                val (key, records) = claims.entries.single()
                val (_, codes) = values.getOrPut(key) { records.first().value to linkedSetOf() }
                records.mapTo(codes) { it.code }
            }
        }
        val alternatives = values.values.map { (value, codes) -> Alternative(value, codes.toSet()) }
        return when {
            conflicts.isNotEmpty() -> Result.Conflict(conflicts, alternatives, constraintCodes)
            alternatives.size == 1 -> alternatives.single().let { Result.Determined(it.value, it.records, constraintCodes) }
            else -> Result.OrderUnknown(alternatives, constraintCodes)
        }
    }

    /** Direct declarations on one valid path. An empty path uses only calendar or occurrence edges. */
    internal fun orderProof(earlier: Boundary, later: Boundary, anchors: Map<String, Anchor>, order: List<Before>): List<String>? {
        if (earlier == later) return null
        val scope = selectScope(setOf(earlier, later), order)
        val codes = scope.constraints.mapTo(linkedSetOf()) { it.code }
        if (contextProblem(later, scope.boundaries, anchors, codes) != null) return null
        val (index, graph) = compileOrder(scope, anchors, trackSources = true)
        if (graph.cyclicRemainder().isNotEmpty()) return null
        return graph.orderProof(index.getValue(earlier), index.getValue(later))
    }

    private fun contextProblem(
        query: Boundary, boundaries: Set<Boundary>, anchors: Map<String, Anchor>, constraintCodes: Set<String>
    ): Result.Unsupported? {
        val unresolved = boundaries.filterTo(linkedSetOf()) { calendarOf(it, anchors).isNullOrBlank() }
        val sameOccurrence = query is Boundary.Around && anchors.containsKey(query.anchorCode) &&
            boundaries.all { it is Boundary.Around && it.anchorCode == query.anchorCode }
        if (unresolved.isNotEmpty() && !sameOccurrence) {
            return Result.Unsupported(Reason.UNRESOLVED_CONTEXT, unresolved, constraintCodes)
        }
        val calendar = calendarOf(query, anchors)
        val differences = boundaries.filterTo(linkedSetOf()) { calendarOf(it, anchors) != calendar }
        return if (differences.isNotEmpty()) Result.Unsupported(Reason.DIFFERENT_CALENDAR, differences, constraintCodes) else null
    }

    private data class CompiledOrder(val index: Map<Boundary, Int>, val graph: OrderGraph)

    private fun compileOrder(scope: Scope, anchors: Map<String, Anchor>, trackSources: Boolean = false): CompiledOrder {
        val index = scope.boundaries.withIndex().associate { it.value to it.index }
        val windows = scope.boundaries.mapNotNull { boundary ->
            windowOf(boundary, anchors)?.let { boundary to it }
        }.toMap()
        val orderedPoints = windows.values.flatMap { listOf(it.first, it.second) }.distinct().sorted()
        val graph = OrderGraph(index.size + orderedPoints.size, trackSources)
        for (rank in 1 until orderedPoints.size) graph.link(index.size + rank - 1, index.size + rank)
        for ((boundary, id) in index) {
            val window = windows[boundary] ?: continue
            val start = orderedPoints.binarySearch(window.first)
            val end = orderedPoints.binarySearch(window.second)
            // A gate connects every occurrence ending here or earlier to occurrences starting strictly later.
            graph.link(id, index.size + end)
            if (start > 0) graph.link(index.size + start - 1, id)
        }
        scope.boundaries.filterIsInstance<Boundary.Around>().groupBy { it.anchorCode }.values.forEach { around ->
            around.sortedBy { it.phase }.zipWithNext().forEach { (a, b) -> graph.link(index.getValue(a), index.getValue(b)) }
        }
        for (constraint in scope.constraints) {
            graph.link(index.getValue(constraint.earlier), index.getValue(constraint.later), constraint.code)
        }
        return CompiledOrder(index, graph)
    }

    private data class Scope(val boundaries: Set<Boundary>, val constraints: List<Before>)

    private fun selectScope(roots: Set<Boundary>, order: List<Before>): Scope {
        fun logicalKey(boundary: Boundary): Any = when (boundary) {
            is Boundary.Around -> boundary.anchorCode
            is Boundary.PeriodEnd -> boundary
        }
        val links = mutableMapOf<Any, MutableList<Before>>()
        for (link in order) {
            links.getOrPut(logicalKey(link.earlier)) { mutableListOf() }.add(link)
            links.getOrPut(logicalKey(link.later)) { mutableListOf() }.add(link)
        }
        val boundaries = roots.toMutableSet()
        val selected = linkedSetOf<Before>()
        val visited = hashSetOf<Any>()
        val pending = ArrayDeque(roots.map(::logicalKey))
        while (pending.isNotEmpty()) {
            val key = pending.removeFirst()
            if (!visited.add(key)) continue
            for (link in links[key].orEmpty()) {
                if (!selected.add(link)) continue
                boundaries.add(link.earlier)
                boundaries.add(link.later)
                pending.add(logicalKey(link.earlier))
                pending.add(logicalKey(link.later))
            }
        }
        return Scope(boundaries, selected.toList())
    }

    private fun calendarOf(boundary: Boundary, anchors: Map<String, Anchor>): String? = when (boundary) {
        is Boundary.Around -> anchors[boundary.anchorCode]?.calendar
        is Boundary.PeriodEnd -> boundary.calendar
    }

    // Reserved bounds are outside the range of month/day numbers, including user-defined calendars.
    private const val LAST = Long.MAX_VALUE
    private data class Point(val year: Int, val month: Long, val day: Long, val edge: Int) : Comparable<Point> {
        override fun compareTo(other: Point): Int = compareValuesBy(this, other, Point::year, Point::month, Point::day, Point::edge)
    }

    private fun Date.end() = when {
        month == null -> Point(year, LAST, LAST, 0)
        day == null -> Point(year, month.toLong(), LAST, 0)
        else -> Point(year, month.toLong(), day.toLong(), 0)
    }

    private fun windowOf(boundary: Boundary, anchors: Map<String, Anchor>): Pair<Point, Point>? {
        return when (boundary) {
            is Boundary.Around -> anchors[boundary.anchorCode]?.date?.let { date ->
                Point(date.year, date.month?.toLong() ?: 0L, date.day?.toLong() ?: 0L, -2) to date.end().copy(edge = -1)
            }
            is Boundary.PeriodEnd -> boundary.date.end().let { it to it }
        }
    }

    private class OrderGraph(private val size: Int, trackSources: Boolean) {
        private val outgoing = Array(size) { linkedSetOf<Int>() }
        private val incoming = Array(size) { linkedSetOf<Int>() }
        private val sourceByEdge = if (trackSources) mutableMapOf<Pair<Int, Int>, String>() else null

        fun link(from: Int, to: Int, directSource: String? = null) {
            if (!outgoing[from].add(to)) return
            incoming[to].add(from)
            if (directSource != null) sourceByEdge?.set(from to to, directSource)
        }

        fun orderProof(from: Int, to: Int): List<String>? {
            val sources = checkNotNull(sourceByEdge)
            val previous = IntArray(size) { -1 }
            val queue = ArrayDeque<Int>()
            previous[from] = from
            queue.add(from)
            while (queue.isNotEmpty() && previous[to] == -1) {
                val node = queue.removeFirst()
                for (next in outgoing[node]) {
                    if (previous[next] != -1) continue
                    previous[next] = node
                    queue.add(next)
                }
            }
            if (previous[to] == -1) return null
            val direct = mutableListOf<String>()
            var end = to
            while (end != from) {
                val start = previous[end]
                sources[start to end]?.let(direct::add)
                end = start
            }
            return direct.asReversed()
        }

        fun ancestorsOf(nodes: List<Int>): Set<Int> = walk(nodes.flatMap { incoming[it] }, incoming)
        fun descendantsOf(node: Int): Set<Int> = walk(outgoing[node], outgoing)

        private fun walk(front: Collection<Int>, edges: Array<out Set<Int>>): Set<Int> {
            val queue = ArrayDeque(front)
            val seen = hashSetOf<Int>()
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (seen.add(node)) queue.addAll(edges[node])
            }
            return seen
        }

        fun cyclicRemainder(): Set<Int> {
            val degree = IntArray(size) { incoming[it].size }
            val queue = ArrayDeque(degree.indices.filter { degree[it] == 0 })
            while (queue.isNotEmpty()) {
                val from = queue.removeFirst()
                for (to in outgoing[from]) if (--degree[to] == 0) queue.add(to)
            }
            return degree.indices.filterTo(hashSetOf()) { degree[it] != 0 }
        }
    }
}
