package com.novelcharacter.app.util

import com.novelcharacter.app.util.TemporalFieldResolver.Anchor
import com.novelcharacter.app.util.TemporalFieldResolver.Before
import com.novelcharacter.app.util.TemporalFieldResolver.Boundary
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Fact
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Reason
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.TemporalFieldResolver.orderProof
import com.novelcharacter.app.util.TemporalFieldResolver.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporalFieldResolverTest {
    private fun end(year: Int, month: Int? = null, day: Int? = null) =
        Boundary.PeriodEnd("story", Date(year, month, day))

    private fun fact(code: String, at: Boundary, value: String, kind: Kind = Kind.CHANGE) =
        Fact(code, kind, at, Value.Text(value))

    @Test fun partialDatesRequireMultipleCandidatesEvenAtYearEnd() {
        val first = Boundary.Around("first")
        val partial = Boundary.Around("partial")
        val later = Boundary.Around("later")
        val anchors = mapOf(
            "first" to Anchor("story", Date(1300, 1, 1)),
            "partial" to Anchor("story", Date(1300)),
            "later" to Anchor("story", Date(1301, 1, 1))
        )
        val facts = listOf(fact("A", first, "10"), fact("B", partial, "20"), fact("C", later, "30"))
        for (query in listOf(end(1300), end(1300, 12, 31))) {
            val answer = resolve(query, facts, anchors) as Result.OrderUnknown
            assertEquals(setOf(Value.Text("10"), Value.Text("20")), answer.alternatives.map { it.value }.toSet())
        }
        assertEquals(Result.Determined(Value.Text("30"), setOf("C"), emptySet()), resolve(end(1301), facts, anchors))
    }

    @Test fun unknownDateRemainsPossibleUntilTheOrderPlacesIt() {
        val unknown = Boundary.Around("unknown")
        val anchors = mapOf("unknown" to Anchor("story", null))
        val facts = listOf(fact("A", end(1200), "A", Kind.OBSERVATION), fact("B", unknown, "B"))
        val both = resolve(end(1300), facts, anchors) as Result.OrderUnknown
        assertEquals(setOf(Value.Text("A"), Value.Text("B")), both.alternatives.map { it.value }.toSet())
        val order = listOf(Before("afterA", end(1200), unknown), Before("by1250", unknown, end(1250)))
        assertEquals(Result.Determined(Value.Text("B"), setOf("B"), setOf("afterA", "by1250")),
            resolve(end(1300), facts, anchors, order))
        assertEquals(Result.Determined(Value.Text("A"), setOf("A"), setOf("after1400")),
            resolve(end(1300), facts, anchors, listOf(Before("after1400", end(1400), unknown))))
    }

    @Test fun beforeAndAfterAnUndatedOccurrenceRemainDistinct() {
        val before = Boundary.Around("event", Phase.BEFORE)
        val after = Boundary.Around("event", Phase.AFTER)
        val anchors = mapOf("event" to Anchor("story", null))
        val facts = listOf(fact("before", before, "Flame", Kind.OBSERVATION), fact("after", after, "Ignis"))
        assertEquals(Result.Determined(Value.Text("Flame"), setOf("before"), emptySet()), resolve(before, facts, anchors))
        assertEquals(Result.Determined(Value.Text("Ignis"), setOf("after"), emptySet()), resolve(after, facts, anchors))
        val unrestricted = resolve(end(1200), facts, anchors) as Result.OrderUnknown
        assertTrue(unrestricted.alternatives.any { it.value == Value.NoRecord })
    }

    @Test fun sameCutoffConflictsButLaterDeterminedRecordShadowsIt() {
        val shared = end(1283)
        val facts = listOf(fact("A", shared, "20", Kind.OBSERVATION), fact("B", end(1283), "30", Kind.OBSERVATION),
            fact("C", end(1284), "40"))
        val conflict = resolve(shared, facts, emptyMap()) as Result.Conflict
        assertEquals(setOf("A", "B"), conflict.claims.getValue(shared).flatMap { it.records }.toSet())
        assertEquals(emptyList<TemporalFieldResolver.Alternative>(), conflict.possibleValues)
        assertEquals(Result.Determined(Value.NoRecord, emptySet(), emptySet()), resolve(end(1282), facts, emptyMap()))
        assertEquals(Result.Determined(Value.Text("40"), setOf("C"), emptySet()), resolve(end(1285), facts, emptyMap()))
    }

    @Test fun relativeQueryOnOneOccurrenceDoesNotRequireItsCalendar() {
        val before = Boundary.Around("event", Phase.BEFORE)
        val after = Boundary.Around("event", Phase.AFTER)
        val facts = listOf(fact("A", before, "A", Kind.OBSERVATION), fact("B", after, "B"))
        val anchors = mapOf("event" to Anchor(null, null))
        assertEquals(Result.Determined(Value.Text("B"), setOf("B"), emptySet()), resolve(after, facts, anchors))
        assertEquals(Reason.UNRESOLVED_CONTEXT, (resolve(end(1234), facts, anchors) as Result.Unsupported).reason)
    }

    @Test fun remainingOrderProofUsesTheSameCalendarGatesAndOccurrencePhases() {
        val start = Boundary.Around("start")
        val middleBefore = Boundary.Around("middle", Phase.BEFORE)
        val middleAfter = Boundary.Around("middle", Phase.AFTER)
        val finish = Boundary.Around("finish")
        val anchors = listOf("start", "middle", "finish").associateWith { Anchor("story", null) }
        val chain = listOf(
            Before("first", start, middleBefore), Before("second", middleAfter, end(4)), Before("third", end(5), finish)
        )
        assertEquals(listOf("first", "second", "third"), orderProof(start, finish, anchors, chain))
        assertEquals(listOf("direct"), orderProof(start, finish, anchors, chain + Before("direct", start, finish)))
        assertNull(orderProof(start, finish, anchors, chain.filterNot { it.code == "second" }))
        assertNull(orderProof(start, finish, anchors, chain + Before("cycle", finish, start)))
        assertEquals(emptyList<String>(), orderProof(end(4), end(5), anchors, emptyList()))
        assertEquals(emptyList<String>(), orderProof(middleBefore, middleAfter, anchors, emptyList()))
        assertNull(orderProof(end(4), end(4), anchors, emptyList()))
    }

    @Test fun independentSameDayOccurrencesAreNotTheSameCutoff() {
        val a = Boundary.Around("a")
        val b = Boundary.Around("b")
        val anchors = mapOf("a" to Anchor("story", Date(0, 2, 3)), "b" to Anchor("story", Date(0, 2, 3)))
        val facts = listOf(fact("A", a, "20"), fact("B", b, "30"))
        assertTrue(resolve(end(0, 2, 3), facts, anchors) is Result.OrderUnknown)
        assertEquals(Result.Determined(Value.Text("30"), setOf("B"), setOf("order")),
            resolve(end(0, 2, 3), facts, anchors, listOf(Before("order", a, b))))
    }

    @Test fun convergentValuesPreserveEvidenceAndUnknownAndClearAreDifferent() {
        val a = Boundary.Around("a")
        val b = Boundary.Around("b")
        val anchors = mapOf("a" to Anchor("story", Date(-1)), "b" to Anchor("story", Date(-1)))
        assertEquals(Result.Determined(Value.Text("B"), setOf("A", "B"), emptySet()),
            resolve(end(-1), listOf(fact("A", a, "B"), fact("B", b, "B")), anchors))
        val facts = listOf(Fact("A", Kind.CHANGE, a, Value.Unknown), Fact("B", Kind.CHANGE, b, Value.Clear))
        val uncertain = resolve(end(-1), facts, anchors) as Result.OrderUnknown
        assertEquals(setOf(Value.Unknown, Value.Clear), uncertain.alternatives.map { it.value }.toSet())
    }

    @Test fun calendarAndConstraintContradictionsRemainSeparateFromCandidates() {
        val a = Boundary.Around("a")
        val b = Boundary.Around("b")
        val anchors = mapOf("a" to Anchor("story", Date(1500)), "b" to Anchor("story", Date(1400)))
        val facts = listOf(fact("A", a, "A"), fact("B", b, "B"))
        val cycle = resolve(end(1501), facts, anchors, listOf(Before("wrong", a, b))) as Result.Unsupported
        assertEquals(Reason.CONTRADICTORY_ORDER, cycle.reason)
        assertTrue("wrong" in cycle.constraints)
        val other = resolve(end(1501), facts, anchors + ("b" to Anchor("other", Date(1400)))) as Result.Unsupported
        assertEquals(Reason.DIFFERENT_CALENDAR, other.reason)
        val missing = resolve(end(1501), facts, anchors - "b") as Result.Unsupported
        assertEquals(Reason.UNRESOLVED_CONTEXT, missing.reason)
    }

    @Test fun unrelatedConstraintsDoNotContaminateAnotherField() {
        val a = Boundary.Around("a")
        val b = Boundary.Around("b")
        val unrelated = listOf(Before("one", a, b), Before("two", b, a))
        val facts = listOf(fact("F", end(1290), "A"))
        assertEquals(Result.Determined(Value.Text("A"), setOf("F"), emptySet()),
            resolve(end(1300), facts, emptyMap(), unrelated))
    }
}
