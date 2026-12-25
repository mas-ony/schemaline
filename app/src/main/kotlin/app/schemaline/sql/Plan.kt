package app.schemaline.sql

import app.schemaline.R
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** One step of a plan. [cost] is its own part of the cost, without the steps that feed it. */
class Operator(
    val id: Int, val name: String, val target: String, val cost: Double, val rows: Double, val actualRows: Long?, val milliseconds: Long?,
    val facts: List<Pair<Int, String>>, val warnings: List<String>, val children: List<Operator>,
) {
    fun all(): List<Operator> = listOf(this) + children.flatMap { it.all() }
}

/** How SQL Server runs one statement. [indexes] are the ones that it would like to have, as scripts with the percentage that each would save. [xml] is the whole text that the plan came in. */
class Plan(val xml: String, val sql: String, val cost: Double, val root: Operator, val indexes: List<Pair<Double, String>>) {
    val steps = root.all()
}

/** The name that SQL Server gives to the column in which a plan comes. */
const val PLAN_COLUMN = "Microsoft SQL Server 2005 XML Showplan"

/** Reads the XML form of plans, as SQL Server sends it and as .sqlplan files hold it. */
fun plans(xml: String): List<Plan> {
    val root = try {
        // Some files say that they are UTF-16 although they were saved as UTF-8; the text here is decoded already.
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(xml.trimStart('\uFEFF').replaceFirst(Regex("^\\s*<\\?xml[^>]*\\?>"), "").reader())).documentElement
    } catch (e: Exception) {
        throw IOException(e.message ?: "This is not XML", e)
    }
    val found = ArrayList<Plan>()
    // The plan of an IF, a WHILE or a cursor lies deeper than others, below the element that has the text.
    fun walk(e: Element, around: String) {
        val sql = e.getAttribute("StatementText").trim().ifEmpty { around }
        val plan = e.child("QueryPlan")
        val top = plan?.child("RelOp")
        if (top != null) found += Plan(xml, sql, top.number("EstimatedTotalSubtreeCost"), operator(top), wishes(plan))
        for (c in e.children()) if (c.tag != "QueryPlan") walk(c, sql)
    }
    walk(root, "")
    return found
}

private val Element.tag get() = tagName.substringAfter(':')

private fun Element.children(): List<Element> = List(childNodes.length) { childNodes.item(it) }.filterIsInstance<Element>()
private fun Element.child(name: String) = children().find { it.tag == name }
private fun Element.number(name: String) = getAttribute(name).toDoubleOrNull() ?: 0.0
private fun plain(name: String) = name.removePrefix("[").removeSuffix("]").replace("]]", "]")

/** The elements with this name that belong to a step, and not to one that feeds it. */
private fun Element.own(name: String): List<Element> = children().flatMap { if (it.tag == "RelOp") emptyList() else listOfNotNull(it.takeIf { e -> e.tag == name }) + it.own(name) }

/** The steps that feed a step directly. */
private fun Element.feeders(): List<Element> = children().flatMap { if (it.tag == "RelOp") listOf(it) else it.feeders() }

private fun operator(e: Element): Operator {
    val feeders = e.feeders()
    val children = feeders.map(::operator)
    val threads = e.child("RunTimeInformation")?.children().orEmpty()
    fun total(name: String) = threads.mapNotNull { it.getAttribute(name).toLongOrNull() }.takeIf { it.isNotEmpty() }
    val source = e.own("Object").firstOrNull()
    val table = source?.let { listOf(it.getAttribute("Schema"), it.getAttribute("Table")).filter(String::isNotEmpty).joinToString(".", transform = ::plain) }.orEmpty()
    // Steps that only compute something are not measured. They pass on what they get.
    val actual = total("ActualRows")?.sum() ?: children.singleOrNull()?.actualRows
    // With several threads, the slowest one says how long the step took.
    val time = total("ActualElapsedms")?.max() ?: children.singleOrNull()?.milliseconds
    fun predicates(name: String) = e.own(name).flatMap { it.scalars() }.distinct().joinToString("\n")
    val names = mapOf(
        R.string.plan_operation to e.getAttribute("LogicalOp").takeIf { it != e.getAttribute("PhysicalOp") },
        R.string.plan_object to table,
        R.string.plan_index to source?.getAttribute("Index")?.let(::plain),
        R.string.plan_rows_actual to actual?.toString(),
        R.string.plan_rows_estimated to e.getAttribute("EstimateRows").toDoubleOrNull()?.let(::short),
        R.string.plan_rows_read to total("ActualRowsRead")?.sum()?.toString(),
        R.string.plan_executions to total("ActualExecutions")?.sum()?.toString(),
        R.string.plan_time to time?.let { "$it ms" },
        R.string.plan_reads to total("ActualLogicalReads")?.sum()?.toString(),
        R.string.plan_cost_cpu to e.getAttribute("EstimateCPU"),
        R.string.plan_cost_io to e.getAttribute("EstimateIO"),
        R.string.plan_cost_subtree to e.getAttribute("EstimatedTotalSubtreeCost"),
        R.string.plan_row_size to e.getAttribute("AvgRowSize").takeIf { it.isNotEmpty() }?.let { "$it B" },
        R.string.plan_seek to predicates("SeekPredicates"),
        R.string.plan_filter to predicates("Predicate"),
        R.string.plan_output to e.child("OutputList")?.children()?.joinToString { c -> listOf(c.getAttribute("Alias").ifEmpty { c.getAttribute("Table") }, c.getAttribute("Column")).filter(String::isNotEmpty).joinToString(".", transform = ::plain) },
    )
    return Operator(
        e.number("NodeId").toInt(), e.getAttribute("PhysicalOp"), listOfNotNull(table.ifEmpty { null }, source?.getAttribute("Index")?.takeIf { it.isNotEmpty() }?.let(::plain)).joinToString("\n"),
        maxOf(0.0, e.number("EstimatedTotalSubtreeCost") - feeders.sumOf { it.number("EstimatedTotalSubtreeCost") }), e.number("EstimateRows"), actual, time,
        names.mapNotNull { (label, value) -> value?.takeIf(String::isNotEmpty)?.let { label to it } },
        e.child("Warnings")?.let { w -> w.children().map { it.tag } + List(w.attributes.length) { w.attributes.item(it).nodeName } }.orEmpty().distinct().map { it.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ") },
        children,
    )
}

private fun Element.scalars(): List<String> = (if (hasAttribute("ScalarString")) listOf(getAttribute("ScalarString")) else children().flatMap { it.scalars() })

internal fun short(number: Double) = if (number >= 100 || number == Math.floor(number)) "%.0f".format(java.util.Locale.ROOT, number) else "%.3g".format(java.util.Locale.ROOT, number)

private fun wishes(plan: Element) = plan.child("MissingIndexes")?.children().orEmpty().flatMap { group ->
    group.children().map { index ->
        fun columns(vararg usage: String) = index.children().filter { it.getAttribute("Usage") in usage }.flatMap { it.children() }.map { it.getAttribute("Name") }
        val keys = columns("EQUALITY", "INEQUALITY")
        val included = columns("INCLUDE")
        val name = quote("IX_" + (listOf(index.getAttribute("Table")) + keys).joinToString("_", transform = ::plain).take(120))
        val more = if (included.isEmpty()) "" else "\nINCLUDE (${included.joinToString()})"
        group.number("Impact") to "CREATE NONCLUSTERED INDEX $name\nON ${index.getAttribute("Schema")}.${index.getAttribute("Table")} (${keys.joinToString()})$more;\n"
    }
}
