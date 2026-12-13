/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.event.TableModelEvent
import javax.swing.event.TableModelListener

/** Small stand-in for a domain row; the model itself never looks inside it. */
private data class Row(val name: String, val visible: Boolean = true)

private class TestTableModel(rows: List<Row>) : FilterableTableModel<Row>(rows) {

    private var includeHidden: Boolean = false

    init {
        refresh()
    }

    fun setIncludeHidden(value: Boolean) {
        if (value == includeHidden) return
        includeHidden = value
        refresh()
    }

    override fun matches(item: Row, query: String): Boolean =
        (includeHidden || item.visible) && item.name.contains(query, ignoreCase = true)

    override fun getColumnCount(): Int = 1

    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any = visibleRows[rowIndex].name
}

class FilterableTableModelTest {

    @Test
    fun `a query filters the visible rows and the row count`() {
        val model = TestTableModel(listOf(Row("alpha"), Row("beta"), Row("gamma")))

        assertEquals(3, model.rowCount)

        model.setQuery("et")

        assertEquals(1, model.rowCount)
        assertEquals("beta", model.itemAt(0)?.name)
    }

    @Test
    fun `an out of range index resolves to null instead of throwing`() {
        val model = TestTableModel(listOf(Row("alpha")))

        assertNull(model.itemAt(1))
        assertNull(model.itemAt(-1))
    }

    @Test
    fun `the same query does not re-filter or fire a data change`() {
        val model = TestTableModel(listOf(Row("alpha"), Row("beta")))
        var events = 0
        model.addTableModelListener(TableModelListener { events++ })

        model.setQuery("")
        assertEquals(0, events)

        model.setQuery("a")
        assertEquals(1, events)
    }

    @Test
    fun `refresh re-applies the current query after a domain toggle`() {
        val model = TestTableModel(listOf(Row("alpha"), Row("hidden", visible = false)))

        model.setQuery("")
        assertEquals(1, model.rowCount)

        model.setQuery("hidden")
        assertEquals(0, model.rowCount)

        model.setQuery("")
        assertEquals(1, model.rowCount)
        assertTrue(model.itemAt(0)?.name == "alpha")
    }

    @Test
    fun `each filter change is a single table data change event`() {
        val model = TestTableModel(listOf(Row("a"), Row("b"), Row("c")))
        val types = mutableListOf<Int>()
        model.addTableModelListener(TableModelListener { event -> types += event.type })

        model.setQuery("b")
        model.setQuery("")

        assertEquals(listOf(TableModelEvent.UPDATE, TableModelEvent.UPDATE), types)
    }
}
